package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AacTimeoutRecoveryRearmTest {
    private companion object {
        const val FIRST_PACKET_NS = 10_000_000_000L
        const val PACKET_INTERVAL_NS = 50_000_000L
        const val STABLE_WINDOW_NS = 15_000_000_000L
    }

    @Test
    fun sustainedOutputRearmsOneRecoveryOnlyAfterFifteenSeconds() {
        val recovery = AacTimeoutRecovery()
        recoverOnce(recovery)

        recordBeforeStableWindow(recovery, FIRST_PACKET_NS, count = 300)
        assertTrue(recovery.notePacketSent(FIRST_PACKET_NS + STABLE_WINDOW_NS))
        recoverOnce(recovery)
        assertTimeoutDoesNotRestart(recovery)
    }

    @Test
    fun sparseOutputMustReachTheMinimumPacketCount() {
        val recovery = AacTimeoutRecovery()
        recoverOnce(recovery)

        assertFalse(recovery.notePacketSent(FIRST_PACKET_NS))
        // A gap of exactly one second stays within the continuity limit.
        for (index in 0 until 298) {
            assertFalse(recovery.notePacketSent(FIRST_PACKET_NS + 1_000_000_000L + index * 60_000_000L))
        }
        assertTrue(recovery.notePacketSent(FIRST_PACKET_NS + 1_000_000_000L + 298 * 60_000_000L))
    }

    @Test
    fun packetGapAboveOneSecondStartsAFreshWindow() {
        val recovery = AacTimeoutRecovery()
        recoverOnce(recovery)

        recordBeforeStableWindow(recovery, FIRST_PACKET_NS, count = 160)
        val afterGap = FIRST_PACKET_NS + 159 * PACKET_INTERVAL_NS + 1_001_000_000L
        recordBeforeStableWindow(recovery, afterGap, count = 300)
        assertTrue(recovery.notePacketSent(afterGap + STABLE_WINDOW_NS))
    }

    @Test
    fun backwardTimestampStartsAFreshWindow() {
        val recovery = AacTimeoutRecovery()
        recoverOnce(recovery)

        recordBeforeStableWindow(recovery, FIRST_PACKET_NS, count = 160)
        val afterClockJump = FIRST_PACKET_NS + 4_000_000_000L
        recordBeforeStableWindow(recovery, afterClockJump, count = 300)
        assertTrue(recovery.notePacketSent(afterClockJump + STABLE_WINDOW_NS))
    }

    @Test
    fun failedReplacementFrameDoesNotRestartRecursively() {
        val recovery = AacTimeoutRecovery()
        var attempts = 0
        var restarts = 0

        assertThrows(AacInputTimeout::class.java) {
            recovery.encode(
                isCurrent = { true },
                restart = {
                    restarts += 1
                    true
                },
            ) {
                attempts += 1
                throw AacInputTimeout()
            }
        }
        assertEquals(2, attempts)
        assertEquals(1, restarts)
        assertTimeoutDoesNotRestart(recovery)
    }

    @Test
    fun rearmedRecoveryRespectsSessionCancellation() {
        val recovery = AacTimeoutRecovery()
        recoverOnce(recovery)
        recordBeforeStableWindow(recovery, FIRST_PACKET_NS, count = 300)
        assertTrue(recovery.notePacketSent(FIRST_PACKET_NS + STABLE_WINDOW_NS))

        assertTimeoutDoesNotRestart(recovery, isCurrent = { false })
    }

    private fun recordBeforeStableWindow(recovery: AacTimeoutRecovery, start: Long, count: Int) {
        for (index in 0 until count) {
            assertFalse(recovery.notePacketSent(start + index * PACKET_INTERVAL_NS))
        }
    }

    private fun recoverOnce(recovery: AacTimeoutRecovery) {
        var restarts = 0
        val frame = recovery.encode(
            isCurrent = { true },
            restart = {
                restarts += 1
                true
            },
        ) {
            if (restarts == 0) throw AacInputTimeout()
            42
        }
        assertEquals(42, frame)
        assertEquals(1, restarts)
    }

    private fun assertTimeoutDoesNotRestart(
        recovery: AacTimeoutRecovery,
        isCurrent: () -> Boolean = { true },
    ) {
        assertThrows(AacInputTimeout::class.java) {
            recovery.encode(isCurrent = isCurrent, restart = { error("Unexpected restart") }) {
                throw AacInputTimeout()
            }
        }
    }
}
