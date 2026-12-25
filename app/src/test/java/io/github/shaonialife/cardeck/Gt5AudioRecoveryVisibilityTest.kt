package io.github.shaonialife.cardeck

import android.view.View
import io.github.shaonialife.cardeck.audio.CompatAudioProfile
import io.github.shaonialife.cardeck.audio.Gt5AudioStatus
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class Gt5AudioRecoveryVisibilityTest {
    @Test
    fun connectionTagDescribesPhoneSendingForGt5AndKeepsOtherProfilesText() {
        assertEquals(R.string.gt5_phone_audio_sending, connectionAudioStatusLabel(Gt5AudioStatus.SENDING, true))
        assertEquals(R.string.gt5_phone_audio_not_sending, connectionAudioStatusLabel(Gt5AudioStatus.STOPPED, false))
        assertEquals(R.string.connection_car_audio_on, connectionAudioStatusLabel(null, true))
        assertEquals(R.string.connection_car_audio_off, connectionAudioStatusLabel(null, false))
    }

    @Test fun runningAloneCannotOverrideTheObservedPhoneStatus() {
        assertEquals(R.string.gt5_phone_audio_waiting, connectionAudioStatusLabel(Gt5AudioStatus.WAITING_FIRST, true))
        assertEquals(R.string.gt5_phone_audio_stale, connectionAudioStatusLabel(Gt5AudioStatus.STALE, true))
        assertEquals(R.string.gt5_phone_audio_silent, connectionAudioStatusLabel(Gt5AudioStatus.SILENT, true))
    }

    @Test
    fun followsChangesToAudioEligibilityWhileTheSamePictureIsConnected() {
        var canRetry = false
        fun visibility() = gt5AudioRecoveryVisibility(compatEdition = true, pictureSent = true) { canRetry }

        assertEquals(View.GONE, visibility())
        canRetry = true
        assertEquals(View.VISIBLE, visibility())
        canRetry = false
        assertEquals(View.GONE, visibility())
    }

    @Test
    fun hidesBeforePictureAndOutsideCompatibilityEdition() {
        for ((edition, picture) in listOf(true to false, false to true, false to false)) {
            assertEquals(View.GONE, gt5AudioRecoveryVisibility(edition, picture) { error("No active compatible picture") })
        }
    }

    @Test
    fun showsOnlyForTheSelectedCarAndExplicitGt5Id9Pair() {
        val target = "02:64:00:00:00:14"
        val selected = CompatAudioProfile(target, HeadUnitProfile.ID9, PhoneProfile.GT5)
        for (head in HeadUnitProfile.entries) {
            for (phone in PhoneProfile.entries) {
                val pair = selected.copy(head = head, phone = phone).forPeer(target)
                val expected = if (head == HeadUnitProfile.ID9 && phone == PhoneProfile.GT5) View.VISIBLE else View.GONE
                assertEquals("$head / $phone", expected, gt5AudioRecoveryVisibility(true, true) { pair.useGt5Id9Fixes })
            }
        }
        assertEquals(View.GONE, gt5AudioRecoveryVisibility(true, true) { selected.forPeer("02:64:00:00:00:15").useGt5Id9Fixes })
    }
}
