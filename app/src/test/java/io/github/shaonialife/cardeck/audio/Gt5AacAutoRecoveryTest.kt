package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Gt5AacAutoRecoveryTest {
    private val stopped = SoundCheck(
        0L, Playback.PLAYING, 181_622L, true, true, true, false, false,
        AudioFlow(1L, false, 20_969L, 20_969L, 21_026L, 21_789L, AudioRetryCause.AAC_TIMEOUT.label, true),
    )

    private fun Gt5AacAutoRecovery.poll(
        ms: Long,
        sample: SoundCheck = stopped,
        cause: AudioRetryCause? = AudioRetryCause.AAC_TIMEOUT,
        epoch: Long? = 0L,
        ready: Boolean = true,
    ) = claim(sample.copy(at = ms), cause, epoch, ready)

    private fun Gt5AacAutoRecovery.sending(ms: Long, packets: Long, id: Long = 2L) {
        val fresh = AudioFlow(id, true, 25L, 25L, 25L, packets, null)
        assertFalse(poll(ms, stopped.copy(flow = fresh), cause = null))
    }

    private fun used(): Gt5AacAutoRecovery = Gt5AacAutoRecovery().apply {
        assertFalse(poll(0L))
        assertTrue(poll(1_000L))
    }

    @Test fun twoLiveSamplesOfSameStoppedSenderClaimOnlyOnce() {
        val gate = Gt5AacAutoRecovery()
        assertFalse(gate.poll(0L))
        assertFalse(gate.poll(999L))
        assertTrue(gate.poll(1_000L))
        for (i in 2L..35L) assertFalse(gate.poll(i * 1_000L))
    }

    @Test fun onlyConfirmedAacTimeoutQualifiesEvenIfManualRecoveryIsAvailable() {
        for (cause in listOf(null, AudioRetryCause.CAPTURE_LOST, AudioRetryCause.SILENCE, AudioRetryCause.RETIRED)) {
            val gate = Gt5AacAutoRecovery()
            for (i in 0L..4L) assertFalse(gate.poll(i * 1_000L, cause = cause))
        }
        val flow = checkNotNull(stopped.flow)
        val running = stopped.copy(flow = flow.copy(running = true, signalAgeMs = null, readAgeMs = 2L))
        val gate = Gt5AacAutoRecovery()
        assertFalse(gate.poll(0L, running))
        assertFalse(gate.poll(1_000L, running))
        assertFalse(gate.poll(2_000L, stopped.copy(flow = flow.copy(failure = null))))
    }

    @Test fun pauseCallLoanAndLossOfGrantCancelPendingConfirmation() {
        for (unavailable in listOf(
            stopped.copy(playback = Playback.PAUSED), stopped.copy(playback = Playback.UNKNOWN),
            stopped.copy(normalMode = false), stopped.copy(loanPending = true), stopped.copy(receiverBusy = true),
            stopped.copy(shared = false), stopped.copy(enabled = false), stopped.copy(flow = null),
        )) {
            val gate = Gt5AacAutoRecovery()
            assertFalse(gate.poll(0L))
            assertFalse(gate.poll(1_000L, unavailable))
            assertFalse(gate.poll(2_000L))
            assertTrue(gate.poll(3_000L))
        }
    }

    @Test fun senderEpochBusyAndDelayedTicksCannotReuseStaleSamples() {
        val gate = Gt5AacAutoRecovery()
        assertFalse(gate.poll(0L))
        assertFalse(gate.poll(1_000L, ready = false))
        assertFalse(gate.poll(2_000L))
        assertFalse(gate.poll(3_000L, epoch = null))
        assertFalse(gate.poll(4_000L))
        assertFalse(gate.poll(5_000L, epoch = 1L))
        assertFalse(gate.poll(8_000L, epoch = 1L))
        val other = stopped.copy(flow = checkNotNull(stopped.flow).copy(senderId = 2L))
        assertFalse(gate.poll(9_000L, other, epoch = 1L))
        assertTrue(gate.poll(10_000L, other, epoch = 1L))
    }

    @Test fun newSenderOrShortRecoveryDoesNotRefreshTheBudget() {
        val gate = used()
        for (i in 0L..14L) gate.sending((i + 2) * 1_000L, 46L * i)
        val failed = stopped.copy(flow = checkNotNull(stopped.flow).copy(senderId = 2L))
        assertFalse(gate.poll(17_000L, failed))
        assertFalse(gate.poll(18_000L, failed))
        // A later manual restart must be able to earn a fresh budget on the same recorded track.
        for (i in 0L..15L) gate.sending((i + 19) * 1_000L, 20L * i, id = 3L)
        val next = stopped.copy(flow = checkNotNull(stopped.flow).copy(senderId = 3L))
        assertFalse(gate.poll(35_000L, next))
        assertTrue(gate.poll(36_000L, next))
    }

    @Test fun staleCountersAndSeparateSendersDoNotAddUpToSustainedOutput() {
        for (split in 0..3) {
            val gate = used()
            for (i in 0L..16L) {
                val id = if (split == 1 && i >= 8L) 3L else 2L
                val packets = when (split) {
                    0 -> 10L * i
                    2 -> if (i == 8L) 7L * 40L else i * 40L
                    else -> 40L * i
                }
                val time = (i + 2) * 1_000L + if (split == 3 && i >= 8L) 2_000L else 0L
                gate.sending(time, packets, id)
            }
            assertFalse(gate.poll(21_000L))
            assertFalse(gate.poll(22_000L))
        }
    }
}
