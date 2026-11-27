package org.experimentalmachines.execuserve.client

/** One message of a conversation. ExecuServe keeps no conversation: send the whole history each time. */
public data class ChatMessage(val role: String, val content: String) {
    public companion object {
        public fun system(content: String): ChatMessage = ChatMessage("system", content)
        public fun user(content: String): ChatMessage = ChatMessage("user", content)
        public fun assistant(content: String): ChatMessage = ChatMessage("assistant", content)
    }
}

/**
 * A text chat request. This client covers plain text chat only: tools, images, the Responses
 * and Messages APIs and stored responses are ExecuServe features outside its scope (use an
 * OpenAI or Anthropic SDK for those). Of the sampling parameters, ExecuServe honours only the
 * temperature; it ignores `top_p`, penalties and `seed`, so they are not offered here.
 */
public data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val maxTokens: Int? = null,
    /** 0 decodes greedily. Null leaves ExecuServe's default. */
    val temperature: Double? = null,
    val stop: List<String> = emptyList(),
    /**
     * Whether a reasoning model (Qwen3, SmolLM3) thinks before answering. Null leaves it to
     * ExecuServe's Settings, which default to off: an app that did not ask for reasoning gets
     * an answer rather than a token budget spent thinking. Sent as
     * `chat_template_kwargs.enable_thinking`.
     */
    val thinking: Boolean? = null,
    /** In a stream, report how much of the prompt has been read while a long one is read. */
    val reportProgress: Boolean = false,
)

/**
 * Token counts. [cachedTokens] were reused from ExecuServe's cache instead of being read
 * again: possible when a request extends this key's previous exchange with the same model and
 * nothing (another key's request, an unload) replaced the cache in between.
 */
public data class Usage(val promptTokens: Int, val completionTokens: Int, val cachedTokens: Int)

/** What the run cost, in llama.cpp's `timings` vocabulary. Milliseconds and tokens per second. */
public data class Timings(
    val queueMs: Long,
    val loadMs: Long,
    val firstTokenMs: Long,
    val cachedTokens: Int,
    val promptTokens: Int,
    val promptMs: Long,
    val promptPerSecond: Double,
    val predictedTokens: Int,
    val predictedMs: Long,
    val predictedPerSecond: Double,
)

/** A finished, non-streamed reply. */
public data class ChatResult(
    val id: String,
    val model: String,
    val content: String,
    /** The model's thinking, when it thought; kept apart from [content] as `reasoning_content`. */
    val reasoning: String?,
    /** `stop`, or `length` when [ChatRequest.maxTokens] ended it. */
    val finishReason: String?,
    val usage: Usage,
    val timings: Timings?,
    /** Parameters ExecuServe accepted and ignored, from its `x-execuserve-ignored` header. */
    val ignoredParameters: List<String>,
)

/** One event of a streamed reply, in the order ExecuServe sends them. */
public sealed interface ChatEvent {
    /** How far the prompt has been read, in characters. Only with [ChatRequest.reportProgress]. */
    public data class PromptProgress(val processedChars: Int, val totalChars: Int, val cachedTokens: Int, val timeMs: Long) : ChatEvent

    /** Thinking text, before the answer. */
    public data class Reasoning(val text: String) : ChatEvent

    /** Answer text. */
    public data class Content(val text: String) : ChatEvent

    /** The reply ended: `stop`, or `length`. */
    public data class Finished(val reason: String) : ChatEvent

    /** The last event: what the reply cost. */
    public data class Completed(val usage: Usage, val timings: Timings?) : ChatEvent
}

/** An installed model, from `GET /v1/models`. */
public data class ModelInfo(
    val id: String,
    /** The window the file was exported with: the most tokens prompt and reply may hold together. */
    val contextLength: Int?,
    /** Whether it is in memory now. A request for an unloaded model loads it first. */
    val loaded: Boolean,
    /** The chat template family, read from the file name; null means completions only. */
    val family: String?,
    val sizeBytes: Long,
    /** Which runtime and processor runs it, such as `executorch-xnnpack` or `executorch-qnn`. */
    val backend: String,
    val aliases: List<String>,
    /** The lab that released the weights. */
    val ownedBy: String,
    /** `completions` always; `chat`, `tools`, `reasoning` where the template supports them. */
    val capabilities: List<String>,
)

/**
 * A model held in memory, from `GET /v1/execuserve/status`. How many tokens it holds is not
 * here: ExecuServe reports 0 to every key, as that is the size of someone's conversation.
 */
public data class ResidentModel(val id: String, val contextLength: Int)

/** `GET /v1/execuserve/status`: what the server is doing. [rawJson] has every field, typed or not. */
public data class ServerStatus(
    val version: String,
    /** `idle`, `loading`, `prefilling`, `generating`, `wedged` or `stopped`. */
    val lane: String,
    /** `open`, `paused_thermal` (the phone is hot), `paused_battery`, `wedged` or `stopped`. */
    val admission: String,
    val queued: Int,
    val resident: List<ResidentModel>,
    /** Models that failed to load, with ExecuServe's reason. */
    val broken: Map<String, String>,
    /** The whole status body, as ExecuServe sent it. */
    val rawJson: String,
)

/**
 * What this client's key may do, read from [ServerStatus.rawJson]; null from a server that
 * predates key permissions. [ExecuServeClient.status] has already refused a status whose
 * permissions are malformed. (A property outside the class, so that 0.1.0's constructor and
 * `copy` stay as they were for apps built against it.)
 */
public val ServerStatus.permissions: KeyPermissions?
    get() = ExecuServeClient.permissionsOf(rawJson)

/**
 * What a key may do, as the person set it in ExecuServe (Settings, API keys). The server
 * enforces it; this is for offering only what will work. Every key may list its models and
 * read status.
 */
public data class KeyPermissions(
    /** Ask for answers: chat, streamed or not. */
    val chat: Boolean,
    /** [ExecuServeClient.load] and [ExecuServeClient.unload], which act for every app on the phone. */
    val loadUnload: Boolean,
    /** The model ids this key may use, or null for every model. [ExecuServeClient.models] lists only these. */
    val models: Set<String>?,
)
