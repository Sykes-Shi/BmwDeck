package io.github.shaonialife.cardeck.bt

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothListenerOwnerTest {
    private class Listener(private val onClose: () -> Unit = {}) : Closeable {
        var closed = false
        override fun close() {
            closed = true
            onClose()
        }
    }

    private val address = "02:64:00:00:00:12"
    private val other = "02:64:00:00:00:13"

    @Test fun optedOutFailureClosesListenerWithoutOpeningAnother() {
        val owner = BluetoothListenerOwner<Listener>()
        val first = Listener()
        val run = requireNotNull(owner.start(address, false) { first })
        val result = owner.recover(run, { address }) { error("must not reopen") }
        assertEquals(BluetoothListenerOwner.Recovery.DISABLED, result)
        assertTrue(first.closed)
        assertFalse(owner.isRunning)
        assertFalse(owner.isActive)
    }

    @Test fun eligibleRunReopensSecureFactoryOnceThenStopsOnNextFailure() {
        val owner = BluetoothListenerOwner<Listener>()
        val first = Listener()
        val second = Listener()
        val run = requireNotNull(owner.start(address, true) { first })
        assertEquals(BluetoothListenerOwner.Recovery.REOPENED, owner.recover(run, { address.lowercase() }) { second })
        assertTrue(first.closed)
        assertSame(second, owner.socket(run))
        assertTrue(owner.isRunning)
        assertEquals(BluetoothListenerOwner.Recovery.EXHAUSTED, owner.recover(run, { address }) { error("third listener") })
        assertTrue(second.closed)
        assertFalse(owner.isActive)
    }

    @Test fun missingOrChangedTargetCannotStartRecovery() {
        for ((initial, selected) in listOf(null to null, address to null, address to other)) {
            val owner = BluetoothListenerOwner<Listener>()
            val first = Listener()
            val run = requireNotNull(owner.start(initial, true) { first })
            assertEquals(
                BluetoothListenerOwner.Recovery.TARGET_CHANGED,
                owner.recover(run, { selected }) { error("wrong target") },
            )
            assertTrue(first.closed)
            assertFalse(owner.isRunning)
        }
    }

    @Test fun targetChangeWhileClosingFailedListenerDoesNotOpenReplacement() {
        val owner = BluetoothListenerOwner<Listener>()
        var selected = address
        val run = requireNotNull(owner.start(address, true) { Listener { selected = other } })
        assertEquals(
            BluetoothListenerOwner.Recovery.TARGET_CHANGED,
            owner.recover(run, { selected }) { error("target changed before open") },
        )
        assertFalse(owner.isActive)
    }

    @Test fun targetChangeDuringReopenClosesLateReplacement() {
        val owner = BluetoothListenerOwner<Listener>()
        var selected = address
        val run = requireNotNull(owner.start(address, true) { Listener() })
        val replacement = Listener()
        assertEquals(BluetoothListenerOwner.Recovery.TARGET_CHANGED, owner.recover(run, { selected }) {
            selected = other
            replacement
        })
        assertTrue(replacement.closed)
        assertFalse(owner.isActive)
    }

    @Test fun stoppedRunDoesNotTreatCancellationAsRecovery() {
        val owner = BluetoothListenerOwner<Listener>()
        val first = Listener()
        val run = requireNotNull(owner.start(address, true) { first })
        owner.stop()
        assertEquals(BluetoothListenerOwner.Recovery.STALE, owner.recover(run, { address }) { error("cancelled") })
        assertTrue(first.closed)
        assertNull(owner.socket(run))
        assertFalse(owner.isRunning)
    }

    @Test fun stopDuringReopenDiscardsCandidateAndDoesNotResurrectListener() {
        val owner = BluetoothListenerOwner<Listener>()
        val run = requireNotNull(owner.start(address, true) { Listener() })
        val replacement = Listener()
        assertEquals(BluetoothListenerOwner.Recovery.STALE, owner.recover(run, { address }) {
            assertFalse(owner.isRunning)
            owner.stop()
            replacement
        })
        assertTrue(replacement.closed)
        assertFalse(owner.isActive)
    }

    @Test(timeout = 5000) fun stopDoesNotWaitForBlockedReopenFactory() {
        val owner = BluetoothListenerOwner<Listener>()
        val run = requireNotNull(owner.start(address, true) { Listener() })
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val result = AtomicReference<BluetoothListenerOwner.Recovery?>()
        val replacement = Listener()
        val opener = Thread {
            result.set(owner.recover(run, { address }) {
                entered.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                replacement
            })
        }
        opener.start()
        var stopper: Thread? = null
        try {
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            stopper = Thread {
                owner.stop()
                stopped.countDown()
            }.also { it.start() }
            assertTrue("stop must not wait for socket open", stopped.await(1, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            opener.join(1500)
            stopper?.join(1500)
        }
        assertEquals(BluetoothListenerOwner.Recovery.STALE, result.get())
        assertTrue(replacement.closed)
        assertFalse(owner.isRunning)
    }

    @Test fun restartDuringReopenKeepsNewGenerationWhenOldOpenAndFinallyArrive() {
        val owner = BluetoothListenerOwner<Listener>()
        val old = requireNotNull(owner.start(address, true) { Listener() })
        val staleReplacement = Listener()
        val freshListener = Listener()
        lateinit var fresh: BluetoothListenerOwner.Run<Listener>
        assertEquals(BluetoothListenerOwner.Recovery.STALE, owner.recover(old, { address }) {
            owner.stop()
            fresh = requireNotNull(owner.start(address, true) { freshListener })
            staleReplacement
        })
        owner.finish(old)
        assertNotEquals(old.id, fresh.id)
        assertTrue(staleReplacement.closed)
        assertFalse(freshListener.closed)
        assertSame(freshListener, owner.socket(fresh))
        assertTrue(owner.isRunning)
    }

    @Test fun restartDuringInitialOpenDoesNotInstallOrReleaseOldSocketIntoNewRun() {
        val owner = BluetoothListenerOwner<Listener>()
        val stale = Listener()
        val freshListener = Listener()
        lateinit var fresh: BluetoothListenerOwner.Run<Listener>
        val old = owner.start(address, true) {
            owner.stop()
            fresh = requireNotNull(owner.start(address, true) { freshListener })
            stale
        }
        assertNull(old)
        assertTrue(stale.closed)
        assertFalse(freshListener.closed)
        assertSame(freshListener, owner.socket(fresh))
    }

    @Test fun reopenIOExceptionStopsRunAndOnlyANewStartReceivesANewAllowance() {
        val owner = BluetoothListenerOwner<Listener>()
        val first = Listener()
        val run = requireNotNull(owner.start(address, true) { first })
        assertThrows(IOException::class.java) {
            owner.recover(run, { address }) { throw IOException("local listen failure") }
        }
        assertTrue(first.closed)
        assertFalse(owner.isActive)
        assertEquals(BluetoothListenerOwner.Recovery.STALE, owner.recover(run, { address }) { error("old allowance") })
        val next = requireNotNull(owner.start(address, true) { Listener() })
        assertEquals(BluetoothListenerOwner.Recovery.REOPENED, owner.recover(next, { address }) { Listener() })
    }

    @Test fun initialOpenFailureLeavesNoRunningFlagOrReservedGeneration() {
        val owner = BluetoothListenerOwner<Listener>()
        assertThrows(IOException::class.java) { owner.start(address, true) { throw IOException("listen failure") } }
        assertFalse(owner.isActive)
        assertFalse(owner.isRunning)
        assertTrue(owner.start(address, true) { Listener() } != null)
    }

    @Test fun optInValueIsFrozenForEachStart() {
        for (initial in listOf(false, true)) {
            val owner = BluetoothListenerOwner<Listener>()
            var setting = initial
            val run = requireNotNull(owner.start(address, setting) { Listener() })
            setting = !setting
            assertNotEquals(setting, run.recoveryEnabled)
            val expected = if (initial) BluetoothListenerOwner.Recovery.REOPENED else BluetoothListenerOwner.Recovery.DISABLED
            assertEquals(expected, owner.recover(run, { address }) { Listener() })
        }
    }
}
