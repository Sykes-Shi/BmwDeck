package io.github.shaonialife.cardeck.bt

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalBluetoothRunTest {
    private val target = "02:64:00:00:00:01"

    @Test fun onlyWaitForACallbackWhenTheListenerOpened() {
        val run = UniversalBluetoothRun(target) { true }
        assertEquals(8_000L, run.callbackWaitMillis(listening = true))
        assertEquals(0L, run.callbackWaitMillis(listening = false))
    }

    @Test fun aCallbackCanWinWhileAnOutboundConnectIsBlocked() {
        val run = UniversalBluetoothRun(target) { true }
        val inbound = Any()
        val outbound = Any()
        assertTrue(run.canDial(target))
        assertTrue(run.claim(target.lowercase(), inbound))
        assertFalse(run.claim(target, outbound))
        assertFalse(run.canDial(target))
        run.release(outbound)
        assertTrue(run.owns(inbound))
        run.release(inbound)
        assertTrue(run.canDial(target))
        assertTrue(run.claim(target, outbound))
        run.release(inbound)
        assertTrue(run.owns(outbound))
    }

    @Test fun aDifferentCarAndLateEventsAfterCancellationAreIgnored() {
        var current = true
        val run = UniversalBluetoothRun(target) { current }
        val socket = Any()
        assertFalse(run.canDial(null))
        assertFalse(run.claim("02:64:00:00:00:02", socket))
        assertTrue(run.claim(target, socket))
        current = false
        assertFalse(run.owns(socket))
        run.release(socket)
        assertFalse(run.canDial(target))
    }

    @Test fun overlappingAcceptedAndDialledConnectionsHaveOneOwner() {
        val start = CountDownLatch(1)
        val done = CountDownLatch(2)
        val won = AtomicInteger()
        val run = UniversalBluetoothRun(target) { true }
        repeat(2) {
            Thread {
                start.await()
                if (run.claim(target, Any())) won.incrementAndGet()
                done.countDown()
            }.start()
        }
        start.countDown()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertEquals(1, won.get())
    }
}
