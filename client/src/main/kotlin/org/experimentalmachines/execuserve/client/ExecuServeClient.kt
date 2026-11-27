package org.experimentalmachines.execuserve.client

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.BufferedReader
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.net.UnknownServiceException
import java.util.concurrent.TimeUnit

/**
 * Calls an ExecuServe server.
 *
 * For OpenAI's API itself, an OpenAI SDK pointed at [openAiBaseUrl] with the same key works
 * unchanged; use this class for what those SDKs do not expose: whether the server is up,
 * which models are installed and loaded, ExecuServe's `cached_tokens`, `timings` and prompt
 * progress, and its errors by code.
 *
 * Every call runs on `Dispatchers.IO`, and cancelling the calling coroutine closes the
 * connection at once, even mid-read; ExecuServe then stops the model within one step.
 *
 * What the calls throw:
 * - [ExecuServeException]: the server answered with an error.
 * - [ExecuServeUnreachableException]: nothing is listening at [serverUrl].
 * - [ExecuServeProtocolException]: the answer was malformed, or a stream closed before it finished.
 * - another `IOException`: the connection failed some other way (a timeout, a reset).
 * - `CancellationException`: the caller cancelled.
 *
 * @param serverUrl the server's address, `http://127.0.0.1:8080`, with or without a trailing
 *   `/v1` (so a [StartResult.Running] address works as is). ExecuServe's per-model addresses
 *   (`/models/<id>/v1`) are not supported.
 * @param apiKey a key issued in ExecuServe (Settings, API keys) or by its host CLI: printable
 *   ASCII without spaces, as ExecuServe issues them.
 * @throws IllegalArgumentException when [serverUrl] is not an http(s) address of that form, or
 *   [apiKey] holds a space, a control character or a character outside ASCII.
 */
public class ExecuServeClient(
    serverUrl: String,
    private val apiKey: String,
    private val connectTimeoutMs: Int = 5_000,
    /** Per read; a long prompt on a phone can take tens of seconds before the first byte. */
    private val readTimeoutMs: Int = 300_000,
) {
    /** The server's root, normalised: scheme, host and port, no trailing slash, no `/v1`. */
    public val serverUrl: String = normalise(serverUrl)

    init {
        // Said here, once: a character outside ASCII or a control character would otherwise be
        // OkHttp's IllegalArgumentException from every call, and a space is a paste gone wrong.
        require(apiKey.all { it in '!'..'~' }) { "An ExecuServe key is printable ASCII without spaces." }
    }

    // Clients share one connection pool; each has its own timeouts. No silent retries: a
    // retried POST would run the model twice. No redirects: ExecuServe never sends one, and
    // following it would carry a conversation to wherever the answer pointed.
    private val http: OkHttpClient = shared.newBuilder()
        .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** For OpenAI SDKs: `baseUrl` / `base_url`. */
    public val openAiBaseUrl: String get() = "$serverUrl/v1"

    /** For Anthropic SDKs, which add `/v1` themselves. */
    public val anthropicBaseUrl: String get() = serverUrl

    /**
     * `GET /health`, which needs no key. False when nothing answers, the answer is not
     * ExecuServe's, or the server is stopping.
     */
    public suspend fun isUp(): Boolean = try {
        cancellable { call -> readJson(connect(call, "GET", "/health", body = null, authorized = false)).string("status") == "ok" }
    } catch (_: IOException) {
        false
    }

    /** The installed models. */
    public suspend fun models(): List<ModelInfo> = cancellable { call ->
        val list = readJson(connect(call, "GET", "/v1/models"))
        protocol("model list") { list.required<JsonArray>("data").map { modelInfo(it.jsonObject) } }
    }

    /** One installed model, by id or alias. */
    public suspend fun model(id: String): ModelInfo = cancellable { call ->
        modelInfo(readJson(connect(call, "GET", "/v1/models/${encode(id)}")))
    }

    public suspend fun status(): ServerStatus = cancellable { call ->
        serverStatus(readJson(connect(call, "GET", "/v1/execuserve/status")))
    }

    /**
     * Loads a model now, so the first request does not wait for it. Every app on the phone
     * shares ExecuServe's memory: with room for one model, this pushes out the model another
     * app is using. Needs a key allowed to load and unload ([KeyPermissions.loadUnload]).
     */
    public suspend fun load(model: String): ServerStatus = cancellable { call ->
        serverStatus(readJson(connect(call, "POST", "/v1/execuserve/models/${encode(model)}/load", body = JsonObject(emptyMap()))))
    }

    /**
     * Frees a model's memory, for every app: the next request of any app using it waits for a
     * reload and starts without its cache. Needs a key allowed to ([KeyPermissions.loadUnload]).
     */
    public suspend fun unload(model: String): ServerStatus = cancellable { call ->
        serverStatus(readJson(connect(call, "POST", "/v1/execuserve/models/${encode(model)}/unload", body = JsonObject(emptyMap()))))
    }

    /** One reply, returned when it is complete. */
    public suspend fun chat(request: ChatRequest): ChatResult = cancellable { call ->
        val response = connect(call, "POST", "/v1/chat/completions", body = chatBody(request, stream = false))
        val ignored = response.header("x-execuserve-ignored")
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        chatResult(readJson(response), ignored)
    }

    /**
     * One reply as it is written. The flow completes after [ChatEvent.Completed] and the
     * server's end marker; a stream that closes before both throws
     * [ExecuServeProtocolException]. Cancelling the collector closes the connection at once.
     */
    public fun chatStream(request: ChatRequest): Flow<ChatEvent> = channelFlow<StreamItem> {
        cancellable { call ->
            // The failure travels through the channel behind the events before it, so a slow
            // collector still gets every event that arrived before the stream failed.
            val failure = runCatching { readStream(call, request) { event -> trySendBlocking(StreamItem.Event(event)).isSuccess } }
                .exceptionOrNull()
            if (failure != null && !call.isAborted) trySendBlocking(StreamItem.Failed(failure))
        }
    }.map { item ->
        when (item) {
            is StreamItem.Event -> item.event
            is StreamItem.Failed -> throw item.failure
        }
    }

    /** Reads one chat stream, handing each event to [deliver]; stops early when it returns false. */
    private fun readStream(call: ActiveCall, request: ChatRequest, deliver: (ChatEvent) -> Boolean) {
        connect(call, "POST", "/v1/chat/completions", body = chatBody(request, stream = true)).use { response ->
            val type = response.header("Content-Type").orEmpty()
            if (!type.lowercase().startsWith(EVENT_STREAM)) {
                throw ExecuServeProtocolException("Expected a server-sent event stream, got '$type'.")
            }
            val end = StreamEnd()
            BufferedReader(response.body!!.charStream()).use { reader ->
                while (true) {
                    val data = ServerSentEvents.next(reader)
                        ?: throw ExecuServeProtocolException(
                            "The stream closed before it finished${end.describe()}: the server may have failed after the reply began.",
                        )
                    if (data == ServerSentEvents.DONE) break
                    val chunk = protocol("stream event") { json.parseToJsonElement(data).jsonObject }
                    for (event in chunkEvents(chunk)) {
                        end.see(event)
                        if (!deliver(event)) return
                    }
                }
            }
            if (!end.complete) throw ExecuServeProtocolException("The stream ended without its finish and usage${end.describe()}.")
        }
    }

    /** What the stream's channel carries: events, then possibly the failure that ended it. */
    private sealed interface StreamItem {
        class Event(val event: ChatEvent) : StreamItem
        class Failed(val failure: Throwable) : StreamItem
    }

    // ------------------------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------------------------

    /** Sends one request; returns the response when it is a success, open for the caller to read and close. */
    private fun connect(call: ActiveCall, method: String, path: String, body: JsonObject? = null, authorized: Boolean = true): Response {
        val url = serverUrl + path
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/event-stream")
            .apply { if (authorized) header("Authorization", "Bearer $apiKey") }
            .method(method, body?.toString()?.toRequestBody(JSON))
            .build()
        val started = http.newCall(request)
        call.attach(started)
        val response = try {
            started.execute()
        } catch (failure: ConnectException) {
            if (call.isAborted) throw failure
            throw ExecuServeUnreachableException(url, failure)
        } catch (failure: UnknownServiceException) {
            // OkHttp's refusal under Android's network security policy; anything else as it is.
            if (failure.message?.contains("CLEARTEXT", ignoreCase = true) != true) throw failure
            throw IOException(
                "Plain HTTP to ${request.url.host} is blocked by this app's network security config. Point " +
                    "android:networkSecurityConfig at @xml/execuserve_network_security_config (see the README).",
                failure,
            )
        }
        if (response.code >= HTTP_ERROR) response.use { throw errorOf(it) }
        // Every 3xx, not only those OkHttp would follow: none is an answer from ExecuServe.
        if (response.code in REDIRECTS) {
            response.use {
                throw ExecuServeProtocolException(
                    "$url answered ${it.code} to ${it.header("Location") ?: "nowhere"}, which ExecuServe never does; not followed.",
                )
            }
        }
        return response
    }

    private fun readJson(response: Response): JsonObject = response.use {
        val text = it.body!!.string()
        protocol("response") { json.parseToJsonElement(text).jsonObject }
    }

    private fun errorOf(response: Response): ExecuServeException {
        val status = response.code
        val text = runCatching { response.body!!.string() }.getOrDefault("")
        val retryAfter = response.header("Retry-After")?.trim()?.toIntOrNull()
        val error = runCatching { json.parseToJsonElement(text).jsonObject["error"] as? JsonObject }.getOrNull()
        return if (error != null) {
            apiError(error, status, retryAfter, afterStreamStarted = false)
        } else {
            ExecuServeException(status, null, null, null, text.take(MAX_ERROR_CHARS).ifBlank { "HTTP $status" }, retryAfter)
        }
    }

    /** Which of a stream's closing events have arrived. */
    private class StreamEnd {
        private var finished = false
        private var completed = false
        private var events = 0
        val complete: Boolean get() = finished && completed

        fun see(event: ChatEvent) {
            events++
            if (event is ChatEvent.Finished) finished = true
            if (event is ChatEvent.Completed) completed = true
        }

        fun describe(): String = " (after $events events; finish ${if (finished) "seen" else "missing"}, usage ${if (completed) "seen" else "missing"})"
    }

    // ------------------------------------------------------------------------------------
    // JSON
    // ------------------------------------------------------------------------------------

    internal companion object {
        private const val HTTP_ERROR = 400
        private val REDIRECTS = 300..399
        private const val MAX_ERROR_CHARS = 500
        private const val EVENT_STREAM = "text/event-stream"
        private const val MAX_PORT = 65_535
        private val json = Json { ignoreUnknownKeys = true }
        private val JSON = "application/json".toMediaType()
        private val shared = OkHttpClient()

        /** Only http(s), a host, an optional port, and no path but an optional `/v1`. */
        fun normalise(serverUrl: String): String {
            val uri = try {
                URI(serverUrl.trim())
            } catch (failure: URISyntaxException) {
                throw IllegalArgumentException("Not a URL: '$serverUrl'", failure)
            }
            val scheme = uri.scheme?.lowercase()
            require(scheme == "http" || scheme == "https") { "ExecuServe is reached over http or https, not '${uri.scheme}': '$serverUrl'" }
            require(uri.port == -1 || uri.port in 1..MAX_PORT) { "Not a port: ${uri.port} in '$serverUrl'" }
            require(!uri.host.isNullOrEmpty()) { "The address has no host: '$serverUrl'" }
            require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
                "The address must not carry a user, query or fragment: '$serverUrl'"
            }
            val path = uri.rawPath.orEmpty().trimEnd('/')
            require(path.isEmpty() || path == "/v1") {
                "The address must be the server's root (optionally with /v1); per-model addresses are not supported: '$serverUrl'"
            }
            return URI(scheme, null, uri.host, uri.port, null, null, null).toString()
        }

        /** One path segment: `/` and spaces encoded too, so an id never becomes two segments. */
        fun encode(id: String): String = URLEncoder.encode(id, "UTF-8").replace("+", "%20")

        /** Malformed JSON, or JSON of the wrong shape, as the protocol error it is. */
        private inline fun <T> protocol(what: String, read: () -> T): T = try {
            read()
        } catch (failure: IllegalArgumentException) {
            throw ExecuServeProtocolException("ExecuServe's $what was not the JSON expected: ${failure.message}", failure)
        } catch (failure: IllegalStateException) {
            throw ExecuServeProtocolException("ExecuServe's $what was not the JSON expected: ${failure.message}", failure)
        }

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

        fun chatResult(body: JsonObject, ignored: List<String>): ChatResult = protocol("chat completion") {
            val choice = body.required<JsonArray>("choices").firstOrNull()?.jsonObject ?: error("no choice")
            val message = choice.required<JsonObject>("message")
            // Text, or null only beside tool calls (which ExecuServe sends that way); never
            // absent and never another type.
            require(message.containsKey("content")) { "the message has no content" }
            val content = message.optionalString("content")
            if (content == null) require(message.field("tool_calls") is JsonArray) { "the message's content is null without tool calls" }
            ChatResult(
                id = body.string("id").orEmpty(),
                model = body.string("model").orEmpty(),
                content = content.orEmpty(),
                reasoning = message.optionalString("reasoning_content"),
                finishReason = choice.requiredString("finish_reason"),
                usage = usage(body.required<JsonObject>("usage")),
                timings = body.obj("timings")?.let(::timings),
                ignoredParameters = ignored,
            )
        }

        /** The events one `chat.completion.chunk` (or an error sent after the headers) carries. */
        fun chunkEvents(chunk: JsonObject): List<ChatEvent> {
            chunk.obj("error")?.let { throw apiError(it, status = 200, retryAfter = null, afterStreamStarted = true) }
            val events = mutableListOf<ChatEvent>()
            protocol("stream event") {
                // Every chat.completion.chunk has choices, empty in the progress and usage chunks.
                chunk.required<JsonArray>("choices")
                chunk.optional<JsonObject>("prompt_progress")?.let { progress ->
                    events += ChatEvent.PromptProgress(
                        processedChars = progress.requiredInt("processed"),
                        totalChars = progress.requiredInt("total"),
                        cachedTokens = progress.int("cache_tokens") ?: 0,
                        timeMs = progress.long("time_ms") ?: 0,
                    )
                }
                chunk.array("choices").firstOrNull()?.jsonObject?.let { choice ->
                    choice.required<JsonObject>("delta").let { delta ->
                        delta.optionalString("reasoning_content")?.takeIf { it.isNotEmpty() }?.let { events += ChatEvent.Reasoning(it) }
                        delta.optionalString("content")?.takeIf { it.isNotEmpty() }?.let { events += ChatEvent.Content(it) }
                    }
                    choice.optionalString("finish_reason")?.let { events += ChatEvent.Finished(it) }
                }
                chunk.optional<JsonObject>("usage")?.let { events += ChatEvent.Completed(usage(it), chunk.obj("timings")?.let(::timings)) }
            }
            return events
        }

        fun apiError(error: JsonObject, status: Int, retryAfter: Int?, afterStreamStarted: Boolean): ExecuServeException = ExecuServeException(
            httpStatus = status,
            type = error.string("type"),
            code = error.string("code"),
            param = error.string("param"),
            message = error.string("message") ?: "HTTP $status",
            retryAfterSeconds = retryAfter,
            afterStreamStarted = afterStreamStarted,
        )

        fun modelInfo(model: JsonObject): ModelInfo = protocol("model") {
            ModelInfo(
                id = model.string("id") ?: error("a model without an id"),
                contextLength = model.int("context_length"),
                loaded = model.bool("loaded") ?: false,
                family = model.string("family"),
                sizeBytes = model.long("size_bytes") ?: 0,
                backend = model.string("backend").orEmpty(),
                aliases = model.array("aliases").mapNotNull { (it as? JsonPrimitive)?.content },
                ownedBy = model.string("owned_by").orEmpty(),
                capabilities = model.array("capabilities").mapNotNull { (it as? JsonPrimitive)?.content },
            )
        }

        fun serverStatus(status: JsonObject): ServerStatus = protocol("status") {
            ServerStatus(
                version = status.string("version").orEmpty(),
                lane = status.string("lane") ?: error("no lane"),
                admission = status.string("admission") ?: error("no admission"),
                queued = status.int("queued") ?: 0,
                resident = status.required<JsonArray>("resident").map { element ->
                    val model = element.jsonObject
                    ResidentModel(model.string("id") ?: error("a resident model without an id"), model.int("context_length") ?: 0)
                },
                broken = status.obj("broken")?.mapValues { (_, reason) -> (reason as? JsonPrimitive)?.content.orEmpty() }.orEmpty(),
                rawJson = status.toString(),
            ).also { permissions(status) }
        }

        /** [ServerStatus.permissions], from the status body as ExecuServe sent it. */
        fun permissionsOf(rawJson: String): KeyPermissions? = permissions(protocol("status") { json.parseToJsonElement(rawJson).jsonObject })

        /**
         * Absent from a server that predates them; otherwise all three fields, exactly typed:
         * read wrong, they would tell an app it may do what it may not, or the reverse.
         */
        private fun permissions(status: JsonObject): KeyPermissions? = protocol("status") {
            if ("permissions" !in status) return@protocol null
            val permissions = status["permissions"] as? JsonObject ?: error("'permissions' is not an object")
            fun flag(name: String): Boolean {
                val value = permissions[name] as? JsonPrimitive
                return value?.takeUnless { it.isString }?.booleanOrNull ?: error("'permissions.$name' is not true or false")
            }
            require("models" in permissions) { "'permissions' has no models" }
            val models = when (val value = permissions["models"]) {
                is JsonNull -> null
                is JsonArray -> value.map { (it as? JsonPrimitive)?.takeIf { id -> id.isString }?.content ?: error("a model id is not a string") }.toSet()
                else -> error("'permissions.models' is neither a list nor null")
            }
            KeyPermissions(chat = flag("chat"), loadUnload = flag("load_unload"), models = models)
        }

        private fun usage(usage: JsonObject): Usage = Usage(
            promptTokens = usage.requiredInt("prompt_tokens"),
            completionTokens = usage.requiredInt("completion_tokens"),
            // ExecuServe always sends it; other servers may leave it out.
            cachedTokens = usage.optional<JsonObject>("prompt_tokens_details")?.let { it.optional<JsonPrimitive>("cached_tokens")?.let { n -> n.intOrNull ?: error("cached_tokens is not an integer") } } ?: 0,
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

        /** A field the answer cannot be read without; absent or of another kind is a protocol error. */
        private inline fun <reified T : JsonElement> JsonObject.required(name: String): T =
            field(name) as? T ?: error("'$name' is missing or not a ${T::class.simpleName}")

        /** A field that may be absent or null, but if present must be of its kind. */
        private inline fun <reified T : JsonElement> JsonObject.optional(name: String): T? {
            val value = field(name) ?: return null
            return value as? T ?: error("'$name' is not a ${T::class.simpleName}")
        }

        private fun JsonObject.optionalString(name: String): String? {
            val value = optional<JsonPrimitive>(name) ?: return null
            if (!value.isString) error("'$name' is not a string")
            return value.content
        }

        private fun JsonObject.requiredString(name: String): String = optionalString(name) ?: error("'$name' is missing")

        private fun JsonObject.requiredInt(name: String): Int = required<JsonPrimitive>(name).intOrNull ?: error("'$name' is not an integer")
    }
}
