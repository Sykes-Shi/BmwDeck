package io.github.shaonialife.cardeck.net

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** A manual or automatic start grants one invitation-based recovery to this selected vehicle. */
internal class UniversalInviteRetry(private val target: String) {
    private val used = AtomicBoolean()

    /** Capture the invite sequence at the actual remote reset, before the desktop has finished unwinding. */
    class Connection {
        private val floor = AtomicReference<Int?>(null)
        private val eventReaderEnded = CountDownLatch(1)

        fun eventEnded(reason: String, locallyClosed: Boolean, invitationCount: Int?) {
            if (locallyClosed) return
            if (reason == "connection_reset" && invitationCount != null) {
                floor.compareAndSet(null, invitationCount)
            }
            eventReaderEnded.countDown()
        }

        fun invitationFloor(): Int? = floor.get()

        /** Video and event use separate sockets. EOF wakes the video worker but never authorizes a retry. */
        fun awaitEventEnd(timeoutMillis: Long = 400L) {
            try {
                eventReaderEnded.await(timeoutMillis, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    val available: Boolean get() = !used.get()

    fun claim(connection: Connection?, peer: String?, selected: String?, screenAccepted: Boolean): Int? {
        val floor = connection?.invitationFloor() ?: return null
        if (!screenAccepted || !target.equals(peer, true) || !target.equals(selected, true)) return null
        return floor.takeIf { used.compareAndSet(false, true) }
    }
}
