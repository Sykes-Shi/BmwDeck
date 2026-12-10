package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalCompatProfileTest {
    private val target = "AA:BB:CC:DD:EE:01"
    private val standard = CompatAudioProfile(target, HeadUnitProfile.OTHER, PhoneProfile.OTHER)
    private val universal = standard.copy(universal = true)
    private val pcm = AudioProfile("media", 1L shl 15, 48_000, 100)
    private val aac = AudioProfile("media", 1L shl 23, 48_000, 100, 102, AudioCodec.AAC_LC)

    @Test fun universalAndDedicatedAudioPreferencesStayIndependentForEachVehicle() {
        assertFalse(CompatAudioProfile().universal)
        assertNotEquals(standard.comboKey, universal.comboKey)
        assertNotEquals(universal.comboKey, universal.copy(target = "AA:BB:CC:DD:EE:02").comboKey)
        assertTrue(universal.forPeer(target.lowercase()).universal)
        assertFalse(universal.forPeer(null).universal)
        assertFalse(universal.forPeer("AA:BB:CC:DD:EE:02").universal)
    }

    @Test fun universalModeDoesNotUseDeviceSpecificAudioOrStartupOverrides() {
        assertFalse(universal.copy(head = HeadUnitProfile.ID9, phone = PhoneProfile.GT5).useGt5Id9Fixes)
        assertFalse(universal.copy(head = HeadUnitProfile.ID6, phone = PhoneProfile.ONEPLUS_15).useOnePlusId6Fixes)
        val magic = universal.copy(head = HeadUnitProfile.ID9, phone = PhoneProfile.HONOR_MAGIC7_PRO_PTP_AN10)
        assertFalse(magic.useMagic7ProId9StartupRecovery("HONOR", "PTP-AN10", "BMW IDC23"))
        val declared = listOf(pcm, aac)
        assertEquals(declared, universal.order(declared, HeadUnitProfile.ID9, PhoneProfile.GT5) { true })
        assertEquals(listOf(pcm), universal.order(declared, HeadUnitProfile.ID9, PhoneProfile.GT5) { false })
    }

    @Test fun userMayStillSelectACodecWithinTheUniversalProfile() {
        val explicit = universal.copy(mode = CompatAudioMode.AAC, fallback = false)
        assertEquals(listOf(aac), explicit.order(listOf(pcm, aac), HeadUnitProfile.OTHER, PhoneProfile.OTHER) { true })
        assertTrue(explicit.order(listOf(pcm, aac), HeadUnitProfile.OTHER, PhoneProfile.OTHER) { false }.isEmpty())
    }
}
