package io.github.shaonialife.cardeck.audio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One per recorded audio sender. Never open another reader while its predecessor still owns the pipe. */
internal class CaptureHandoff {
    val released = CountDownLatch(1)
    @Volatile var readFailed = false
        private set

    fun noteReadEnd(reason: String?, active: Boolean) {
        readFailed = active && when (reason) {
            "pipe_eof", "pipe_read_failed", "record_read_failed", "record_stalled" -> true
            else -> false
        }
    }

    /** Used by the existing background retry worker. Both releases share the original timeout. */
    fun awaitRetirement(finished: CountDownLatch, timeoutMs: Long = 3_000L): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        return try {
            finished.await(timeoutMs, TimeUnit.MILLISECONDS) &&
                released.await((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }
}
