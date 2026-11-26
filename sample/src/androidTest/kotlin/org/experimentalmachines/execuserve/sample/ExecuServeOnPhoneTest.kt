package org.experimentalmachines.execuserve.sample

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.core.JsonValue
import com.openai.models.chat.completions.ChatCompletionCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.experimentalmachines.execuserve.client.ChatEvent
import org.experimentalmachines.execuserve.client.ChatMessage
import org.experimentalmachines.execuserve.client.ChatRequest
import org.experimentalmachines.execuserve.client.ExecuServe
import org.experimentalmachines.execuserve.client.ExecuServeException
import org.experimentalmachines.execuserve.client.ModelInfo
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/**
 * The client against the real ExecuServe on this phone, from another app's process, as an
 * app would use it. Needs ExecuServe running with a reasoning chat model (Qwen3 or SmolLM3)
 * installed; pass its key and the model's id:
 *
 *     adb shell am instrument -w -e execuserveKey <key> -e execuserveModel <id> \
 *         org.experimentalmachines.execuserve.sample.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Without a key every server test is skipped, which scripts/test-on-phone.sh counts as a failure.
 */
@RunWith(AndroidJUnit4::class)
class ExecuServeOnPhoneTest {
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val key: String = args.getString("execuserveKey").orEmpty()
    private val model: String = args.getString("execuserveModel") ?: "qwen3-0.6b"
    private val client = ExecuServe.localClient(key, args.getString("execuservePort")?.toInt() ?: ExecuServe.DEFAULT_PORT)

    private fun needsServer() = assumeTrue("pass -e execuserveKey", key.isNotEmpty())

    private fun report(name: String, value: Any) {
        Log.i(TAG, "$name: $value")
        // Not 0: the test script counts status 0 as "a test passed".
        InstrumentationRegistry.getInstrumentation().sendStatus(REPORT_STATUS, Bundle().apply { putString("stream", "\n[$TAG] $name: $value") })
    }

    private suspend fun ourModel(): ModelInfo = client.models().single { it.id == model || model in it.aliases }

    private suspend fun waitForIdle(withinMs: Long): Pair<String, Long> {
        val from = SystemClock.elapsedRealtime()
        var lane = client.status().lane
        while (lane != "idle" && SystemClock.elapsedRealtime() - from < withinMs) {
            delay(POLL_MS)
            lane = client.status().lane
        }
        return lane to SystemClock.elapsedRealtime() - from
    }

    @Test
    fun execuServeIsFoundAndItsStartLinkResolvesToItsConfirmation() {
        assertThat(ExecuServe.isInstalled(context)).isTrue()
        assertThat(ExecuServe.installedPackage(context)).isEqualTo(ExecuServe.PACKAGE)
        val target = context.packageManager.resolveActivity(ExecuServe.startIntent(), 0)?.activityInfo
        assertThat(target?.packageName).isEqualTo(ExecuServe.PACKAGE)
        assertThat(target?.name).endsWith(".StartActivity")
    }

    @Test
    fun theServerListsTheModelAndLoadsAndUnloadsIt() = runBlocking {
        needsServer()
        assertThat(client.isUp()).isTrue()
        val ours = ourModel()
        report("model", ours)
        assertWithMessage("these tests need a reasoning chat model such as Qwen3").that(ours.capabilities).containsAtLeast("chat", "reasoning")
        assertThat(ours.contextLength).isGreaterThan(0)
        assertThat(ours.backend).isNotEmpty()
        // By id and by alias, through the encoded path.
        assertThat(client.model(ours.id).id).isEqualTo(ours.id)
        ours.aliases.forEach { alias -> assertThat(client.model(alias).id).isEqualTo(ours.id) }

        assertThat(client.unload(ours.id).resident.map { it.id }).doesNotContain(ours.id)
        val loaded = client.load(ours.id)
        assertThat(loaded.resident.map { it.id }).contains(ours.id)
        assertThat(loaded.admission).isEqualTo("open")
        assertThat(loaded.rawJson).contains("\"resident\"")
    }

    @Test
    fun aGreedyAnswerIsRightAndTheSecondTurnReusesTheCache() = runBlocking {
        needsServer()
        val question = ChatMessage.user("What is the capital of France? Answer in one word.")
        val first = client.chat(ChatRequest(model, listOf(question), maxTokens = 32, temperature = 0.0, thinking = false))
        report("turn 1", "${first.content.trim()} | ${first.usage} | ${first.timings}")
        assertThat(first.content).ignoringCase().contains("paris")
        assertThat(first.finishReason).isEqualTo("stop")
        assertThat(first.usage.promptTokens).isGreaterThan(0)

        val history = listOf(question, ChatMessage.assistant(first.content), ChatMessage.user("And of Japan? One word."))
        val second = client.chat(ChatRequest(model, history, maxTokens = 32, temperature = 0.0, thinking = false))
        report("turn 2", "${second.content.trim()} | ${second.usage} | ${second.timings}")
        assertThat(second.content).ignoringCase().contains("tokyo")
        // Nothing else ran between the two turns, so the first stays in this key's cache.
        assertThat(second.usage.cachedTokens).isGreaterThan(0)
    }

    @Test
    fun aStreamReportsProgressThenThinkingThenTheAnswerThenUsage() = runBlocking {
        needsServer()
        val events = withTimeout(STREAM_TIMEOUT_MS) {
            client.chatStream(
                ChatRequest(
                    model,
                    listOf(ChatMessage.user("Name the largest planet in the solar system.")),
                    maxTokens = 1024,
                    temperature = 0.0,
                    // ExecuServe's default is not to think; ask for it, to see it kept apart.
                    thinking = true,
                    reportProgress = true,
                ),
            ).toList()
        }
        val kinds = events.map { it::class.simpleName }
        report("stream kinds", kinds.distinct())
        val reasoning = events.filterIsInstance<ChatEvent.Reasoning>().joinToString("") { it.text }
        val content = events.filterIsInstance<ChatEvent.Content>().joinToString("") { it.text }
        report("stream", "reasoning ${reasoning.length} chars, content '${content.trim().take(120)}'")

        assertThat(events.first()).isInstanceOf(ChatEvent.PromptProgress::class.java)
        assertThat(reasoning).isNotEmpty()
        // Every piece of thinking comes before the first piece of the answer.
        val lastReasoning = events.indexOfLast { it is ChatEvent.Reasoning }
        val firstContent = events.indexOfFirst { it is ChatEvent.Content }
        assertThat(firstContent).isGreaterThan(lastReasoning)
        // Then exactly one finish, then the usage, last.
        assertThat(events.filterIsInstance<ChatEvent.Finished>()).containsExactly(ChatEvent.Finished("stop"))
        assertThat(events[events.size - 2]).isInstanceOf(ChatEvent.Finished::class.java)
        val completed = events.last() as ChatEvent.Completed
        assertThat(completed.usage.completionTokens).isGreaterThan(0)
        assertThat(content).ignoringCase().contains("jupiter")
    }

    @Test
    fun cancellingAStreamMidReplyClosesItAndFreesTheServer() = runBlocking {
        needsServer()
        var seen = 0
        var cancelledAt = 0L
        val events = client.chatStream(
            ChatRequest(model, listOf(ChatMessage.user("Count from 1 to 500, one number per line.")), maxTokens = 1500, thinking = false),
        ).takeWhile { event ->
            if (event is ChatEvent.Content) seen++
            (seen < CANCEL_AFTER).also { keep -> if (!keep) cancelledAt = SystemClock.elapsedRealtime() }
        }.toList()
        val returnedMs = SystemClock.elapsedRealtime() - cancelledAt
        assertThat(seen).isEqualTo(CANCEL_AFTER)
        assertThat(events.none { it is ChatEvent.Finished }).isTrue()
        val (lane, idleMs) = waitForIdle(IDLE_WITHIN_MS)
        report("cancel mid-reply", "collection returned ${returnedMs} ms after cancel; lane $lane ${idleMs} ms later")
        assertThat(returnedMs).isLessThan(RETURN_WITHIN_MS)
        assertThat(lane).isEqualTo("idle")
    }

    @Test
    fun cancellingWhileTheServerReadsALongPromptReturnsAtOnceAndFreesTheServer() = runBlocking {
        needsServer()
        val window = ourModel().contextLength ?: DEFAULT_WINDOW
        // Fresh text every run, so no part of it is in the cache: the server has to read it all.
        // Common words, about one token each, so the prompt fills most of the window.
        val words = (1..(window * 3 / 5)).joinToString(" ") { COMMON_WORDS.random(Random) }
        // Written by the collector on Default, read here: a thread-safe list.
        val seen = java.util.concurrent.CopyOnWriteArrayList<ChatEvent>()
        val job = launch(Dispatchers.Default) {
            client.chatStream(ChatRequest(model, listOf(ChatMessage.user(words)), maxTokens = 64, thinking = false, reportProgress = true))
                .collect { seen += it }
        }
        // Cancel once ExecuServe says it is reading the prompt, not after a guessed delay.
        val from = SystemClock.elapsedRealtime()
        var reading = client.status()
        while (reading.lane != "prefilling" && seen.none { it is ChatEvent.Content } && SystemClock.elapsedRealtime() - from < PREFILL_WAIT_MS) {
            delay(POLL_MS)
            reading = client.status()
        }
        // Cancel straight after seeing it, so the server was reading the prompt moments before.
        val cancelledAt = SystemClock.elapsedRealtime()
        job.cancelAndJoin()
        val returnedMs = SystemClock.elapsedRealtime() - cancelledAt
        val (lane, idleMs) = waitForIdle(IDLE_WITHIN_MS)
        report(
            "cancel mid-prompt",
            "lane before cancel '${reading.lane}', events ${seen.map { it::class.simpleName }.distinct()}; " +
                "returned ${returnedMs} ms after cancel; lane $lane ${idleMs} ms later",
        )
        // ExecuServe reported reading the prompt just before the cancel, and no answer had started.
        assertThat(reading.lane).isEqualTo("prefilling")
        assertThat(seen.none { it is ChatEvent.Content }).isTrue()
        assertThat(job.isCancelled).isTrue()
        assertThat(returnedMs).isLessThan(RETURN_WITHIN_MS)
        assertThat(lane).isEqualTo("idle")
        // And the server answers the next request normally.
        val after = client.chat(ChatRequest(model, listOf(ChatMessage.user("Say OK.")), maxTokens = 8, thinking = false))
        assertThat(after.usage.completionTokens).isGreaterThan(0)
    }

    @Test
    fun refusalsArriveAsTypedCodes() = runBlocking {
        needsServer()
        val wrongKey = runCatching { ExecuServe.localClient("not-a-key").models() }.exceptionOrNull() as ExecuServeException
        assertThat(wrongKey.httpStatus).isEqualTo(401)
        assertThat(wrongKey.code).isEqualTo("invalid_api_key")
        assertThat(wrongKey.isRetryable).isFalse()

        val noModel = runCatching { client.chat(ChatRequest("no-such-model", listOf(ChatMessage.user("hi")))) }.exceptionOrNull() as ExecuServeException
        assertThat(noModel.httpStatus).isEqualTo(404)
        assertThat(noModel.code).isEqualTo("model_not_found")

        // An id that must be encoded reaches ExecuServe as one id, not as another route.
        val odd = "no/such model+%é"
        for (attempt in listOf<suspend () -> Unit>({ client.model(odd) }, { client.load(odd) })) {
            val failure = runCatching { attempt() }.exceptionOrNull() as ExecuServeException
            assertThat(failure.code).isEqualTo("model_not_found")
            assertThat(failure.message).contains(odd)
        }

        val window = ourModel().contextLength ?: DEFAULT_WINDOW
        val tooLong = runCatching { client.chat(ChatRequest(model, listOf(ChatMessage.user("word ".repeat(window * 3 / 2))), maxTokens = 16)) }
            .exceptionOrNull() as ExecuServeException
        report("too long", "${tooLong.httpStatus} ${tooLong.code}: ${tooLong.message}")
        assertThat(tooLong.code).isEqualTo("context_length_exceeded")
        assertThat(tooLong.isRetryable).isFalse()
    }

    @Test
    fun openAisOwnJavaSdkWorksAgainstTheSameAddress() {
        needsServer()
        val openai = OpenAIOkHttpClient.builder().baseUrl(client.openAiBaseUrl).apiKey(key).build()
        try {
            val params = ChatCompletionCreateParams.builder()
                .model(model)
                .addUserMessage("What is the capital of France? Answer in one word.")
                .maxCompletionTokens(32)
                .temperature(0.0)
                // ExecuServe's switch for Qwen3's thinking, passed through as an extra body field.
                .putAdditionalBodyProperty("chat_template_kwargs", JsonValue.from(mapOf("enable_thinking" to false)))
                .build()
            val completion = openai.chat().completions().create(params)
            val answer = completion.choices().first().message().content().orElse("")
            report("openai-java", "$answer | ${completion.usage().orElse(null)}")
            assertThat(answer).ignoringCase().contains("paris")

            val streamed = StringBuilder()
            openai.chat().completions().createStreaming(params).use { stream ->
                stream.stream().forEach { chunk -> chunk.choices().forEach { choice -> choice.delta().content().ifPresent { streamed.append(it) } } }
            }
            report("openai-java stream", streamed.toString())
            assertThat(streamed.toString()).ignoringCase().contains("paris")
        } finally {
            openai.close()
        }
    }

    @Test
    fun theSampleScreenAnswersThroughTheLibrary() {
        needsServer()
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_KEY, key)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        context.startActivity(intent)
        val ask = device.wait(Until.findObject(By.desc("ask")), UI_WAIT_MS)
        assertThat(ask).isNotNull()
        ask.click()
        // The stats line appears when the stream's usage arrives, after the whole answer.
        val stats = device.wait(Until.findObject(By.desc("stats").textContains("tokens")), STREAM_TIMEOUT_MS)
        val answer = device.findObject(By.desc("output"))?.text.orEmpty()
        report("sample screen", "${answer.trim()} | ${stats?.text}")
        assertThat(stats?.text).contains("first token")
        assertThat(answer).ignoringCase().contains("paris")
    }

    private companion object {
        const val TAG = "ExecuServeClientTest"
        const val STREAM_TIMEOUT_MS = 180_000L
        const val CANCEL_AFTER = 5
        const val RETURN_WITHIN_MS = 1_000L
        const val IDLE_WITHIN_MS = 5_000L
        const val PREFILL_WAIT_MS = 10_000L
        const val REPORT_STATUS = 2
        const val POLL_MS = 50L
        const val UI_WAIT_MS = 10_000L
        const val DEFAULT_WINDOW = 2048
        val COMMON_WORDS = (
            "time year people way day man thing woman life child world school state family student group country problem " +
                "hand part place case week company system program question work government number night point home water room " +
                "mother area money story fact month lot right study book eye job word business issue side kind head house " +
                "service friend father power hour game line end member law car city community name president team minute idea " +
                "kid body information back parent face others level office door health person art war history party result"
            ).split(" ")
    }
}
