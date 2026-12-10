package io.github.shaonialife.cardeck.net

import io.github.shaonialife.cardeck.bt.IqooId7RecoveryWindow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalInviteRetryTest {
    private val target = "02:64:00:00:00:0E"
    private val other = "02:64:00:00:00:0F"

    @Test
    fun firstRemoteResetFreezesEvenAZeroInvitationCount() {
        val retry = UniversalInviteRetry(target)
        val connection = UniversalInviteRetry.Connection()
        connection.eventEnded("connection_reset", false, 0)
        connection.eventEnded("connection_reset", false, 3)

        assertEquals(0, connection.invitationFloor())
        assertEquals(0, retry.claim(connection, target.lowercase(), target, screenAccepted = true))
        assertNull(retry.claim(connection, target, target, screenAccepted = true))
    }

    @Test
    fun requiresRemoteResetOfAnObservedConnection() {
        val retry = UniversalInviteRetry(target)
        val connection = UniversalInviteRetry.Connection()
        assertNull(retry.claim(null, target, target, true))
        assertNull(retry.claim(connection, target, target, true))

        connection.eventEnded("connection_reset", true, 4)
        connection.eventEnded("eof", false, 4)
        connection.eventEnded("connection_reset", false, null)
        assertNull(connection.invitationFloor())
        assertNull(retry.claim(connection, target, target, true))
    }

    @Test
    fun unconfirmedScreenChangedVehicleOrStoppedSelectionCannotClaimRecovery() {
        val retry = UniversalInviteRetry(target)
        val connection = UniversalInviteRetry.Connection()
        connection.eventEnded("connection_reset", false, 2)

        assertNull(retry.claim(connection, target, target, screenAccepted = false))
        assertNull(retry.claim(connection, other, target, true))
        assertNull(retry.claim(connection, target, other, true))
        assertNull(retry.claim(connection, target, null, true))
        assertNull(retry.claim(connection, null, target, true))
        assertEquals(2, retry.claim(connection, target, target, true))
    }

    @Test
    fun concurrentConnectionsShareOneRecoveryForTheStart() {
        val retry = UniversalInviteRetry(target)
        val workers = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        try {
            val claims = listOf(4, 7).map { count ->
                val connection = UniversalInviteRetry.Connection()
                connection.eventEnded("connection_reset", false, count)
                workers.submit<Int?> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    retry.claim(connection, target, target, true)
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            val winners = claims.mapNotNull { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, winners.size)
            assertTrue(winners.single() in listOf(4, 7))

            val nextAttempt = UniversalInviteRetry.Connection()
            nextAttempt.eventEnded("connection_reset", false, 12)
            assertNull(retry.claim(nextAttempt, target, target, true))
        } finally {
            start.countDown()
            workers.shutdownNow()
        }
    }

    @Test
    fun resetAfterDesktopAttachBeforeFirstFrameDefersOldEndpointUntilCarInvitesAgain() {
        val retry = UniversalInviteRetry(target)
        val connection = UniversalInviteRetry.Connection()
        val desktop = ProjectionDesktopStartup()
        val invites = CtrlInvitations()
        val attempts = SessionAttemptOwnership<String>()
        val attempt = attempts.begin()
        val network = "car-wifi"
        val ssid = "CarPlay"
        val localIp = "192.0.2.7"
        val receiver = 123L
        assertTrue(attempts.bind(attempt, network))
        invites.acknowledge(100, localIp, receiver.toString())
        desktop.beginRecord()
        attempts.publishVideo(attempt)
        assertTrue(desktop.finishAttach())

        connection.eventEnded("connection_reset", false, invites.count)
        desktop.onEventReaderExit("connection_reset", locallyClosed = false)
        assertFalse(desktop.wasReset)
        assertFalse(attempts.takeProjectedDisconnect(attempt, framesSent = 0))
        val floor = requireNotNull(retry.claim(connection, target, target, screenAccepted = true))
        val window = IqooId7RecoveryWindow(ssid, target, deadlineMillis = 5_000) { attempts.owns(attempt) }
        attempts.cancel()

        assertTrue(window.defersEndpoint(ssid, target, 300))
        assertTrue(window.defersWifi(ssid, 310))
        assertNull(invites.localAddress(310, receiver, floor))
        assertFalse(invites.take(310, setOf(localIp), receiver, floor))

        invites.acknowledge(400, localIp, receiver.toString())
        assertEquals(localIp, invites.localAddress(401, receiver, floor))
        assertTrue(invites.take(402, setOf(localIp), receiver, floor))
        val replacement = attempts.begin()
        assertTrue(attempts.bind(replacement, network))
        assertFalse(window.defersEndpoint(ssid, target, 410))
        assertFalse(invites.take(411, setOf(localIp), receiver, floor))
        assertNull(retry.claim(connection, target, target, screenAccepted = true))
    }

    @Test
    fun retriesOnlyWithAFreshPostResetInvitationFromThisCarOnTheCarWifi() {
        val retry = UniversalInviteRetry(target)
        val connection = UniversalInviteRetry.Connection()
        val invites = CtrlInvitations()
        val carWifi = setOf("192.0.2.7")
        val receiver = 123L
        invites.acknowledge(100, "192.0.2.7", "123")
        connection.eventEnded("connection_reset", false, invites.count)
        val floor = requireNotNull(retry.claim(connection, target, target, true))

        assertNull(invites.localAddress(101, receiver, floor))
        assertFalse(invites.take(101, carWifi, receiver, floor))
        invites.acknowledge(200, "192.0.2.7", "456")
        assertFalse(invites.take(201, carWifi, receiver, floor))
        invites.acknowledge(300, "192.0.2.9", "123")
        assertFalse(invites.take(301, carWifi, receiver, floor))
        invites.acknowledge(400, "192.0.2.7", "123")
        assertFalse(invites.take(16_000, carWifi, receiver, floor))

        invites.acknowledge(16_100, "192.0.2.7", "123")
        assertTrue(invites.localAddress(16_101, receiver, floor) in carWifi)
        assertTrue(invites.take(16_101, carWifi, receiver, floor))
        assertFalse(invites.take(16_102, carWifi, receiver, floor))
    }
}
