package io.github.shaonialife.cardeck.bt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IqooId7RecoveryWindowTest {
    @Test
    fun defersOrdinaryCallbacksOnlyWithinOwnedRecoveryWindow() {
        val carAddress = "02:64:00:00:00:0A"
        val otherAddress = "02:64:00:00:00:0B"
        var ownerCurrent = true
        val window = IqooId7RecoveryWindow("CarPlay", carAddress, 150L) { ownerCurrent }

        assertTrue(window.defersEndpoint("CarPlay", carAddress, 149L))
        assertTrue(window.defersEndpoint("", carAddress, 149L))
        assertTrue(window.defersEndpoint("another network", otherAddress, 149L))
        assertTrue(window.defersEndpoint("another network", null, 149L))
        assertFalse(window.defersEndpoint("another network", "02:64:00:00:00:0A", 149L))
        assertTrue(window.defersWifi("CarPlay", 149L))
        assertFalse(window.defersWifi("carplay", 149L))

        assertFalse(window.defersEndpoint("CarPlay", carAddress, 150L))
        assertFalse(window.defersWifi("CarPlay", 150L))

        ownerCurrent = false
        assertFalse(window.defersEndpoint("CarPlay", carAddress, 149L))
        assertFalse(window.defersWifi("CarPlay", 149L))

        val unknownPeer = IqooId7RecoveryWindow("CarPlay", null, 150L) { true }
        assertTrue(unknownPeer.defersEndpoint("another network", null, 149L))
    }
}
