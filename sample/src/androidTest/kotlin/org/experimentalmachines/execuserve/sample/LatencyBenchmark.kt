package org.experimentalmachines.execuserve.sample

import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.experimentalmachines.execuserve.client.ChatEvent
import org.experimentalmachines.execuserve.client.ChatMessage
import org.experimentalmachines.execuserve.client.ChatRequest
import org.experimentalmachines.execuserve.client.ExecuServe
import org.experimentalmachines.execuserve.client.Timings
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

/**
 * Speed and latency as an app sees them: requests from this app's process through the client
 * library to ExecuServe on the same phone. Not part of the test suite; it runs only with
 * `-e bench true` (scripts/bench-on-phone.sh), and writes one JSON line per measurement to
 * `bench.jsonl` in this app's external files folder.
 *
 * Each request is timed on both sides: the client's clock (from the call to the first answer
 * token, and to the end of the stream) and ExecuServe's own `timings` (prefill and decode,
 * which exclude HTTP). Prompts are fresh text every run, so no part is served from the cache,
 * except in the follow-up measurement, which is about the cache.
 */
@RunWith(AndroidJUnit4::class)
class LatencyBenchmark {
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val key = args.getString("execuserveKey").orEmpty()
    private val model = args.getString("execuserveModel") ?: "qwen3-0.6b"
    private val runs = args.getString("benchRuns")?.toInt() ?: RUNS
    private val maxTokens = args.getString("benchMaxTokens")?.toInt() ?: MAX_TOKENS
    private val sizes = args.getString("benchSizes")?.split(",")?.map { it.trim().toInt() } ?: SIZES
    private val client = ExecuServe.localClient(key)
    private val out = File(context.getExternalFilesDir(null), "bench.jsonl")
    private val power = context.getSystemService(PowerManager::class.java)

    private fun record(kind: String, fields: Map<String, Any?>) {
        val line = JSONObject()
            .put("kind", kind)
            .put("thermal_status", power.currentThermalStatus)
            .put("elapsed_ms", SystemClock.elapsedRealtime())
        fields.forEach { (name, value) -> if (value != null) line.put(name, value) }
        out.appendText(line.toString() + "\n")
        InstrumentationRegistry.getInstrumentation().sendStatus(REPORT_STATUS, Bundle().apply { putString("stream", "\n[bench] $line") })
    }

    /** Fresh words, about one token each, then an instruction that makes a long reply. */
    private fun prompt(words: Int): String {
        val filler = (1..words).joinToString(" ") { COMMON_WORDS.random(Random) }
        val head = if (words > 0) "$filler\n\nIgnore the words above. " else ""
        return head + "Count from 1 to 1000, separated by commas. Write only the numbers."
    }

    private class Timed(
        val clientFirstTokenMs: Long,
        val clientTotalMs: Long,
        val promptTokens: Int,
        val cachedTokens: Int,
        val completionTokens: Int,
        val finish: String?,
        val timings: Timings?,
        val reply: String,
    )

    private var lastCoolWaitMs = 0L
    private var lastRetries = 0

    /**
     * Waits until Android reports no thermal throttling (status 0), up to [COOL_MAX_MS], so
     * each measured request starts from the same state. Sustained back-to-back generation took
     * this rack phone to status 3 within minutes, when ExecuServe stops taking work.
     */
    private suspend fun coolDown() {
        val from = SystemClock.elapsedRealtime()
        while (power.currentThermalStatus > PowerManager.THERMAL_STATUS_NONE && SystemClock.elapsedRealtime() - from < COOL_MAX_MS) {
            kotlinx.coroutines.delay(COOL_POLL_MS)
        }
        lastCoolWaitMs = SystemClock.elapsedRealtime() - from
    }

    /** A measured request: cooled first, retried when ExecuServe says to (too hot, busy). */
    private suspend fun measured(messages: List<ChatMessage>): Timed {
        lastRetries = 0
        while (true) {
            coolDown()
            try {
                return timedStream(messages)
            } catch (refused: org.experimentalmachines.execuserve.client.ExecuServeException) {
                if (!refused.isRetryable || lastRetries >= MAX_RETRIES) throw refused
                lastRetries++
                kotlinx.coroutines.delay((refused.retryAfterSeconds?.toLong() ?: DEFAULT_RETRY_S) * MS_PER_S)
            }
        }
    }

    /** One streamed request, timed from the call to the first answer token and to the usage event. */
    private suspend fun timedStream(messages: List<ChatMessage>): Timed {
        val started = SystemClock.elapsedRealtimeNanos()
        var first = -1L
        var finish: String? = null
        var completed: ChatEvent.Completed? = null
        val reply = StringBuilder()
        client.chatStream(ChatRequest(model, messages, maxTokens = maxTokens, temperature = 0.0, thinking = false)).collect { event ->
            when (event) {
                is ChatEvent.Content -> {
                    if (first < 0) first = SystemClock.elapsedRealtimeNanos()
                    reply.append(event.text)
                }
                is ChatEvent.Finished -> finish = event.reason
                is ChatEvent.Completed -> completed = event
                else -> Unit
            }
        }
        val ended = SystemClock.elapsedRealtimeNanos()
        val done = checkNotNull(completed) { "no usage event" }
        return Timed(
            clientFirstTokenMs = (first - started) / NANOS_PER_MS,
            clientTotalMs = (ended - started) / NANOS_PER_MS,
            promptTokens = done.usage.promptTokens,
            cachedTokens = done.usage.cachedTokens,
            completionTokens = done.usage.completionTokens,
            finish = finish,
            timings = done.timings,
            reply = reply.toString(),
        )
    }

    private fun fields(size: Int, run: Int, timed: Timed): Map<String, Any?> {
        val t = timed.timings
        // What the server accounts for: queue, load, prefill and the first token, then decode.
        val serverMs = t?.let { it.firstTokenMs + it.predictedMs }
        return mapOf(
            "size_words" to size,
            "run" to run,
            "prompt_tokens" to timed.promptTokens,
            "cached_tokens" to timed.cachedTokens,
            "completion_tokens" to timed.completionTokens,
            "finish" to timed.finish,
            "client_first_token_ms" to timed.clientFirstTokenMs,
            "client_total_ms" to timed.clientTotalMs,
            "server_queue_ms" to t?.queueMs,
            "server_load_ms" to t?.loadMs,
            "server_first_token_ms" to t?.firstTokenMs,
            "server_prompt_ms" to t?.promptMs,
            "server_prompt_tokens" to t?.promptTokens,
            "prefill_tokens_per_s" to t?.promptPerSecond,
            "server_decode_ms" to t?.predictedMs,
            "decode_tokens_per_s" to t?.predictedPerSecond,
            "client_overhead_ms" to serverMs?.let { timed.clientTotalMs - it },
            "cool_wait_ms" to lastCoolWaitMs,
            "retries" to lastRetries,
        )
    }

    @Test
    fun measure() = runBlocking {
        assumeTrue("run with -e bench true", args.getString("bench") == "true")
        assumeTrue("pass -e execuserveKey", key.isNotEmpty())
        out.delete()
        check(client.isUp()) { "ExecuServe is not running" }
        client.load(model)

        // 1. The HTTP floor: a status round trip, which does no model work.
        repeat(HEALTH_RUNS) { run ->
            val started = SystemClock.elapsedRealtimeNanos()
            client.status()
            record("status_round_trip", mapOf("run" to run, "client_total_ms" to (SystemClock.elapsedRealtimeNanos() - started) / NANOS_PER_MS))
        }

        // 2. Cold load: unload, then time loading the model into memory.
        repeat(LOAD_RUNS) { run ->
            client.unload(model)
            val started = SystemClock.elapsedRealtimeNanos()
            client.load(model)
            record("load", mapOf("run" to run, "client_total_ms" to (SystemClock.elapsedRealtimeNanos() - started) / NANOS_PER_MS))
        }

        // 3. Fresh prompts of each size: one warm-up, then the measured runs.
        for (size in sizes) {
            measured(listOf(ChatMessage.user(prompt(size))))
            repeat(runs) { run ->
                record("fresh", fields(size, run, measured(listOf(ChatMessage.user(prompt(size))))))
            }
        }

        // 4. A follow-up to a long first turn whose reply ended on its own: what the cache saves.
        // (A reply cut off by max_tokens is not reused by ExecuServe 0.1.2; see the results.)
        val longest = sizes.max()
        repeat(runs) { run ->
            val filler = (1..longest).joinToString(" ") { COMMON_WORDS.random(Random) }
            val question = ChatMessage.user("$filler\n\nIgnore the words above. What is the capital of France? Answer in one word.")
            val first = measured(listOf(question))
            record("followup_first_turn", fields(longest, run, first) + mapOf("reply" to first.reply.trim().take(REPLY_CHARS)))
            // No cooling between the two turns: a cooling wait is time another key could use the
            // model, and the point is the cache from the turn just before.
            val second = timedStream(listOf(question, ChatMessage.assistant(first.reply), ChatMessage.user("And of Japan? One word.")))
            record("followup_second_turn", fields(longest, run, second) + mapOf("reply" to second.reply.trim().take(REPLY_CHARS)))
        }
    }

    private companion object {
        const val RUNS = 5
        const val MAX_TOKENS = 256
        // About 30, 480 and 1,330 prompt tokens; the longest leaves room in a 2,048 window for
        // the follow-up turn (first prompt, a 256-token reply, a new question, 256 more).
        val SIZES = listOf(0, 450, 1300)
        const val HEALTH_RUNS = 20
        const val LOAD_RUNS = 3
        const val NANOS_PER_MS = 1_000_000L
        const val REPORT_STATUS = 2
        const val REPLY_CHARS = 40
        const val COOL_MAX_MS = 300_000L
        const val COOL_POLL_MS = 2_000L
        const val MAX_RETRIES = 5
        const val DEFAULT_RETRY_S = 10L
        const val MS_PER_S = 1_000L
        val COMMON_WORDS = (
            "time year people way day man thing woman life child world school state family student group country problem " +
                "hand part place case week company system program question work government number night point home water room " +
                "mother area money story fact month lot right study book eye job word business issue side kind head house " +
                "service friend father power hour game line end member law car city community name president team minute idea " +
                "kid body information back parent face others level office door health person art war history party result"
            ).split(" ")
    }
}
