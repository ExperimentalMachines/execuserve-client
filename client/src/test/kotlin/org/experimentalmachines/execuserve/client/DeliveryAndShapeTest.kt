package org.experimentalmachines.execuserve.client

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * A slow collector still gets every event before a failure; answers of the wrong shape are
 * protocol errors, not empty successes; cancellation needs no free IO thread; and success and
 * cancellation racing never produce anything but one or the other.
 */
class DeliveryAndShapeTest {
    private lateinit var server: HttpServer
    private val pool = Executors.newCachedThreadPool()
    private val requestsSeen = AtomicInteger()
    private var handler: (HttpExchange) -> Unit = {}

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/") { exchange ->
            requestsSeen.incrementAndGet()
            exchange.requestBody.readBytes()
            handler(exchange)
        }
        server.start()
    }

    @After
    fun stop() {
        server.stop(0)
        pool.shutdownNow()
    }

    private fun client() = ExecuServeClient("http://127.0.0.1:${server.address.port}", "k")
    private val request = ChatRequest("m", listOf(ChatMessage.user("hi")))

    private fun json(status: Int, body: String): (HttpExchange) -> Unit = { exchange ->
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun stream(lines: List<String>): (HttpExchange) -> Unit = { exchange ->
        exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
        exchange.sendResponseHeaders(200, 0)
        exchange.responseBody.bufferedWriter().use { out -> lines.forEach { out.write(it + "\n\n") } }
    }

    private fun content(i: Int) = """data: {"choices":[{"index":0,"delta":{"content":"t$i "},"finish_reason":null}]}"""

    // ---- delivery ------------------------------------------------------------------------

    @Test
    fun `a slow collector gets every event that came before an error, then the error`() = runBlocking {
        handler = stream(
            (1..EVENTS).map(::content) +
                """data: {"error":{"message":"hot","type":"server_error","param":null,"code":"server_overloaded"}}""",
        )
        val seen = mutableListOf<ChatEvent>()
        val failure = runCatching {
            client().chatStream(request).collect {
                delay(SLOW_MS)
                seen += it
            }
        }.exceptionOrNull()
        assertThat(seen).containsExactlyElementsIn((1..EVENTS).map { ChatEvent.Content("t$it ") }).inOrder()
        assertThat((failure as ExecuServeException).code).isEqualTo("server_overloaded")
    }

    @Test
    fun `a slow collector gets every event that came before a cut-off, then the protocol error`() = runBlocking {
        handler = stream((1..EVENTS).map(::content))
        val seen = mutableListOf<ChatEvent>()
        val failure = runCatching {
            client().chatStream(request).collect {
                delay(SLOW_MS)
                seen += it
            }
        }.exceptionOrNull()
        assertThat(seen).hasSize(EVENTS)
        assertThat(failure).isInstanceOf(ExecuServeProtocolException::class.java)
    }

    // ---- shapes ----------------------------------------------------------------------------

    @Test
    fun `answers without their required fields are protocol errors, not empty successes`() = runBlocking {
        val cases: List<Pair<String, suspend () -> Unit>> = listOf(
            "{}" to { client().models() },
            """{"data":{}}""" to { client().models() },
            "{}" to { client().chat(request).let { } },
            """{"choices":[]}""" to { client().chat(request).let { } },
            """{"choices":[{"message":{"content":"x"},"finish_reason":"stop"}]}""" to { client().chat(request).let { } },
            // Nested fields of the wrong type or missing: not an empty reply or zero counts.
            """{"choices":[{"message":{"content":123},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":1}}""" to
                { client().chat(request).let { } },
            """{"choices":[{"message":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":1}}""" to
                { client().chat(request).let { } },
            """{"choices":[{"message":{"content":null},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":1}}""" to
                { client().chat(request).let { } },
            """{"choices":[{"message":{"content":"x"},"finish_reason":"stop"}],"usage":{}}""" to { client().chat(request).let { } },
            """{"choices":[{"message":{"content":"x"},"finish_reason":7}],"usage":{"prompt_tokens":1,"completion_tokens":1}}""" to
                { client().chat(request).let { } },
            "{}" to { client().status().let { } },
            """{"lane":"idle","admission":"open"}""" to { client().status().let { } },
            "{}" to { client().model("m").let { } },
        )
        for ((body, call) in cases) {
            handler = json(200, body)
            val failure = runCatching { call() }.exceptionOrNull()
            assertWithMessage("for $body").that(failure).isInstanceOf(ExecuServeProtocolException::class.java)
        }
    }

    @Test
    fun `a reply that only calls tools has null content, and that is valid`() = runBlocking {
        handler = json(
            200,
            """{"id":"c","model":"m","choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[{"id":"t",
            "type":"function","function":{"name":"f","arguments":"{}"}}]},"finish_reason":"tool_calls"}],
            "usage":{"prompt_tokens":3,"completion_tokens":2,"total_tokens":5,"prompt_tokens_details":{"cached_tokens":0}}}""",
        )
        val result = client().chat(request)
        assertThat(result.content).isEmpty()
        assertThat(result.finishReason).isEqualTo("tool_calls")
        assertThat(result.usage).isEqualTo(Usage(3, 2, 0))
    }

    @Test
    fun `stream chunks without choices, or with fields of the wrong type, are protocol errors`() = runBlocking {
        val bad = listOf(
            "data: {}",
            """data: {"choices":[{"index":0,"delta":{"content":123},"finish_reason":null}]}""",
            """data: {"choices":[{"index":0,"finish_reason":null}]}""",
            """data: {"choices":[],"usage":{"completion_tokens":1}}""",
            """data: {"choices":[],"prompt_progress":{"total":"40"}}""",
        )
        for (line in bad) {
            handler = stream(listOf(line, "data: [DONE]"))
            val failure = runCatching { client().chatStream(request).collect { } }.exceptionOrNull()
            assertWithMessage("for $line").that(failure).isInstanceOf(ExecuServeProtocolException::class.java)
        }
    }

    // ---- cancellation without a free thread ------------------------------------------------

    @Test
    fun `cancelling returns at once even when every IO thread is busy, and the request is never sent`() = runBlocking {
        handler = json(200, """{"object":"list","data":[]}""")
        val release = CountDownLatch(1)
        val blockers = mutableListOf<kotlinx.coroutines.Job>()
        // Outside withTimeout's scope: as its children, the blockers would keep it from ever
        // returning, since they only end when released below.
        val blockerScope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
        try {
            withTimeout(HANG_MS) {
                // Add blockers until a probe task on IO can no longer run: the pool is full,
                // whatever its configured size.
                var saturated = false
                while (!saturated) {
                    check(blockers.size < MAX_BLOCKERS) { "Dispatchers.IO never filled up" }
                    repeat(BATCH) {
                        blockers += blockerScope.launch {
                            @Suppress("BlockingMethodInNonBlockingContext")
                            release.await()
                        }
                    }
                    delay(SETTLE_MS)
                    val probe = CountDownLatch(1)
                    Dispatchers.IO.asExecutor().execute { probe.countDown() }
                    saturated = !probe.await(SETTLE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                }

                val call = launch(Dispatchers.Default) { client().models() }
                delay(SETTLE_MS)
                assertThat(call.isActive).isTrue()
                val cancelledAt = System.nanoTime()
                call.cancelAndJoin()
                val tookMs = (System.nanoTime() - cancelledAt) / NANOS_PER_MS
                assertWithMessage("ms from cancel to return, IO saturated").that(tookMs).isLessThan(PROMPT_MS)
            }
        } finally {
            release.countDown()
            blockers.forEach { it.join() }
        }
        // Once a thread is free, the queued exchange sees it was cancelled and sends nothing.
        delay(SETTLE_MS)
        assertThat(requestsSeen.get()).isEqualTo(0)
    }

    @Test
    fun `success and cancellation racing give one or the other, never another error`() = runBlocking {
        handler = json(
            200,
            """{"id":"c","model":"m","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}],
            "usage":{"prompt_tokens":1,"completion_tokens":1,"prompt_tokens_details":{"cached_tokens":0}}}""",
        )
        val client = client()
        var completed = 0
        var cancelled = 0
        // The cancel delay sweeps from 0 up to RACE_SPAN_MS, so on any machine some calls are
        // cancelled first and some finish first; random jitter shifts each try within its step.
        withTimeout(HANG_MS) {
            repeat(RACES) {
                val call = async(Dispatchers.Default) { client.chat(request) }
                delay(it * RACE_SPAN_MS / RACES + Random.nextLong(0, 2))
                call.cancel()
                val outcome = runCatching { call.await() }
                when (val failure = outcome.exceptionOrNull()) {
                    null -> completed++
                    is CancellationException -> cancelled++
                    else -> throw AssertionError("race $it ended in $failure", failure)
                }
            }
        }
        assertThat(completed + cancelled).isEqualTo(RACES)
        // Both sides of the race happened, or it was not a race.
        assertThat(completed).isGreaterThan(0)
        assertThat(cancelled).isGreaterThan(0)
    }

    @Test
    fun `addresses accept any case of scheme and refuse impossible ports`() {
        assertThat(ExecuServeClient("HTTP://127.0.0.1:8080", "k").serverUrl).isEqualTo("http://127.0.0.1:8080")
        assertThrows(IllegalArgumentException::class.java) { ExecuServeClient("http://127.0.0.1:70000", "k") }
    }

    private companion object {
        const val EVENTS = 12
        const val SLOW_MS = 30L
        const val BATCH = 32
        const val MAX_BLOCKERS = 4_096
        const val SETTLE_MS = 300L
        const val PROMPT_MS = 1_000L
        const val HANG_MS = 30_000L
        const val NANOS_PER_MS = 1_000_000L
        const val RACES = 200
        const val RACE_SPAN_MS = 40L
    }
}
