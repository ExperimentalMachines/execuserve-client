package org.experimentalmachines.execuserve.client

import java.io.IOException

/**
 * ExecuServe answered, and the answer was an error in OpenAI's shape.
 *
 * Branch on [code]; it is ExecuServe's string, not a closed set. The ones worth handling:
 * - `invalid_api_key` (401): the key was revoked or mistyped; ask for a new one.
 * - `permission_denied` (403): the key may not do this (chat, or load and unload);
 *   `model_not_permitted` (403): the key may not use this model. The person changes what a
 *   key may do in ExecuServe (Settings, API keys); [ServerStatus.permissions] says what it may.
 * - `model_not_found` (404): the model is not installed; [message] lists what is.
 * - `context_length_exceeded` (400): prompt and reply do not fit the model's window.
 * - `rate_limit_exceeded` (429), `server_overloaded` (503, also when the phone is too hot or
 *   the queue timed out), `timeout` (504, the server's deadline for one request): see [isRetryable].
 * - `model_load_failed` (500): usually out of memory; a smaller model or window may load.
 *
 * An error that arrives after a stream began ([afterStreamStarted]) travels inside the stream:
 * its [httpStatus] is the stream's 200 and it has no `Retry-After`. The flow delivers every
 * event that arrived before it, then throws it. Whether to retry a reply that was partly shown
 * is the caller's call.
 */
public class ExecuServeException(
    /** The HTTP status the error came with; 200 when it came inside a stream. */
    public val httpStatus: Int,
    public val type: String?,
    public val code: String?,
    public val param: String?,
    message: String,
    /** From `Retry-After`, in seconds, when the server sent one. */
    public val retryAfterSeconds: Int? = null,
    /** True when the error arrived inside a stream, after some events. */
    public val afterStreamStarted: Boolean = false,
) : IOException(message) {
    /**
     * Whether the same request may succeed if sent again later: rate limits, an overloaded or
     * hot server, and the server's per-request deadline (which a long request may hit again).
     */
    public val isRetryable: Boolean
        get() = code in RETRYABLE_CODES || (!afterStreamStarted && httpStatus in RETRYABLE_STATUSES)

    private companion object {
        // client_disconnected is ExecuServe's word for a client too slow to read the stream.
        val RETRYABLE_CODES = setOf("rate_limit_exceeded", "server_overloaded", "timeout", "cancelled", "client_disconnected")
        val RETRYABLE_STATUSES = setOf(408, 429, 503, 504)
    }
}

/**
 * Nothing answered at the address: ExecuServe is not running, or listens on another port.
 * Ask the person to start it with [StartExecuServe].
 */
public class ExecuServeUnreachableException(public val url: String, cause: IOException) :
    IOException("Nothing is listening at $url. Is ExecuServe running?", cause)

/**
 * Something answered, but not the way ExecuServe answers: a body that is not the JSON
 * expected, a stream that is not server-sent events, or a stream that closed before it
 * finished. The last usually means the server failed after the reply began and could only
 * close the connection.
 */
public class ExecuServeProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)
