package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Gt5StoppedAudioTest {
    private fun checkState(
        cause: AudioRetryCause,
        playback: Playback,
        gt5: Boolean = true,
    ): SoundCheck {
        val flow = AudioFlow(
            1L, cause == AudioRetryCause.SILENCE, 0L, null, 120L, 430L,
            cause.label, cause.allowBeforePlayback(gt5),
        )
        return SoundCheck(20_000L, playback, null, true, true, true, false, false, flow)
    }

    @Test fun confirmedStopBeforeFirstPlayOffersManualRecoveryOnGt5() {
        for (cause in listOf(AudioRetryCause.AAC_TIMEOUT, AudioRetryCause.CAPTURE_LOST)) {
            for (playback in listOf(Playback.PAUSED, Playback.UNKNOWN)) {
                val mark = checkState(cause, playback)
                assertTrue(mark.canOfferRetry)
                assertTrue(mark.label.contains("采音已停"))
                assertTrue(mark.label.contains("暂无发包"))
                assertTrue(mark.advice(true).contains("仅恢复声音"))
                assertFalse(mark.advice(false).contains("仅恢复声音"))
                assertFalse(checkState(cause, playback, gt5 = false).canOfferRetry)
            }
        }
    }

    @Test fun runningSilenceOrRetirementDoesNotQualifyBeforePlay() {
        for (cause in listOf(AudioRetryCause.SILENCE, AudioRetryCause.RETIRED)) {
            assertFalse(checkState(cause, Playback.PAUSED).canOfferRetry)
            assertFalse(checkState(cause, Playback.UNKNOWN).canOfferRetry)
            assertTrue(checkState(cause, Playback.PLAYING).canOfferRetry)
        }
    }

    @Test fun stoppedAudioDoesNotBypassOwnershipOrSharingChecks() {
        val mark = checkState(AudioRetryCause.AAC_TIMEOUT, Playback.UNKNOWN)
        val flow = checkNotNull(mark.flow)
        listOf(
            mark.copy(enabled = false), mark.copy(shared = false), mark.copy(loanPending = true),
            mark.copy(normalMode = false), mark.copy(receiverBusy = true), mark.copy(flow = null),
            mark.copy(flow = flow.copy(failure = null)), mark.copy(flow = flow.copy(running = true)),
        ).forEach { assertFalse(it.toString(), it.canOfferRetry) }
    }

    @Test fun playbackAndCallRejectionsHaveDifferentHints() {
        val paused = AudioRetryBlock.check(true, false, true, { true }, { true }, { false })
        assertEquals(AudioRetryBlock.PLAYBACK_INACTIVE, paused)
        assertTrue(checkNotNull(paused).hint.contains("先播放"))
        assertEquals(
            AudioRetryBlock.PHONE_MODE,
            AudioRetryBlock.check(true, false, true, { true }, { false }, { error("blocked before playback") }),
        )
        assertEquals(
            AudioRetryBlock.MAIN_AUDIO_PENDING,
            AudioRetryBlock.check(true, true, true, { error("blocked") }, { error("blocked") }, { error("blocked") }),
        )
    }

    @Test fun dialogAndAdmissionAgreeAcrossProfilesCausesAndPlaybackStates() {
        for (gt5 in listOf(true, false)) {
            for (cause in AudioRetryCause.entries) {
                for (playback in Playback.entries) {
                    val expected = playback == Playback.PLAYING ||
                        (gt5 && cause in setOf(AudioRetryCause.AAC_TIMEOUT, AudioRetryCause.CAPTURE_LOST))
                    val block = AudioRetryBlock.check(
                        true, false, true, { true }, { true },
                        { cause.allowBeforePlayback(gt5) || playback == Playback.PLAYING },
                    )
                    assertEquals(expected, checkState(cause, playback, gt5).canOfferRetry)
                    if (expected) assertNull(block) else assertEquals(AudioRetryBlock.PLAYBACK_INACTIVE, block)
                }
            }
        }
    }
}
