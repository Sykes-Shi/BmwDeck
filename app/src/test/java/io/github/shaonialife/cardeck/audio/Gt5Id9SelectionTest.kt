package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Gt5Id9SelectionTest {
    private val selected = CompatAudioProfile("02:64:00:00:00:14", HeadUnitProfile.ID9, PhoneProfile.GT5)

    @Test
    fun onlyExplicitId9AndGt5OptIn() {
        for (head in HeadUnitProfile.entries) {
            for (phone in PhoneProfile.entries) {
                assertEquals("$head / $phone", head == HeadUnitProfile.ID9 && phone == PhoneProfile.GT5,
                    selected.copy(head = head, phone = phone).useGt5Id9Fixes)
            }
        }
    }

    @Test
    fun settingsFollowOnlyTheSelectedBluetoothPeer() {
        assertTrue(selected.forPeer("02:64:00:00:00:14").useGt5Id9Fixes)
        assertFalse(selected.forPeer("02:64:00:00:00:15").useGt5Id9Fixes)
        assertFalse(selected.forPeer(null).useGt5Id9Fixes)
        assertFalse(selected.copy(target = null).useGt5Id9Fixes)
        assertFalse(selected.copy(target = "").useGt5Id9Fixes)
    }

    @Test
    fun startupRecoveryRequiresBothTheSelectedAndActualDevices() {
        val receiver = "BMW IDC23-U12-BMW-26-07"
        assertTrue(selected.forPeer("02:64:00:00:00:14").useGt5Id9StartupRecovery("realme", "RMX3820", receiver))
        assertFalse(selected.forPeer("02:64:00:00:00:15").useGt5Id9StartupRecovery("realme", "RMX3820", receiver))
        assertFalse(selected.forPeer(null).useGt5Id9StartupRecovery("realme", "RMX3820", receiver))
        assertFalse(selected.copy(phone = PhoneProfile.AUTO).useGt5Id9StartupRecovery("realme", "RMX3820", receiver))
        assertFalse(selected.copy(head = HeadUnitProfile.AUTO).useGt5Id9StartupRecovery("realme", "RMX3820", receiver))
        assertFalse(selected.copy(universal = true).useGt5Id9StartupRecovery("realme", "RMX3820", receiver))
        assertFalse(selected.useGt5Id9StartupRecovery("realme", "RMX3700", receiver))
        assertFalse(selected.useGt5Id9StartupRecovery("OPPO", "RMX3820", receiver))
        assertFalse(selected.useGt5Id9StartupRecovery("realme", "RMX3820", "BMW Group MGU-50-P"))
        assertFalse(selected.useGt5Id9StartupRecovery("realme", "RMX3820", "Other IDC23-U12-BMW-26-07"))
    }
}
