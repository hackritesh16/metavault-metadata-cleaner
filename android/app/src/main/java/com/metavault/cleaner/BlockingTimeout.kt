package com.metavault.cleaner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout

/**
 * Runs blocking [block] off the caller's thread and gives up after [millis].
 *
 * `withTimeout { withContext(IO) { blocking } }` does not time out on its own: withContext only
 * observes cancellation once the blocking code returns, so a stuck provider read keeps the caller
 * waiting forever. Awaiting a separate job is cancellable, so the caller is released on time.
 * The abandoned read finishes (or fails) on its own IO thread and its result is dropped.
 */
internal suspend fun <T> blockingWithTimeout(millis: Long, block: () -> T): T {
    val job = CoroutineScope(SupervisorJob() + Dispatchers.IO).async { block() }
    try {
        return withTimeout(millis) { job.await() }
    } catch (e: CancellationException) {
        job.cancel()
        throw e
    }
}
