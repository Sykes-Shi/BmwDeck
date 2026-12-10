package io.github.shaonialife.cardeck.bt

import io.github.shaonialife.cardeck.audio.CompatAudioProfile
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SelectedBluetoothProfileTest {
    private val selected = CompatAudioProfile(
        target = "02:64:00:00:01:01",
        head = HeadUnitProfile.BMW_UNCLASSIFIED,
        phone = PhoneProfile.XIAOMI_24129PN74C,
    )

    private fun setting(profile: CompatAudioProfile, preferences: Map<String, Boolean> = emptyMap()): Boolean? =
        XiaomiBluetoothProfileCompat.resolveSetting(true, profile, preferences::get)

    @Test fun bothExplicitProfilesApplyToTheSelectedTargetInCompatibilityEdition() {
        assertEquals(true, setting(selected))
        assertNull(setting(selected.copy(target = null)))
        assertNull(setting(selected.copy(target = " ")))
        assertNull(setting(selected.copy(universal = true)))
        assertNull(XiaomiBluetoothProfileCompat.resolveSetting(false, selected) { null })
        assertFalse(selected.useGt5Id9Fixes)
        assertEquals(PhoneProfile.XIAOMI_24129PN74C, PhoneProfile.AUTO.resolve("Xiaomi", "24129PN74C"))
    }

    @Test fun partialOrGenericSelectionDoesNotActivateThisProfile() {
        for (head in HeadUnitProfile.entries) {
            for (phone in PhoneProfile.entries) {
                if (head != selected.head || phone != selected.phone) {
                    assertNull("$head / $phone", setting(selected.copy(head = head, phone = phone)))
                }
            }
        }
    }

    @Test fun standardModeIsIsolatedByTargetAndProfile() {
        val configured = mapOf(selected.comboKey + "preserve_profiles" to false)
        assertEquals(false, setting(selected, configured))
        assertEquals(true, setting(selected.copy(target = "02:64:00:00:01:02"), configured))
    }
}
