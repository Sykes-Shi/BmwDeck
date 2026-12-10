package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AacTimeoutRecoveryBurstTest {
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
