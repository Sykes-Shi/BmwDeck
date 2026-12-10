package io.github.shaonialife.cardeck.net

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalEventOrderingTest {
    private val target = "02:64:00:00:00:0E"

    @Test(timeout = 5000)
    fun videoEndCanObserveALaterRemoteReset() {
        val connection = UniversalInviteRetry.Connection()
        val retry = UniversalInviteRetry(target)
        val waiting = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val result = worker.submit<Int?> {
                waiting.countDown()
                connection.awaitEventEnd(3000)
                retry.claim(connection, target, target, true)
            }
            assertTrue(waiting.await(1, TimeUnit.SECONDS))
            connection.eventEnded("connection_reset", true, 4)
            assertFalse(result.isDone)
            connection.eventEnded("connection_reset", false, 5)
            assertEquals(5, result.get(1, TimeUnit.SECONDS))
            assertFalse(retry.available)
        } finally {
            worker.shutdownNow()
        }
    }

    @Test(timeout = 2000)
    fun aCompletedReaderDoesNotWaitAgain() {
        for (reason in listOf("connection_reset", "eof", "io_error")) {
            val connection = UniversalInviteRetry.Connection()
            connection.eventEnded(reason, false, 2)
            connection.awaitEventEnd(5000)
            assertEquals(if (reason == "connection_reset") 2 else null, connection.invitationFloor())
        }
    }

    @Test(timeout = 2000)
    fun timeoutOrLocalCloseDoesNotAuthorizeARecovery() {
        val connection = UniversalInviteRetry.Connection()
        val retry = UniversalInviteRetry(target)
        connection.eventEnded("connection_reset", true, 7)
        connection.awaitEventEnd(5)
        assertNull(retry.claim(connection, target, target, true))
        assertTrue(retry.available)
    }
}
