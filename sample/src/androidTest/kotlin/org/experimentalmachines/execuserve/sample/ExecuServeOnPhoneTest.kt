package org.experimentalmachines.execuserve.sample

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.core.JsonValue
import com.openai.models.chat.completions.ChatCompletionCreateParams
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.experimentalmachines.execuserve.client.ChatEvent
import org.experimentalmachines.execuserve.client.ChatMessage
import org.experimentalmachines.execuserve.client.ChatRequest
import org.experimentalmachines.execuserve.client.ExecuServe
import org.experimentalmachines.execuserve.client.ExecuServeException
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The client against the real ExecuServe on this phone, from another app's process, as an
 * app would use it. Needs ExecuServe running with a chat model installed; pass its key:
 *
 *     adb shell am instrument -w -e execuserveKey <key> [-e execuserveModel <id>] \
 *         org.experimentalmachines.execuserve.sample.test/androidx.test.runner.AndroidJUnitRunner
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
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "\n[$TAG] $name: $value") })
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
    fun theServerIsUpAndListsTheExportedModel() = runBlocking {
        needsServer()
        assertThat(client.isUp()).isTrue()
        val models = client.models()
        report("models", models)
        val ours = models.single { it.id == model || model in it.aliases }
        assertThat(ours.contextLength).isEqualTo(2048)
        assertThat(ours.family).isEqualTo("qwen3")
        assertThat(ours.backend).isEqualTo("executorch-xnnpack")
        assertThat(ours.capabilities).containsAtLeast("chat", "reasoning")
        val status = client.load(ours.id)
        assertThat(status.resident.map { it.id }).contains(ours.id)
        assertThat(status.admission).isEqualTo("open")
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
        // The first turn's prompt and reply stay in ExecuServe's cache for this key.
        assertThat(second.usage.cachedTokens).isGreaterThan(0)
    }

    @Test
    fun aStreamReportsProgressThinkingTextAndUsageInOrder() = runBlocking {
        needsServer()
        val events = withTimeout(STREAM_TIMEOUT_MS) {
            client.chatStream(
                ChatRequest(
                    model,
                    listOf(ChatMessage.user("Name the largest planet in the solar system.")),
                    maxTokens = 400,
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
        // The thinking arrives apart from the answer.
        assertThat(reasoning).isNotEmpty()
        assertThat(events.last()).isInstanceOf(ChatEvent.Completed::class.java)
        assertThat(events.filterIsInstance<ChatEvent.Finished>()).hasSize(1)
        val completed = events.last() as ChatEvent.Completed
        assertThat(completed.usage.completionTokens).isGreaterThan(0)
        if (events.filterIsInstance<ChatEvent.Finished>().single().reason == "stop") {
            assertThat(content).ignoringCase().contains("jupiter")
        }
    }

    @Test
    fun cancellingAStreamFreesTheServerAtOnce() = runBlocking {
        needsServer()
        var seen = 0
        client.chatStream(
            ChatRequest(model, listOf(ChatMessage.user("Count from 1 to 500, one number per line.")), maxTokens = 1500, thinking = false),
        ).takeWhile { event -> if (event is ChatEvent.Content) seen++; seen < 5 }.toList()
        val stoppedAt = System.currentTimeMillis()
        var lane = client.status().lane
        while (lane != "idle" && System.currentTimeMillis() - stoppedAt < IDLE_WITHIN_MS) {
            Thread.sleep(POLL_MS)
            lane = client.status().lane
        }
        report("lane after cancel", "$lane within ${System.currentTimeMillis() - stoppedAt} ms")
        assertThat(lane).isEqualTo("idle")
    }

    @Test
    fun refusalsArriveAsTypedCodes() = runBlocking {
        needsServer()
        val wrongKey = runCatching { ExecuServe.localClient("not-a-key").models() }.exceptionOrNull() as ExecuServeException
        assertThat(wrongKey.httpStatus).isEqualTo(401)
        assertThat(wrongKey.code).isEqualTo("invalid_api_key")

        val noModel = runCatching { client.chat(ChatRequest("no-such-model", listOf(ChatMessage.user("hi")))) }.exceptionOrNull() as ExecuServeException
        assertThat(noModel.httpStatus).isEqualTo(404)
        assertThat(noModel.code).isEqualTo("model_not_found")

        val long = "word ".repeat(3_000)
        val tooLong = runCatching { client.chat(ChatRequest(model, listOf(ChatMessage.user(long)), maxTokens = 16)) }.exceptionOrNull() as ExecuServeException
        report("too long", "${tooLong.httpStatus} ${tooLong.code}: ${tooLong.message}")
        assertThat(tooLong.code).isEqualTo("context_length_exceeded")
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
        val intent = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_KEY, key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        context.startActivity(intent)
        val ask = device.wait(Until.findObject(By.desc("ask")), UI_WAIT_MS)
        assertThat(ask).isNotNull()
        ask.click()
        val answered = device.wait(
            Until.findObject(By.desc("output").textContains("tokens")),
            STREAM_TIMEOUT_MS,
        )
        val text = answered?.text.orEmpty()
        report("sample screen", text.replace('\n', ' '))
        assertThat(text).ignoringCase().contains("paris")
    }

    private companion object {
        const val TAG = "ExecuServeClientTest"
        const val STREAM_TIMEOUT_MS = 120_000L
        const val IDLE_WITHIN_MS = 5_000L
        const val POLL_MS = 100L
        const val UI_WAIT_MS = 10_000L
    }
}
