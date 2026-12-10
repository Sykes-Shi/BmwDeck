package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnePlusId6SelectionTest {
    private val selected = CompatAudioProfile("02:64:00:00:00:14", HeadUnitProfile.ID6, PhoneProfile.ONEPLUS_15)
    private val aac44 = AudioProfile("media", 1L shl 22, 44_100, 250, 102, AudioCodec.AAC_LC)
    private val aac48 = AudioProfile("media", 1L shl 23, 48_000, 250, 102, AudioCodec.AAC_LC)
    private val pcm48 = AudioProfile("media", 1L shl 15, 48_000, 250)

    @Test
    fun onlyTheExplicitPairAndMatchingBluetoothPeerUseTheTrial() {
        for (head in HeadUnitProfile.entries) {
            for (phone in PhoneProfile.entries) {
                val profile = selected.copy(head = head, phone = phone)
                assertEquals("$head / $phone", head == HeadUnitProfile.ID6 && phone == PhoneProfile.ONEPLUS_15, profile.useOnePlusId6Fixes)
            }
        }
        assertTrue(selected.forPeer("02:64:00:00:00:14").useOnePlusId6Fixes)
        assertFalse(selected.forPeer("02:64:00:00:00:15").useOnePlusId6Fixes)
        assertFalse(selected.forPeer(null).useOnePlusId6Fixes)
        assertFalse(selected.copy(target = " ").useOnePlusId6Fixes)
    }

    @Test
    fun identifiesTheFieldModelSeparatelyFromOtherOneplusPhones() {
        assertEquals(PhoneProfile.ONEPLUS_15, PhoneProfile.AUTO.resolve("OnePlus", "PLK110"))
        assertEquals(PhoneProfile.ONEPLUS, PhoneProfile.AUTO.resolve("OnePlus", "another model"))
        assertEquals(PhoneProfile.OPPO, PhoneProfile.AUTO.resolve("OPPO", "PLK110"))
    }

    @Test
    fun aacSpacingRequiresTheSelectedPairActualDevicesAndAac() {
        val receiver = "BMW F32-NBTEvo-0716"
        assertTrue(selected.useOnePlusId6AacPacing("OnePlus", "PLK110", receiver, AudioCodec.AAC_LC))
        assertFalse(selected.useOnePlusId6AacPacing("OnePlus", "PLK110", receiver, AudioCodec.PCM))
        assertFalse(selected.useOnePlusId6AacPacing("OnePlus", "another model", receiver, AudioCodec.AAC_LC))
        assertFalse(selected.useOnePlusId6AacPacing("OnePlus", "PLK110", "BMW IDC23", AudioCodec.AAC_LC))
        assertFalse(selected.forPeer(null).useOnePlusId6AacPacing("OnePlus", "PLK110", receiver, AudioCodec.AAC_LC))
    }

    @Test
    fun oneRoundOnlyTriesTheFirstUsableDeclaredProfileForTheChosenMode() {
        val declared = listOf(aac44, aac48, pcm48)
        fun choose(mode: CompatAudioMode, supported: (Int) -> Boolean = { true }) =
            selected.copy(mode = mode, fallback = true).order(declared, selected.head, selected.phone, supported)

        assertEquals(listOf(aac44), choose(CompatAudioMode.AUTO))
        assertEquals(listOf(aac44), choose(CompatAudioMode.AAC))
        assertEquals(listOf(aac48), choose(CompatAudioMode.AUTO) { it == 48_000 })
        assertEquals(listOf(pcm48), choose(CompatAudioMode.PCM))
        assertTrue(choose(CompatAudioMode.AAC) { false }.isEmpty())
    }

    @Test
    fun undeclaredFormatKeepsVideoEvenWhenAnOldFallbackPreferenceIsTrue() {
        val manual = selected.copy(mode = CompatAudioMode.PCM, fallback = true)
        assertTrue(manual.order(listOf(aac44), selected.head, selected.phone) { true }.isEmpty())
        assertTrue(selected.order(emptyList(), selected.head, selected.phone) { true }.isEmpty())
        val otherPhone = manual.copy(phone = PhoneProfile.ONEPLUS)
        assertEquals(listOf(aac44), otherPhone.order(listOf(aac44), selected.head, otherPhone.phone) { true })
    }
}
