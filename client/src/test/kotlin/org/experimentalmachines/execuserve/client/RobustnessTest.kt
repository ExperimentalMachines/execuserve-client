package org.experimentalmachines.execuserve.client

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What happens when ExecuServe is slow, silent, cut off or wrong: cancellation while a read is
 * blocked, streams that close early, retry classification, malformed bodies, ids that need
 * encoding and addresses that are not ExecuServe's. Real sockets and real time throughout.
 */
class RobustnessTest {
    private lateinit var server: HttpServer
    private val pool = Executors.newCachedThreadPool()
    private val rawPaths = mutableListOf<String>()
    private var handler: (HttpExchange) -> Unit = {}

    /** Counted down when a stalled handler finds its client gone (a write fails). */
    private val clientGone = CountDownLatch(1)

    /** Counted down when a handler has reached the state a cancellation test is about. */
    private val reached = CountDownLatch(1)

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/") { exchange ->
            synchronized(rawPaths) { rawPaths += exchange.requestURI.rawPath }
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

    // ---- cancellation -------------------------------------------------------------------

    /** Writes a comment every 50 ms until the client is gone; for "before headers", first stalls. */
    private fun heartbeats(exchange: HttpExchange, headersFirst: Boolean) {
        try {
            if (!headersFirst) Thread.sleep(STALL_MS)
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            val out = exchange.responseBody
            repeat(STALL_MS.toInt() / BEAT_MS.toInt()) {
                out.write(": keep-alive\n\n".toByteArray())
                out.flush()
                reached.countDown()
                Thread.sleep(BEAT_MS)
            }
        } catch (_: IOException) {
            clientGone.countDown()
        } catch (_: InterruptedException) {
            Unit
        }
    }

    /**
     * Starts [work], waits until the server says it reached the state under test (not a fixed
     * delay), cancels, and requires the caller back within [PROMPT_MS]. A hang fails the test
     * after [HANG_MS] instead of hanging the build.
     */
    private fun cancelsPromptly(label: String, work: suspend () -> Unit) = runBlocking {
        withTimeout(HANG_MS) {
            val job = launch(Dispatchers.Default, start = CoroutineStart.DEFAULT) { work() }
            assertWithMessage("$label: the server reached the state under test").that(awaitOff(reached)).isTrue()
            delay(SETTLE_MS)
            assertThat(job.isActive).isTrue()
            val cancelledAt = System.nanoTime()
            job.cancelAndJoin()
            val tookMs = (System.nanoTime() - cancelledAt) / NANOS_PER_MS
            assertWithMessage("$label: ms from cancel to return").that(tookMs).isLessThan(PROMPT_MS)
        }
    }

    private suspend fun awaitOff(latch: CountDownLatch): Boolean =
        kotlinx.coroutines.withContext(Dispatchers.IO) { latch.await(HANG_MS, TimeUnit.MILLISECONDS) }

    @Test
    fun `cancelling while the server has not sent headers returns at once`() {
        handler = {
            reached.countDown()
            Thread.sleep(STALL_MS)
        }
        cancelsPromptly("before headers") { client().models() }
    }

    @Test
    fun `cancelling a stream that is silent after its headers returns at once`() {
        handler = { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.flush()
            reached.countDown()
            try {
                Thread.sleep(STALL_MS)
            } catch (_: InterruptedException) {
                Unit
            }
        }
        cancelsPromptly("silent stream") { client().chatStream(request).collect() }
    }

    @Test
    fun `cancelling a stream of keep-alives only returns at once, and the server sees the client go`() {
        handler = { heartbeats(it, headersFirst = true) }
        cancelsPromptly("keep-alives") { client().chatStream(request).collect() }
        // The connection was closed, not just abandoned: the server's next write fails.
        assertThat(clientGone.await(PROMPT_MS, TimeUnit.MILLISECONDS)).isTrue()
    }

    // ---- streams that end wrong ----------------------------------------------------------

    private fun stream(vararg lines: String, contentType: String = "text/event-stream"): (HttpExchange) -> Unit = { exchange ->
        exchange.responseHeaders.add("Content-Type", contentType)
        exchange.sendResponseHeaders(200, 0)
        exchange.responseBody.bufferedWriter().use { out -> lines.forEach { out.write(it + "\n\n") } }
    }

    private val content = """data: {"choices":[{"index":0,"delta":{"content":"Par"},"finish_reason":null}]}"""
    private val finish = """data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}"""
    private val usage = """data: {"choices":[],"usage":{"prompt_tokens":1,"completion_tokens":1,"prompt_tokens_details":{"cached_tokens":0}}}"""

    @Test
    fun `a stream cut off before DONE is a protocol error, after the events it did carry`() = runBlocking {
        handler = stream(content)
        val seen = mutableListOf<ChatEvent>()
        val failure = runCatching { client().chatStream(request).collect { seen += it } }.exceptionOrNull()
        assertThat(seen).containsExactly(ChatEvent.Content("Par"))
        assertThat(failure).isInstanceOf(ExecuServeProtocolException::class.java)
        assertThat(failure!!.message).contains("closed before it finished")
    }

    @Test
    fun `DONE without the finish and the usage is a protocol error`() = runBlocking {
        handler = stream(content, "data: [DONE]")
        val failure = runCatching { client().chatStream(request).toList() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(ExecuServeProtocolException::class.java)
        assertThat(failure!!.message).contains("usage missing")
    }

    @Test
    fun `a complete stream still completes`() = runBlocking {
        handler = stream(content, finish, usage, "data: [DONE]")
        assertThat(client().chatStream(request).toList().last()).isInstanceOf(ChatEvent.Completed::class.java)
    }

    @Test
    fun `an answer that is not an event stream is a protocol error`() = runBlocking {
        handler = stream("""{"id":"x"}""", contentType = "application/json")
        val failure = runCatching { client().chatStream(request).toList() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(ExecuServeProtocolException::class.java)
    }

    // ---- errors and retries ---------------------------------------------------------------

    private fun replying(status: Int, body: String, contentType: String = "application/json"): (HttpExchange) -> Unit = { exchange ->
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", contentType)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `the server's deadline, 504 timeout, is retryable`() = runBlocking {
        handler = replying(504, """{"error":{"message":"took too long","type":"timeout_error","param":null,"code":"timeout"}}""")
        val failure = runCatching { client().chat(request) }.exceptionOrNull() as ExecuServeException
        assertThat(failure.code).isEqualTo("timeout")
        assertThat(failure.isRetryable).isTrue()
    }

    @Test
    fun `a refusal on the request itself is not retryable`() = runBlocking {
        handler = replying(400, """{"error":{"message":"too long","type":"invalid_request_error","param":"messages","code":"context_length_exceeded"}}""")
        val failure = runCatching { client().chat(request) }.exceptionOrNull() as ExecuServeException
        assertThat(failure.isRetryable).isFalse()
        assertThat(failure.param).isEqualTo("messages")
    }

    @Test
    fun `a body that is not JSON is a protocol error, and an error page keeps its text`() = runBlocking {
        handler = replying(200, "<html>not ExecuServe</html>", "text/html")
        assertThat(runCatching { client().models() }.exceptionOrNull()).isInstanceOf(ExecuServeProtocolException::class.java)
        assertThat(client().isUp()).isFalse()

        handler = replying(502, "<html>Bad gateway</html>", "text/html")
        val failure = runCatching { client().models() }.exceptionOrNull() as ExecuServeException
        assertThat(failure.httpStatus).isEqualTo(502)
        assertThat(failure.code).isNull()
        assertThat(failure.message).contains("Bad gateway")
    }

    @Test
    fun `JSON of the wrong shape is a protocol error`() = runBlocking {
        handler = replying(200, """{"object":"list","data":[{"object":"model"}]}""")
        assertThat(runCatching { client().models() }.exceptionOrNull()).isInstanceOf(ExecuServeProtocolException::class.java)
    }

    // ---- paths and addresses ---------------------------------------------------------------

    @Test
    fun `a model id is always one encoded path segment`() = runBlocking {
        handler = replying(
            200,
            """{"version":"t","lane":"idle","admission":"open","queued":0,"resident":[{"id":"a","context_length":2048,"held_tokens":0}],"broken":{}}""",
        )
        val status = client().load("org/model name+%é")
        client().unload("org/model name+%é")
        assertThat(rawPaths).containsExactly(
            "/v1/execuserve/models/org%2Fmodel%20name%2B%25%C3%A9/load",
            "/v1/execuserve/models/org%2Fmodel%20name%2B%25%C3%A9/unload",
        ).inOrder()
        assertThat(status.resident).containsExactly(ResidentModel("a", 2048))
        assertThat(status.rawJson).contains("\"lane\":\"idle\"")
    }

    @Test
    fun `addresses are normalised to the server's root, and anything else is refused`() {
        assertThat(ExecuServeClient("http://127.0.0.1:8080/v1/", "k").serverUrl).isEqualTo("http://127.0.0.1:8080")
        assertThat(ExecuServeClient(" http://127.0.0.1:8080 ", "k").openAiBaseUrl).isEqualTo("http://127.0.0.1:8080/v1")
        assertThat(ExecuServeClient("http://[::1]:8080", "k").serverUrl).isEqualTo("http://[::1]:8080")
        assertThat(ExecuServeClient("https://phone.tailnet.ts.net", "k").serverUrl).isEqualTo("https://phone.tailnet.ts.net")
        for (bad in listOf("ftp://127.0.0.1", "127.0.0.1:8080", "http://u:p@127.0.0.1:8080", "http://127.0.0.1:8080/?q=1", "http://127.0.0.1:8080/models/x/v1", "http://")) {
            assertThrows("$bad should be refused", IllegalArgumentException::class.java) { ExecuServeClient(bad, "k") }
        }
    }

    private companion object {
        const val STALL_MS = 10_000L
        const val BEAT_MS = 50L
        const val SETTLE_MS = 400L
        const val PROMPT_MS = 1_000L
        const val NANOS_PER_MS = 1_000_000L
        const val HANG_MS = 15_000L
    }
}
