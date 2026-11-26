package org.experimentalmachines.execuserve.client

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Executors

/**
 * The client against canned ExecuServe answers on a local port: the request it sends, how it
 * reads replies, streams and errors. The real server is exercised by the sample's
 * instrumented tests on a phone.
 */
class ExecuServeClientTest {
    private lateinit var server: HttpServer
    private val requests = mutableListOf<Pair<String, String>>()
    private val authorizations = mutableListOf<String?>()
    private var handler: (HttpExchange) -> Unit = { reply(it, 404, """{"error":{"message":"no","type":"x","code":"not_found"}}""") }

    private val pool = Executors.newCachedThreadPool()
    private val rawPaths = mutableListOf<String>()

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // A handler that stalls must not stall the next request.
        server.executor = pool
        server.createContext("/") { exchange ->
            synchronized(requests) {
                rawPaths += exchange.requestURI.rawPath
                requests += exchange.requestURI.path to exchange.requestBody.bufferedReader().readText()
                authorizations += exchange.requestHeaders.getFirst("Authorization")
            }
            handler(exchange)
        }
        server.start()
    }

    @After
    fun stop() {
        server.stop(0)
        pool.shutdownNow()
    }

    private fun client() = ExecuServeClient("http://127.0.0.1:${server.address.port}/v1", "k-123")

    @Test
    fun `the server URL drops a trailing v1, so either form of the address works`() {
        val client = client()
        assertThat(client.serverUrl).isEqualTo("http://127.0.0.1:${server.address.port}")
        assertThat(client.openAiBaseUrl).isEqualTo("http://127.0.0.1:${server.address.port}/v1")
    }

    @Test
    fun `models are read with ExecuServe's own fields`() = runTest {
        handler = {
            reply(
                it,
                200,
                """{"object":"list","data":[{"id":"Qwen3-0.6B-8da4w-2k","object":"model","created":1,"owned_by":"Qwen",
                "context_length":2048,"loaded":false,"family":"qwen3","size_bytes":123,"backend":"executorch-xnnpack",
                "aliases":["qwen3-0.6b"],"capabilities":["completions","chat","tools","reasoning"]}]}""",
            )
        }
        val models = client().models()
        assertThat(models).hasSize(1)
        with(models.single()) {
            assertThat(id).isEqualTo("Qwen3-0.6B-8da4w-2k")
            assertThat(contextLength).isEqualTo(2048)
            assertThat(loaded).isFalse()
            assertThat(backend).isEqualTo("executorch-xnnpack")
            assertThat(aliases).containsExactly("qwen3-0.6b")
            assertThat(capabilities).contains("reasoning")
        }
        assertThat(authorizations.single()).isEqualTo("Bearer k-123")
    }

    @Test
    fun `a chat sends what ExecuServe honours and reads usage, timings and ignored parameters`() = runTest {
        handler = {
            it.responseHeaders.add("x-execuserve-ignored", "top_p, seed")
            reply(
                it,
                200,
                """{"id":"c1","object":"chat.completion","model":"m","choices":[{"index":0,"message":{"role":"assistant",
                "content":"Paris.","reasoning_content":"The capital..."},"finish_reason":"stop"}],
                "usage":{"prompt_tokens":20,"completion_tokens":3,"total_tokens":23,"prompt_tokens_details":{"cached_tokens":12}},
                "timings":{"queue_ms":1,"load_ms":0,"first_token_ms":90,"cache_n":12,"prompt_n":8,"prompt_ms":40,
                "prompt_per_second":200.0,"predicted_n":3,"predicted_ms":60,"predicted_per_second":50.0}}""",
            )
        }
        val result = client().chat(
            ChatRequest("m", listOf(ChatMessage.user("Capital of France?")), maxTokens = 16, temperature = 0.0, thinking = false),
        )
        assertThat(result.content).isEqualTo("Paris.")
        assertThat(result.reasoning).isEqualTo("The capital...")
        assertThat(result.usage).isEqualTo(Usage(20, 3, 12))
        assertThat(result.timings?.firstTokenMs).isEqualTo(90)
        assertThat(result.ignoredParameters).containsExactly("top_p", "seed").inOrder()

        val (path, body) = requests.single()
        assertThat(path).isEqualTo("/v1/chat/completions")
        val sent = Json.parseToJsonElement(body).jsonObject
        assertThat(sent["max_tokens"].toString()).isEqualTo("16")
        assertThat(sent["chat_template_kwargs"].toString()).isEqualTo("""{"enable_thinking":false}""")
        assertThat(sent.containsKey("stream")).isFalse()
    }

    @Test
    fun `a stream yields progress, reasoning, content, the finish and the usage, then ends at DONE`() = runTest {
        handler = { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.bufferedWriter().use { out ->
                out.write(": keep-alive\n\n")
                out.write(
                    """data: {"object":"chat.completion.chunk","choices":[],"prompt_progress":{"unit":"characters","total":40,"processed":40,"cache_tokens":0,"time_ms":12}}""" +
                        "\n\n",
                )
                out.write("""data: {"choices":[{"index":0,"delta":{"role":"assistant","content":""},"finish_reason":null}]}""" + "\n\n")
                out.write("""data: {"choices":[{"index":0,"delta":{"reasoning_content":"Hmm"},"finish_reason":null}]}""" + "\n\n")
                out.write("""data: {"choices":[{"index":0,"delta":{"content":"Pa"},"finish_reason":null}]}""" + "\n\n")
                out.write("""data: {"choices":[{"index":0,"delta":{"content":"ris"},"finish_reason":null}]}""" + "\n\n")
                out.write("""data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""" + "\n\n")
                out.write(
                    """data: {"choices":[],"usage":{"prompt_tokens":9,"completion_tokens":2,"total_tokens":11,"prompt_tokens_details":{"cached_tokens":0}}}""" +
                        "\n\n",
                )
                out.write("data: [DONE]\n\n")
            }
        }
        val events = client().chatStream(ChatRequest("m", listOf(ChatMessage.user("hi")), reportProgress = true)).toList()
        assertThat(events).containsExactly(
            ChatEvent.PromptProgress(40, 40, 0, 12),
            ChatEvent.Reasoning("Hmm"),
            ChatEvent.Content("Pa"),
            ChatEvent.Content("ris"),
            ChatEvent.Finished("stop"),
            ChatEvent.Completed(Usage(9, 2, 0), null),
        ).inOrder()
        val sent = Json.parseToJsonElement(requests.single().second).jsonObject
        assertThat(sent["stream"].toString()).isEqualTo("true")
        assertThat(sent["return_progress"].toString()).isEqualTo("true")
        assertThat(sent["stream_options"].toString()).isEqualTo("""{"include_usage":true}""")
    }

    @Test
    fun `an error after the stream began is thrown, not swallowed`() = runTest {
        handler = { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.bufferedWriter().use { out ->
                out.write("""data: {"choices":[{"index":0,"delta":{"content":"Par"},"finish_reason":null}]}""" + "\n\n")
                out.write("""data: {"error":{"message":"The phone is too hot","type":"server_error","code":"server_overloaded","param":null}}""" + "\n\n")
            }
        }
        val seen = mutableListOf<ChatEvent>()
        val failure = runCatching { client().chatStream(ChatRequest("m", listOf(ChatMessage.user("hi")))).collect { seen += it } }.exceptionOrNull()
        assertThat(seen).containsExactly(ChatEvent.Content("Par"))
        failure as ExecuServeException
        assertThat(failure.code).isEqualTo("server_overloaded")
        assertThat(failure.httpStatus).isEqualTo(200)
        assertThat(failure.afterStreamStarted).isTrue()
        // Retryable by its code, though its status is the stream's 200.
        assertThat(failure.isRetryable).isTrue()
    }

    @Test
    fun `errors keep OpenAI's code and the server's Retry-After`() = runTest {
        handler = {
            it.responseHeaders.add("Retry-After", "7")
            reply(it, 429, """{"error":{"message":"Too many","type":"rate_limit_error","param":null,"code":"rate_limit_exceeded"}}""")
        }
        val failure = runCatching { client().models() }.exceptionOrNull() as ExecuServeException
        assertThat(failure.httpStatus).isEqualTo(429)
        assertThat(failure.code).isEqualTo("rate_limit_exceeded")
        assertThat(failure.retryAfterSeconds).isEqualTo(7)
        assertThat(failure.isRetryable).isTrue()
    }

    @Test
    fun `health needs no key`() = runTest {
        handler = { reply(it, 200, """{"status":"ok"}""") }
        assertThat(client().isUp()).isTrue()
        assertThat(authorizations.single()).isNull()
    }

    @Test
    fun `nothing listening is its own exception, and isUp says no`() = runTest {
        val port = ServerSocket(0).use { it.localPort }
        val client = ExecuServeClient("http://127.0.0.1:$port", "k")
        assertThat(client.isUp()).isFalse()
        assertThrows(ExecuServeUnreachableException::class.java) { kotlinx.coroutines.runBlocking { client.models() } }
    }

    @Test
    fun `server-sent events join multi-line data and skip comments`() {
        val reader = BufferedReader(StringReader(": ping\n\ndata: a\ndata: b\n\nevent: x\ndata: [DONE]\n\n"))
        assertThat(ServerSentEvents.next(reader)).isEqualTo("a\nb")
        assertThat(ServerSentEvents.next(reader)).isEqualTo("[DONE]")
        assertThat(ServerSentEvents.next(reader)).isNull()
    }

    private fun reply(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
