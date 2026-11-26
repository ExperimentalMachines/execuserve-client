package org.experimentalmachines.execuserve.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.IOException

/**
 * One HTTP exchange that another thread can cancel.
 *
 * A blocking read ignores coroutine cancellation and thread interrupts. What stops it is
 * cancelling the OkHttp [Call], which closes its socket from whichever thread asks; the blocked
 * read then fails, and [cancellable] turns that failure into the cancellation it was.
 * (HttpURLConnection was tried first: its disconnect() waits for the lock a blocked chunked
 * read holds, so a silent stream could not be cancelled until the read timed out.)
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

/**
 * Runs [block] on [Dispatchers.IO] with an [ActiveCall] that is aborted the moment the calling
 * coroutine is cancelled, while [block] may still be blocked in a read. The watcher runs on
 * [Dispatchers.IO] too, so it does not wait for the caller's thread.
 */
internal suspend fun <T> cancellable(block: suspend (ActiveCall) -> T): T = coroutineScope {
    val active = ActiveCall()
    val watcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            active.abort()
        }
    }
    try {
        withContext(Dispatchers.IO) {
            try {
                block(active)
            } catch (failure: IOException) {
                // The call was cancelled under the read because the caller cancelled.
                if (active.isAborted) throw CancellationException("Cancelled.").apply { initCause(failure) }
                throw failure
            }
        }
    } finally {
        watcher.cancel()
    }
}
