package io.github.shaonialife.cardeck.media

import android.media.AudioAttributes
import android.media.session.MediaController
import android.media.session.PlaybackState
import io.github.shaonialife.cardeck.net.SessionAttemptOwnership
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionDisconnectPauseTest {
    @Test fun disconnectBeforeFirstPictureDoesNotPause() {
        val sessions = SessionAttemptOwnership<String>()
        val attempt = sessions.begin()
        assertFalse(sessions.takeProjectedDisconnect(attempt, 99))
        sessions.publishVideo(attempt)
        assertFalse(sessions.takeProjectedDisconnect(attempt, 0))
        assertFalse(sessions.takeProjectedDisconnect(attempt, 1))
    }

    @Test fun manualWifiAndRemoteEndOnlyClaimAnEstablishedStreamOnce() {
        val sessions = SessionAttemptOwnership<String>()
        val attempt = sessions.begin()
        sessions.bind(attempt, "car")
        sessions.publishVideo(attempt)
        assertTrue(sessions.takeProjectedDisconnect(sessions.lose("car"), 1))
        assertFalse(sessions.takeProjectedDisconnect(sessions.cancel(), 1))
        assertFalse(sessions.takeProjectedDisconnect(attempt, 1))
    }

    @Test fun oldCallbacksCannotPauseNewProjection() {
        val sessions = SessionAttemptOwnership<String>()
        val old = sessions.begin()
        sessions.publishVideo(old)
        val next = sessions.begin()
        sessions.publishVideo(next)
        sessions.publishVideo(old)
        assertFalse(sessions.takeProjectedDisconnect(old, 3))
        assertTrue(sessions.takeProjectedDisconnect(next, 4))
    }

    @Test fun activeLocalPlayerMayDeclareJustPlayPause() {
        assertTrue(eligible(actions = PlaybackState.ACTION_PLAY_PAUSE))
        assertTrue(eligible())
        assertFalse(eligible(actions = PlaybackState.ACTION_PLAY))
        assertFalse(eligible(playing = false))
    }

    @Test fun otherSourcesAndCallAudioAreNotInterrupted() {
        assertFalse(eligible(current = false))
        assertFalse(eligible(type = MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE))
        assertFalse(eligible(usage = AudioAttributes.USAGE_VOICE_COMMUNICATION))
        assertFalse(eligible(usage = AudioAttributes.USAGE_ALARM))
    }

    private fun eligible(
        playing: Boolean = true, actions: Long = PlaybackState.ACTION_PAUSE,
        type: Int = MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL,
        usage: Int = AudioAttributes.USAGE_MEDIA, current: Boolean = true,
    ) = TargetedMediaControls.canPauseLocalPlayback(playing, actions, type, usage, current)
}
