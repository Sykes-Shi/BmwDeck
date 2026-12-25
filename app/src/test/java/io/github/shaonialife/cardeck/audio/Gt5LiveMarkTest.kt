package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Gt5LiveMarkTest {
    private val audio = AudioFlow(3L, true, 11L, 11L, 7L, 6_206L, null)
    private val sample = SoundCheck(100L, Playback.PLAYING, 43_072L, true, true, true, false, false, audio)
    private fun offer(s: SoundCheck = sample) = Gt5LiveMark.offer(s, 5L, gt5Aac = true, ready = true)

    @Test fun playingWithLiveSignalOnlyOffersTheActionOnAnExplicitMark() {
        assertFalse(sample.canOfferRetry)
        val mark = checkNotNull(offer())
        assertTrue(mark.valid(sample.copy(at = 15_100L), 5L))
        assertFalse(mark.valid(sample.copy(at = 15_101L), 5L))
        assertFalse(mark.valid(sample.copy(at = 99L), 5L))
        assertFalse(mark.valid(sample, 6L))
        assertFalse(mark.valid(sample, null))
        assertFalse(mark.valid(sample.copy(flow = audio.copy(senderId = 4L)), 5L))
        assertFalse(mark.stillSending(audio, 15_101L, 5L))
        assertFalse(mark.stillSending(audio, 100L, 6L))
        assertTrue(mark.stillSending(audio, 100L, 5L))
    }

    @Test fun ordinaryOffersAreUnaffectedAndNoAutoRetryIsCreated() {
        assertNull(Gt5LiveMark.offer(sample, 5L, gt5Aac = false, ready = true))
        assertNull(Gt5LiveMark.offer(sample, 5L, gt5Aac = true, ready = false))
        assertNull(Gt5LiveMark.offer(sample, null, gt5Aac = true, ready = true))
        val gate = Gt5AacAutoRecovery()
        for (n in 0L..20L) {
            assertFalse(gate.claim(sample.copy(at = 1_000L * n), null, 5L, true))
        }
        assertFalse(AudioRetryCause.CONFIRMED_LIVE.allowBeforePlayback(true))
    }

    @Test fun missingOrStalePlaybackAndBorrowedAudioBlockBothOfferAndTap() {
        val mark = checkNotNull(offer())
        for (s in listOf(
            sample.copy(playback = Playback.UNKNOWN), sample.copy(playback = Playback.PAUSED),
            sample.copy(shared = false), sample.copy(enabled = false), sample.copy(receiverBusy = true),
            sample.copy(normalMode = false), sample.copy(loanPending = true), sample.copy(flow = null),
        )) {
            assertNull(offer(s))
            assertFalse(mark.valid(s, 5L))
        }
    }

    @Test fun requireRecentSignalAndOutputAgainBeforeRetiringTheOldSender() {
        val mark = checkNotNull(offer())
        for (flow in listOf(
            audio.copy(packets = 23L), audio.copy(running = false), audio.copy(failure = "stopped"),
            audio.copy(sendAgeMs = 501L), audio.copy(signalAgeMs = 501L), audio.copy(readAgeMs = 501L),
            audio.copy(sendAgeMs = null), audio.copy(signalAgeMs = null), audio.copy(readAgeMs = null),
        )) {
            assertNull(offer(sample.copy(flow = flow)))
            assertFalse(mark.valid(sample.copy(flow = flow), 5L))
            assertFalse(mark.stillSending(flow, sample.at, 5L))
        }
    }
}
