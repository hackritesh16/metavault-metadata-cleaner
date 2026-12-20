package com.metavault.cleaner

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BlockingTimeoutTest {
    @Test fun returnsResultWhenBlockFinishesInTime() = runBlocking {
        assertEquals(42, blockingWithTimeout(2_000) { 42 })
    }

    @Test fun releasesCallerWhileBlockingCodeIsStillStuck() = runBlocking {
        val started = System.nanoTime()
        try {
            blockingWithTimeout(150) { Thread.sleep(3_000); 1 }
            fail("expected a timeout")
        } catch (_: TimeoutCancellationException) {
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("timeout fired after ${elapsedMs}ms", elapsedMs < 1_500)
        }
    }

    @Test fun propagatesFailuresFromTheBlock() = runBlocking {
        try {
            blockingWithTimeout(2_000) { error("unreadable") }
            fail("expected a failure")
        } catch (e: IllegalStateException) {
            assertEquals("unreadable", e.message)
        }
    }
}
