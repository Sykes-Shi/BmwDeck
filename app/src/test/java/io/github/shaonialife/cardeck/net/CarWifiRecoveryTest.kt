package io.github.shaonialife.cardeck.net

import io.github.shaonialife.cardeck.net.ConnectedWifiSelection.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CarWifiRecoveryTest {
    @Test
    fun selectedReceiverMustStillMatchTheBluetoothSource() {
        val car = "01:02:03:04:05:ab"
        val receiver = 0x0102030405ABL
        assertTrue(ConnectedWifiSelection.sameReceiver(car, car.uppercase(), receiver))
        assertFalse(ConnectedWifiSelection.sameReceiver(car, car, receiver + 1))
        assertFalse(ConnectedWifiSelection.sameReceiver(car, null, receiver))
        assertFalse(ConnectedWifiSelection.sameReceiver(null, car, receiver))
        assertFalse(ConnectedWifiSelection.sameReceiver(car, car, null))
    }

    @Test
    fun securityHintAndCredentialMustAgreeBeforeAnOpenRequest() {
        assertEquals(CarWifiSecurity.OPEN, CarWifiSecurity.resolve(0, ""))
        for (type in listOf(0, 2, 3, 99)) {
            assertEquals(CarWifiSecurity.WPA2, CarWifiSecurity.resolve(type, " abcdef "))
            assertEquals(CarWifiSecurity.WPA2, CarWifiSecurity.resolve(type, "a".repeat(63)))
            assertEquals(CarWifiSecurity.UNSUPPORTED, CarWifiSecurity.resolve(type, "short"))
            assertEquals(CarWifiSecurity.UNSUPPORTED, CarWifiSecurity.resolve(type, "a".repeat(64)))
            assertEquals(CarWifiSecurity.UNSUPPORTED, CarWifiSecurity.resolve(type, "abcd\u0000efg"))
        }
        for (type in listOf(1, 2, 3, 4, 99)) {
            assertEquals(CarWifiSecurity.UNSUPPORTED, CarWifiSecurity.resolve(type, ""))
        }
        assertEquals(CarWifiSecurity.UNSUPPORTED, CarWifiSecurity.resolve(1, "abcdefgh"))
        assertEquals(CarWifiSecurity.WPA3, CarWifiSecurity.resolve(4, "abcdefgh"))
    }

    @Test
    fun onlyTheBoundAssociationIsEvidenceEvenWhenTheDefaultWifiDiffers() {
        val networks = listOf(Candidate(1, "Car", false), Candidate(2, "Home", true))
        fun mismatch(bound: Int) = ConnectedWifiSelection.confirmedMismatch("Car", bound, networks) {
            error("default SSID must not override a bound association")
        }
        assertFalse(mismatch(1))
        assertTrue(mismatch(2))
        assertFalse(mismatch(3))
    }

    @Test
    fun redactionNeedsOneUnambiguousWifiAndUsableEvidence() {
        val hidden = listOf(Candidate(1, null, false))
        val two = hidden + Candidate(2, "Home", true)
        assertFalse(ConnectedWifiSelection.confirmedMismatch("Car", 1, two) { error("ambiguous WLAN") })
        for (name in listOf(null, "", " ", "<unknown ssid>", "Car")) {
            assertFalse(ConnectedWifiSelection.confirmedMismatch("Car", 1, hidden) { name })
        }
        assertFalse(ConnectedWifiSelection.confirmedMismatch("", 1, hidden) { "Home" })
        assertTrue(ConnectedWifiSelection.confirmedMismatch("Car", 1, hidden) { "Home" })
    }

    @Test
    fun retryIsExclusiveBoundedAndResetOnlyOnANewConnection() {
        val owner = WifiJoinOwnership()
        val first = owner.activate()
        val busy = owner.claim(first, "Car")!!.flight
        assertNull(owner.claimForbiddenRecovery(first, "Car"))
        owner.complete(busy, true)
        assertNull(owner.claimForbiddenRecovery(first, ""))
        val retry = owner.claimForbiddenRecovery(first, "Car")!!
        assertSame(retry, owner.claim(first, "Car")!!.flight)
        assertNull(owner.claim(first, "Other"))
        owner.complete(retry, false)
        assertNull(owner.claimForbiddenRecovery(first, "Car"))
        assertNull(owner.claimForbiddenRecovery(owner.activate(), "Other"))
        owner.cancel()
        val second = owner.activate()
        assertNull(owner.claimForbiddenRecovery(first, "Car"))
        assertNotNull(owner.claimForbiddenRecovery(second, "Car"))
    }
}
