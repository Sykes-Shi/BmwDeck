package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Id6AudioTrialTest {
    @Test
    fun videoMustStillBeReadyWhenConsentReturns() {
        var videoReady = true
        val trial = Id6AudioTrial({ true }) { videoReady }

        assertTrue(trial.canRequest())
        videoReady = false
        assertFalse(trial.claim(trial))
        assertFalse(trial.hasAttempted)
        videoReady = true
        assertTrue(trial.claim(trial))
    }

    @Test
    fun aLateConsentCannotStartAudioOnTheNextVideoSession() {
        val old = Id6AudioTrial({ true }) { true }
        val new = Id6AudioTrial({ true }) { true }

        assertFalse(old.claim(null))
        assertFalse(old.claim(new))
        assertTrue(new.claim(new))
    }

    @Test
    fun closedEventChannelBlocksTrialEvenWhileVideoIsStillRunning() {
        var eventsReadable = true
        val trial = Id6AudioTrial({ eventsReadable }) { true }

        assertTrue(trial.canRequest())
        eventsReadable = false
        assertFalse(trial.canRequest())
        assertFalse(trial.claim(trial))
    }

    @Test
    fun eventChannelClosingWhileRecordIsPendingPreventsCaptureStartup() {
        var eventsReadable = true
        var captureStarted = false
        val trial = Id6AudioTrial({ eventsReadable }) { true }

        assertTrue(trial.claim(trial))
        val activated = AudioActivationSequence.afterSetup(
            isCurrent = { trial.hasLiveEvents(trial) },
            record = {
                eventsReadable = false
                true
            },
            start = {
                captureStarted = true
                true
            },
            stop = {},
        )

        assertFalse(activated)
        assertFalse(captureStarted)
    }

    @Test
    fun eachConnectionAllowsOnlyOneAudioAttempt() {
        val trial = Id6AudioTrial({ true }) { true }

        assertTrue(trial.claim(trial))
        assertTrue(trial.hasAttempted)
        assertFalse(trial.canRequest())
        assertFalse(trial.claim(trial))
    }
}
