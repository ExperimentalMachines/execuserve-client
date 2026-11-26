package org.experimentalmachines.execuserve.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Calls an ExecuServe server.
 *
 * For OpenAI's API itself, an OpenAI SDK pointed at [openAiBaseUrl] with the same key works
 * unchanged; use this class for what those SDKs do not expose: whether the server is up,
 * which models are installed and loaded, ExecuServe's `cached_tokens`, `timings` and prompt
 * progress, and its errors as typed codes.
 *
 * Every call blocks a thread, so each runs on [Dispatchers.IO].
 *
 * @param serverUrl the server's root, such as `http://127.0.0.1:8080`, without `/v1`.
 * @param apiKey a key issued in ExecuServe (Hosting, Keys) or by its host CLI.
 */
public class ExecuServeClient(
    serverUrl: String,
    private val apiKey: String,
    private val connectTimeoutMs: Int = 5_000,
    /** Per read; a long prompt on a phone can take tens of seconds before the first byte. */
    private val readTimeoutMs: Int = 300_000,
) {
    public val serverUrl: String = serverUrl.trimEnd('/').removeSuffix("/v1")

    /** For OpenAI SDKs: `baseUrl` / `base_url`. */
    public val openAiBaseUrl: String get() = "$serverUrl/v1"

    /** For Anthropic SDKs, which add `/v1` themselves. */
    public val anthropicBaseUrl: String get() = serverUrl

    /** `GET /health`, which needs no key. False when nothing answers or the server is stopping. */
    public suspend fun isUp(): Boolean = withContext(Dispatchers.IO) {
        try {
            val body = send("GET", "/health", body = null, authorized = false).readJson()
            body.string("status") == "ok"
        } catch (_: IOException) {
            false
        }
    }

    /** The installed models. */
    public suspend fun models(): List<ModelInfo> = withContext(Dispatchers.IO) {
        send("GET", "/v1/models").readJson().array("data").map { modelInfo(it.jsonObject) }
    }

    /** One installed model, by id or alias. */
    public suspend fun model(id: String): ModelInfo = withContext(Dispatchers.IO) {
        modelInfo(send("GET", "/v1/models/${encode(id)}").readJson())
    }

    public suspend fun status(): ServerStatus = withContext(Dispatchers.IO) {
        serverStatus(send("GET", "/v1/execuserve/status").readJson())
    }

    /** Loads a model now, so the first request does not wait for it. */
    public suspend fun load(model: String): ServerStatus = withContext(Dispatchers.IO) {
        serverStatus(send("POST", "/v1/execuserve/models/${encode(model)}/load", body = JsonObject(emptyMap())).readJson())
    }

    /** Frees a model's memory. */
    public suspend fun unload(model: String): ServerStatus = withContext(Dispatchers.IO) {
        serverStatus(send("POST", "/v1/execuserve/models/${encode(model)}/unload", body = JsonObject(emptyMap())).readJson())
    }

    /** One reply, returned when it is complete. */
    public suspend fun chat(request: ChatRequest): ChatResult = withContext(Dispatchers.IO) {
        val connection = send("POST", "/v1/chat/completions", body = chatBody(request, stream = false))
        val ignored = connection.getHeaderField("x-execuserve-ignored")
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        chatResult(connection.readJson(), ignored)
    }

    /**
     * One reply as it is written. The flow ends after [ChatEvent.Completed]; cancelling the
     * collector closes the connection, and ExecuServe stops the model within one step.
     */
    public fun chatStream(request: ChatRequest): Flow<ChatEvent> = flow {
        val connection = send("POST", "/v1/chat/completions", body = chatBody(request, stream = true))
        try {
            BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val data = ServerSentEvents.next(reader) ?: break
                    if (data == ServerSentEvents.DONE) break
                    chunkEvents(json.parseToJsonElement(data).jsonObject).forEach { emit(it) }
                }
            }
        } finally {
            connection.disconnect()
        }
    }.flowOn(Dispatchers.IO)

    // ------------------------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------------------------

    private fun send(method: String, path: String, body: JsonObject? = null, authorized: Boolean = true): HttpURLConnection {
        val url = serverUrl + path
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json, text/event-stream")
            if (authorized) setRequestProperty("Authorization", "Bearer $apiKey")
        }
        try {
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            if (status >= HTTP_ERROR) throw errorOf(connection, status)
            return connection
        } catch (failure: ConnectException) {
            connection.disconnect()
            throw ExecuServeUnreachableException(url, failure)
        } catch (failure: IOException) {
            if (failure !is ExecuServeException) connection.disconnect()
            throw failure
        }
    }

    private fun HttpURLConnection.readJson(): JsonObject = try {
        json.parseToJsonElement(inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }).jsonObject
    } finally {
        disconnect()
    }

    private fun errorOf(connection: HttpURLConnection, status: Int): ExecuServeException {
        val text = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toIntOrNull()
        connection.disconnect()
        val error = runCatching { json.parseToJsonElement(text).jsonObject["error"]?.jsonObject }.getOrNull()
        return if (error != null) {
            apiError(error, status, retryAfter)
        } else {
            ExecuServeException(status, null, null, null, text.ifBlank { "HTTP $status" }, retryAfter)
        }
    }

    // ------------------------------------------------------------------------------------
    // JSON
    // ------------------------------------------------------------------------------------

    internal companion object {
        private const val HTTP_ERROR = 400
        private val json = Json { ignoreUnknownKeys = true }

        private fun encode(id: String): String = URLEncoder.encode(id, "UTF-8").replace("+", "%20")

        fun chatBody(request: ChatRequest, stream: Boolean): JsonObject = buildJsonObject {
            put("model", request.model)
            putJsonArray("messages") {
                request.messages.forEach { message ->
                    add(
                        buildJsonObject {
                            put("role", message.role)
                            put("content", message.content)
                        },
                    )
                }
            }
            request.maxTokens?.let { put("max_tokens", it) }
            request.temperature?.let { put("temperature", it) }
            if (request.stop.isNotEmpty()) putJsonArray("stop") { request.stop.forEach { add(JsonPrimitive(it)) } }
            request.thinking?.let { thinking -> putJsonObject("chat_template_kwargs") { put("enable_thinking", thinking) } }
            if (stream) {
                put("stream", true)
                putJsonObject("stream_options") { put("include_usage", true) }
                if (request.reportProgress) put("return_progress", true)
            }
        }

        fun chatResult(body: JsonObject, ignored: List<String>): ChatResult {
            val choice = body.array("choices").firstOrNull()?.jsonObject
            val message = choice?.obj("message")
            return ChatResult(
                id = body.string("id").orEmpty(),
                model = body.string("model").orEmpty(),
                content = message?.string("content").orEmpty(),
                reasoning = message?.string("reasoning_content"),
                finishReason = choice?.string("finish_reason"),
                usage = usage(body.obj("usage")),
                timings = body.obj("timings")?.let(::timings),
                ignoredParameters = ignored,
            )
        }

        /** The events one `chat.completion.chunk` (or an error sent after the headers) carries. */
        fun chunkEvents(chunk: JsonObject): List<ChatEvent> {
            chunk.obj("error")?.let { throw apiError(it, status = 200, retryAfter = null) }
            val events = mutableListOf<ChatEvent>()
            chunk.obj("prompt_progress")?.let { progress ->
                events += ChatEvent.PromptProgress(
                    processedChars = progress.int("processed") ?: 0,
                    totalChars = progress.int("total") ?: 0,
                    cachedTokens = progress.int("cache_tokens") ?: 0,
                    timeMs = progress.long("time_ms") ?: 0,
                )
            }
            chunk.array("choices").firstOrNull()?.jsonObject?.let { choice ->
                choice.obj("delta")?.let { delta ->
                    delta.string("reasoning_content")?.takeIf { it.isNotEmpty() }?.let { events += ChatEvent.Reasoning(it) }
                    delta.string("content")?.takeIf { it.isNotEmpty() }?.let { events += ChatEvent.Content(it) }
                }
                choice.string("finish_reason")?.let { events += ChatEvent.Finished(it) }
            }
            chunk.obj("usage")?.let { events += ChatEvent.Completed(usage(it), chunk.obj("timings")?.let(::timings)) }
            return events
        }

        fun apiError(error: JsonObject, status: Int, retryAfter: Int?): ExecuServeException = ExecuServeException(
            httpStatus = status,
            type = error.string("type"),
            code = error.string("code"),
            param = error.string("param"),
            message = error.string("message") ?: "HTTP $status",
            retryAfterSeconds = retryAfter,
        )

        fun modelInfo(model: JsonObject): ModelInfo = ModelInfo(
            id = model.string("id").orEmpty(),
            contextLength = model.int("context_length"),
            loaded = model.bool("loaded") ?: false,
            family = model.string("family"),
            sizeBytes = model.long("size_bytes") ?: 0,
            backend = model.string("backend").orEmpty(),
            aliases = model.array("aliases").mapNotNull { (it as? JsonPrimitive)?.content },
            ownedBy = model.string("owned_by").orEmpty(),
            capabilities = model.array("capabilities").mapNotNull { (it as? JsonPrimitive)?.content },
        )

        fun serverStatus(status: JsonObject): ServerStatus = ServerStatus(
            version = status.string("version").orEmpty(),
            lane = status.string("lane").orEmpty(),
            admission = status.string("admission").orEmpty(),
            queued = status.int("queued") ?: 0,
            resident = status.array("resident").map { element ->
                val model = element.jsonObject
                ResidentModel(model.string("id").orEmpty(), model.int("context_length") ?: 0, model.int("held_tokens") ?: 0)
            },
            broken = status.obj("broken")?.mapValues { (_, reason) -> (reason as? JsonPrimitive)?.content.orEmpty() }.orEmpty(),
            raw = status,
        )

        private fun usage(usage: JsonObject?): Usage = Usage(
            promptTokens = usage?.int("prompt_tokens") ?: 0,
            completionTokens = usage?.int("completion_tokens") ?: 0,
            cachedTokens = usage?.obj("prompt_tokens_details")?.int("cached_tokens") ?: 0,
        )

        private fun timings(timings: JsonObject): Timings = Timings(
            queueMs = timings.long("queue_ms") ?: 0,
            loadMs = timings.long("load_ms") ?: 0,
            firstTokenMs = timings.long("first_token_ms") ?: 0,
            cachedTokens = timings.int("cache_n") ?: 0,
            promptTokens = timings.int("prompt_n") ?: 0,
            promptMs = timings.long("prompt_ms") ?: 0,
            promptPerSecond = timings.double("prompt_per_second") ?: 0.0,
            predictedTokens = timings.int("predicted_n") ?: 0,
            predictedMs = timings.long("predicted_ms") ?: 0,
            predictedPerSecond = timings.double("predicted_per_second") ?: 0.0,
        )

        private fun JsonObject.field(name: String): JsonElement? = this[name]?.takeUnless { it is JsonNull }
        private fun JsonObject.string(name: String): String? = (field(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.int(name: String): Int? = (field(name) as? JsonPrimitive)?.intOrNull
        private fun JsonObject.long(name: String): Long? = (field(name) as? JsonPrimitive)?.longOrNull
        private fun JsonObject.double(name: String): Double? = (field(name) as? JsonPrimitive)?.doubleOrNull
        private fun JsonObject.bool(name: String): Boolean? = (field(name) as? JsonPrimitive)?.booleanOrNull
        private fun JsonObject.obj(name: String): JsonObject? = field(name) as? JsonObject
        private fun JsonObject.array(name: String): JsonArray = (field(name) as? JsonArray) ?: JsonArray(emptyList())
    }
}
