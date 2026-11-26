package org.experimentalmachines.execuserve.client

import java.io.IOException

/**
 * ExecuServe answered with an error, in OpenAI's shape.
 *
 * [code] is what to branch on; the ones worth handling:
 * - `invalid_api_key` (401): the key was revoked or mistyped; ask for a new one.
 * - `model_not_found` (404): the model is not installed; [message] lists what is.
 * - `context_length_exceeded` (400): prompt and reply do not fit the model's window.
 * - `rate_limit_exceeded` (429) and `server_overloaded` (503): wait [retryAfterSeconds] and retry.
 * - `model_load_failed` (500): usually out of memory; a smaller model or window may load.
 */
public class ExecuServeException(
    public val httpStatus: Int,
    public val type: String?,
    public val code: String?,
    public val param: String?,
    message: String,
    /** From `Retry-After`, when the server sent one. */
    public val retryAfterSeconds: Int? = null,
) : IOException(message) {
    /** Whether the same request may succeed later without changing it. */
    public val isRetryable: Boolean get() = httpStatus == 429 || httpStatus == 503 || httpStatus == 408
}

/**
 * Nothing answered at the address: ExecuServe is not running, or listens on another port.
 * Ask the person to start it with [StartExecuServe].
 */
public class ExecuServeUnreachableException(public val url: String, cause: IOException) :
    IOException("Nothing is listening at $url. Is ExecuServe running?", cause)
