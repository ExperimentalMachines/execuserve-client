package org.experimentalmachines.execuserve.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One HTTP exchange that another thread can cancel.
 *
 * A blocking read ignores coroutine cancellation and thread interrupts. What stops it is
 * cancelling the OkHttp [Call], which closes its socket from whichever thread asks; the blocked
 * read then fails. (HttpURLConnection was tried first: its disconnect() waits for the lock a
 * blocked chunked read holds, so a silent stream could not be cancelled until the read timed out.)
 */
internal class ActiveCall {
    private var call: Call? = null
    private var aborted = false

    val isAborted: Boolean get() = synchronized(this) { aborted }

    /** Registers [started]; if this exchange was already aborted, cancels it at once. */
    fun attach(started: Call) {
        val abortNow = synchronized(this) {
            call = started
            aborted
        }
        if (abortNow) started.cancel()
    }

    fun abort() {
        val current = synchronized(this) {
            aborted = true
            call
        }
        current?.cancel()
    }
}

/** Where the blocking work runs. Cancellation does not wait for a thread from it. */
internal val blockingExecutor: Executor = Dispatchers.IO.asExecutor()

/**
 * Runs the blocking [block] on [blockingExecutor] and suspends until it finishes.
 *
 * Cancelling the caller aborts the exchange from the cancelling thread itself
 * (`invokeOnCancellation` runs synchronously there), so it needs no free worker: even with every
 * IO thread busy, the caller is released at once and the socket, if one is open yet, is closed.
 * The block then fails on its own thread and its outcome is dropped.
 *
 * Because an outcome can be dropped, [block] must not return anything that needs closing: it
 * closes what it opens before returning (the callers read and close each response inside it).
 */
internal suspend fun <T> cancellable(block: (ActiveCall) -> T): T {
    val active = ActiveCall()
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { active.abort() }
        blockingExecutor.execute {
            if (active.isAborted) return@execute
            val outcome = runCatching { block(active) }
            val failure = outcome.exceptionOrNull()
            when {
                failure == null -> continuation.resume(outcome.getOrThrow())
                // Failing because the caller cancelled: the continuation is already cancelled.
                active.isAborted && (failure is IOException || failure is CancellationException) -> Unit
                else -> continuation.resumeWithException(failure)
            }
        }
    }
}
