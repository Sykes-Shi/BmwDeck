package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Gt5RetryBlockTest {
    @Test fun staleButtonDuringMainAudioLoanNeverStartsAnotherCapture() {
        assertEquals(
            AudioRetryBlock.MAIN_AUDIO_PENDING,
            AudioRetryBlock.check(true, true, true, { error("channel") }, { error("mode") }),
        )
    }

    @Test fun changedSessionAndRecoveredSamplesShortCircuitTheChecks() {
        assertEquals(
            AudioRetryBlock.SESSION_CHANGED,
            AudioRetryBlock.check(false, true, true, { error("channel") }, { error("mode") }),
        )
        assertEquals(
            AudioRetryBlock.CAPTURE_CHANGED,
            AudioRetryBlock.check(true, false, false, { error("channel") }, { error("mode") }),
        )
    }

    @Test fun channelAndPhoneMustBothBeReady() {
        assertEquals(
            AudioRetryBlock.CHANNEL_NOT_READY,
            AudioRetryBlock.check(true, false, true, { false }, { error("mode") }),
        )
        assertEquals(
            AudioRetryBlock.PHONE_MODE,
            AudioRetryBlock.check(true, false, true, { true }, { false }),
        )
        assertNull(AudioRetryBlock.check(true, false, true, { true }, { true }))
    }

    @Test fun rejectedReturnFollowedByCallEndStillExplainsWhyTheTapIsBlocked() {
        val grant = io.github.shaonialife.cardeck.airplay.AudioReturnGuard()
        fun resource(action: Int, accepted: Boolean) {
            val row = mapOf("resourceID" to 2, "transferType" to action, "borrowID" to "music")
            grant.changing(mapOf("resources" to listOf(row)))
            grant.replied(accepted)
        }
        fun checkTap() = AudioRetryBlock.check(true, grant.mainAudioRequestPending, true, { grant.available }, { true })
        assertNull(checkTap())
        resource(3, true)
        assertEquals(AudioRetryBlock.MAIN_AUDIO_PENDING, checkTap())
        resource(4, false)
        grant.changing(mapOf("appStates" to listOf(mapOf("appStateID" to 2, "state" to false))))
        grant.replied(true)
        assertEquals(AudioRetryBlock.MAIN_AUDIO_PENDING, checkTap())
        resource(4, true)
        assertNull(checkTap())
    }
}
