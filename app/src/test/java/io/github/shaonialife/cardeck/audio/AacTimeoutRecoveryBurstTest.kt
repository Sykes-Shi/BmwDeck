package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AacTimeoutRecoveryBurstTest {
    private fun gt5AfterFirstRestart() =
        AacTimeoutRecovery(AacTimeoutRecovery.SupplementalWindow.GT5_ID9).also {
            assertRecovery(it, supplemental = false)
        }

    @Test
    fun gt5ResumesOnceAfterObservedThreeSecondBurstWhileDefaultStops() {
        val gt5 = gt5AfterFirstRestart()
        val standard = AacTimeoutRecovery()
        assertRecovery(standard, supplemental = false)
        for (recovery in listOf(gt5, standard)) {
            recordPackets(recovery, FIRST_PACKET_NANOS, packets = 151, durationNanos = 3_054_000_000L)
        }
        assertTimeout(standard)
        assertRecovery(gt5, supplemental = true)
        recordPackets(gt5, SECOND_PACKET_NANOS, packets = 151, durationNanos = 3_054_000_000L)
        assertTimeout(gt5)
    }

    @Test
    fun gt5RequiresBothProgressThresholds() {
        val short = gt5AfterFirstRestart()
        recordPackets(short, FIRST_PACKET_NANOS, packets = 64, durationNanos = 1_499_999_999L)
        assertTimeout(short)
        val sparse = gt5AfterFirstRestart()
        recordPackets(sparse, FIRST_PACKET_NANOS, packets = 63, durationNanos = 1_500_000_000L)
        assertTimeout(sparse)
        val exact = gt5AfterFirstRestart()
        recordPackets(exact, FIRST_PACKET_NANOS, packets = 64, durationNanos = 1_500_000_000L)
        assertRecovery(exact, supplemental = true)
    }

    @Test
    fun gt5DoesNotCombinePacketsAcrossPauseOrGap() {
        assertTimeout(gt5AfterFirstRestart())
        val interrupted = gt5AfterFirstRestart()
        recordPackets(interrupted, FIRST_PACKET_NANOS, packets = 130, durationNanos = 3_000_000_000L)
        interrupted.clearPacketProgress()
        assertTimeout(interrupted)
        val gap = gt5AfterFirstRestart()
        recordPackets(gap, FIRST_PACKET_NANOS, packets = 46, durationNanos = 1_000_000_000L)
        recordPackets(gap, FIRST_PACKET_NANOS + 2_000_000_001L, packets = 46, durationNanos = 1_000_000_000L)
        assertTimeout(gap)
    }

    @Test
    fun twoSecondGt5BurstGetsOneSupplementalRestartAndLogsItsOwnPacketWindow() {
        val gt5 = gt5AfterFirstRestart()
        val lines = mutableListOf<String>()
        fun stall() {
            var restarted = false
            gt5.encode(
                isCurrent = { true },
                restart = { restarted = true; true },
                onDecision = { lines.add(it) },
            ) { if (!restarted) throw AacInputTimeout("after_dequeue", 10, false, 101_000L) }
        }
        recordPackets(gt5, FIRST_PACKET_NANOS, packets = 87, durationNanos = 1_994_000_000L)
        stall()
        assertEquals(true, lines.single().contains("stableMs=1994 stablePackets=87 restarts=1 action=supplemental"))
        recordPackets(gt5, SECOND_PACKET_NANOS, packets = 91, durationNanos = 1_990_000_000L)
        assertThrows(AacInputTimeout::class.java) { stall() }
        assertEquals(true, lines.last().endsWith("restarts=2 action=limit"))
    }

    @Test
    fun noProgressAndFastRepeatStayBlockedOnGt5() {
        val gt5 = gt5AfterFirstRestart()
        recordPackets(gt5, FIRST_PACKET_NANOS, packets = 6, durationNanos = 130_000_000L)
        val lines = mutableListOf<String>()
        assertThrows(AacInputTimeout::class.java) {
            gt5.encode(
                isCurrent = { true },
                restart = { error("unexpected restart") },
                onDecision = { lines.add(it) },
            ) { throw AacInputTimeout() }
        }
        assertEquals(true, lines.single().contains("stableMs=130 stablePackets=6 restarts=1 action=insufficient_progress"))
    }

    @Test
    fun gt5RespectsCancellationAndRearmsOnlyAfterFullStableWindow() {
        val recovery = gt5AfterFirstRestart()
        recordPackets(recovery, FIRST_PACKET_NANOS, packets = 121, durationNanos = 2_600_000_000L)
        assertTimeout(recovery, isCurrent = { false })
        assertRecovery(recovery, supplemental = true)
        recordPackets(recovery, SECOND_PACKET_NANOS, packets = 299, durationNanos = FULL_NANOS)
        assertTimeout(recovery)
        recovery.notePacketSent(SECOND_PACKET_NANOS + FULL_NANOS + 20_000_000L)
        assertRecovery(recovery, supplemental = false)
    }

    @Test
    fun sustainedPacketsEarnOnlyOneSupplementalRecovery() {
        val recovery = AacTimeoutRecovery()
        assertRecovery(recovery, supplemental = false)
        recordPackets(recovery, FIRST_PACKET_NANOS, packets = 200, durationNanos = SHORT_NANOS)
        assertRecovery(recovery, supplemental = true)

        recordPackets(recovery, SECOND_PACKET_NANOS, packets = 200, durationNanos = SHORT_NANOS)
        assertTimeout(recovery)
    }

    @Test
    fun fullStableWindowReplenishesBothRecoveries() {
        val recovery = AacTimeoutRecovery()
        assertRecovery(recovery, supplemental = false)
        recordPackets(recovery, FIRST_PACKET_NANOS, packets = 200, durationNanos = SHORT_NANOS)
        assertRecovery(recovery, supplemental = true)

        recordPackets(recovery, SECOND_PACKET_NANOS, packets = 300, durationNanos = FULL_NANOS)
        assertRecovery(recovery, supplemental = false)
        recordPackets(recovery, THIRD_PACKET_NANOS, packets = 200, durationNanos = SHORT_NANOS)
        assertRecovery(recovery, supplemental = true)
    }

    @Test
    fun adequatePacketCountWithoutFiveSecondsDoesNotEarnRecovery() {
        val recovery = AacTimeoutRecovery()
        assertRecovery(recovery, supplemental = false)
        recordPackets(recovery, FIRST_PACKET_NANOS, packets = 200, durationNanos = SHORT_NANOS - 1)
        assertTimeout(recovery)
    }

    @Test
    fun adequateDurationWithoutTwoHundredPacketsDoesNotEarnRecovery() {
        val recovery = AacTimeoutRecovery()
        assertRecovery(recovery, supplemental = false)
        recordPackets(recovery, FIRST_PACKET_NANOS, packets = 199, durationNanos = SHORT_NANOS)
        assertTimeout(recovery)
    }

    @Test
    fun packetGapBreaksSupplementalProof() {
        val recovery = AacTimeoutRecovery()
        assertRecovery(recovery, supplemental = false)
        recordPackets(recovery, FIRST_PACKET_NANOS, packets = 100, durationNanos = 2_500_000_000L)
        recordPackets(recovery, FIRST_PACKET_NANOS + 3_600_000_000L, packets = 145, durationNanos = 3_600_000_000L)
        assertTimeout(recovery)
    }

    @Test
    fun canceledSessionDoesNotUseEarnedSupplementalRecovery() {
        val recovery = AacTimeoutRecovery()
        assertRecovery(recovery, supplemental = false)
        recordPackets(recovery, FIRST_PACKET_NANOS, packets = 200, durationNanos = SHORT_NANOS)
        assertTimeout(recovery, isCurrent = { false })
    }

    @Test
    fun immediateRepeatWithoutPacketsRemainsTerminal() {
        val recovery = AacTimeoutRecovery()
        assertRecovery(recovery, supplemental = false)
        assertTimeout(recovery)
    }

    @Test
    fun failedSupplementalReplacementCannotStartThirdRecovery() {
        val recovery = AacTimeoutRecovery()
        assertRecovery(recovery, supplemental = false)
        recordPackets(recovery, FIRST_PACKET_NANOS, packets = 200, durationNanos = SHORT_NANOS)
        var attempts = 0
        var restarts = 0
        var supplemental = 0
        assertThrows(AacInputTimeout::class.java) {
            recovery.encode(
                isCurrent = { true },
                restart = {
                    restarts++
                    true
                },
                onSupplemental = { supplemental++ },
            ) {
                attempts++
                throw AacInputTimeout()
            }
        }
        assertEquals(2, attempts)
        assertEquals(1, restarts)
        assertEquals(1, supplemental)
        assertTimeout(recovery)
    }

    private fun assertRecovery(recovery: AacTimeoutRecovery, supplemental: Boolean) {
        var restarts = 0
        var supplementalRuns = 0
        val result = recovery.encode(
            isCurrent = { true },
            restart = {
                restarts++
                true
            },
            onSupplemental = { supplementalRuns++ },
        ) {
            if (restarts == 0) throw AacInputTimeout()
            42
        }
        assertEquals(42, result)
        assertEquals(1, restarts)
        assertEquals(if (supplemental) 1 else 0, supplementalRuns)
    }

    private fun assertTimeout(recovery: AacTimeoutRecovery, isCurrent: () -> Boolean = { true }) {
        assertThrows(AacInputTimeout::class.java) {
            recovery.encode(
                isCurrent = isCurrent,
                restart = { error("Unexpected restart") },
                onSupplemental = { error("Unexpected supplemental recovery") },
            ) { throw AacInputTimeout() }
        }
    }

    private fun recordPackets(recovery: AacTimeoutRecovery, start: Long, packets: Int, durationNanos: Long) {
        for (index in 0 until packets) {
            recovery.notePacketSent(start + durationNanos * index / (packets - 1))
        }
    }

    private companion object {
        const val FIRST_PACKET_NANOS = 10_000_000_000L
        const val SECOND_PACKET_NANOS = 30_000_000_000L
        const val THIRD_PACKET_NANOS = 55_000_000_000L
        const val SHORT_NANOS = 5_000_000_000L
        const val FULL_NANOS = 15_000_000_000L
    }
}
