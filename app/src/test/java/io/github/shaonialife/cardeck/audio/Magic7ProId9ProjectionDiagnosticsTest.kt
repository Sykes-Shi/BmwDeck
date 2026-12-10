package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Magic7ProId9ProjectionDiagnosticsTest {
    private val target = "02:64:00:00:00:03"

    private val selected =
        CompatAudioProfile(
            target = target,
            head = HeadUnitProfile.ID9,
            phone = PhoneProfile.HONOR_MAGIC7_PRO_PTP_AN10,
        )

    @Test
    fun desktopRecoveryRequiresExplicitPairAndActualId9() {
        val receiver = "BMW IDC23"
        assertTrue(selected.forPeer(target).useMagic7ProId9StartupRecovery("HONOR", "PTP-AN10", receiver))
        assertFalse(selected.useMagic7ProId9StartupRecovery("HONOR", "PTP-AN10", "BMW MGU-50-P"))
        assertFalse(selected.useMagic7ProId9StartupRecovery("HONOR", "PTP-AN10", ""))
        assertFalse(selected.useMagic7ProId9StartupRecovery("HONOR", "PTP-AN00", receiver))
        assertFalse(selected.copy(phone = PhoneProfile.AUTO).useMagic7ProId9StartupRecovery("HONOR", "PTP-AN10", receiver))
        assertFalse(selected.copy(head = HeadUnitProfile.AUTO).useMagic7ProId9StartupRecovery("HONOR", "PTP-AN10", receiver))
        assertFalse(selected.forPeer("02:64:00:00:00:04").useMagic7ProId9StartupRecovery("HONOR", "PTP-AN10", receiver))
        assertFalse(CompatAudioProfile().useMagic7ProId9StartupRecovery("HONOR", "PTP-AN10", receiver))
    }

    @Test
    fun explicitSelectedPairAndActualPhoneEnableDiagnostics() {
        assertTrue(selected.forPeer(target).useMagic7ProId9Diagnostics("honor", "PTP-AN10"))
    }

    @Test
    fun otherSelectionsAndOldProfilesKeepTheirExistingPath() {
        val profiles =
            listOf(
                selected.copy(phone = PhoneProfile.GT5),
                selected.copy(phone = PhoneProfile.REDMI_K90_PRO_MAX),
                selected.copy(head = HeadUnitProfile.ID8),
                selected.copy(head = HeadUnitProfile.BMW_G01_ID7),
                selected.copy(phone = PhoneProfile.AUTO),
                selected.copy(head = HeadUnitProfile.AUTO),
                selected.copy(target = null),
                CompatAudioProfile(target = target),
                CompatAudioProfile(),
            )
        for (profile in profiles) {
            assertFalse(profile.useMagic7ProId9Diagnostics("HONOR", "PTP-AN10"))
        }
        assertEquals(PhoneProfile.OTHER, PhoneProfile.AUTO.resolve("HONOR", "PTP-AN10"))
        assertTrue(profiles.first().useGt5Id9Fixes)
    }

    @Test
    fun diagnosticPhoneChoiceUsesTheExistingGenericAudioSettings() {
        val generic = selected.copy(phone = PhoneProfile.OTHER)
        assertEquals(generic.comboKey, selected.comboKey)
        assertEquals(PhoneProfile.OTHER, selected.phone.resolve("HONOR", "PTP-AN10"))
    }

    @Test
    fun wrongPeerAndOtherPhoneModelsKeepTheirExistingPath() {
        assertFalse(selected.forPeer("02:64:00:00:00:04").useMagic7ProId9Diagnostics("HONOR", "PTP-AN10"))
        assertFalse(selected.forPeer(null).useMagic7ProId9Diagnostics("HONOR", "PTP-AN10"))
        assertFalse(selected.useMagic7ProId9Diagnostics("HONOR", "PTP-AN00"))
        assertFalse(selected.useMagic7ProId9Diagnostics("HONOR", "PTP-AN70"))
        assertFalse(selected.useMagic7ProId9Diagnostics("other", "PTP-AN10"))
    }
}
