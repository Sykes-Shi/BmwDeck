package io.github.shaonialife.cardeck.net

import org.junit.Assert.*
import org.junit.Test

class CarWifiAutoConnectTest {
    private val bssid = "00:11:22:33:44:55"
    private val car = "AA:BB:CC:DD:EE:01"

    @Test fun sameNameIsNotTheSameAccessPointOrSelectedCar() {
        val first = CarWifiIdentity.from("\"BMW 123\"", bssid)!!
        assertEquals(first.fingerprint(car), CarWifiIdentity.from("BMW 123", bssid.uppercase())!!.fingerprint(car.lowercase()))
        assertNotEquals(first.fingerprint(car), CarWifiIdentity.from("BMW 123", "00:11:22:33:44:56")!!.fingerprint(car))
        assertNotEquals(first.fingerprint(car), CarWifiIdentity.from("bmw 123", bssid)!!.fingerprint(car))
        assertNotEquals(first.fingerprint(car), first.fingerprint("AA:BB:CC:DD:EE:02"))
        assertFalse(first.fingerprint(car).contains("BMW"))
    }

    @Test fun redactedAndInvalidAssociationsCannotIdentifyACar() {
        listOf("", "<unknown ssid>", "\"<unknown ssid>\"").forEach { assertNull(CarWifiIdentity.from(it, bssid)) }
        listOf(null, "", "02:00:00:00:00:00", "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "bad").forEach {
            assertNull(CarWifiIdentity.from("BMW", it))
        }
    }

    @Test fun backgroundOnlyNotifiesThenForegroundMayStart() {
        val visit = CarWifiVisit()
        assertEquals(CarWifiVisit.Action.NOTIFY, visit.next(sessionActive = false, foreground = false))
        visit.markNotified()
        assertEquals(CarWifiVisit.Action.NONE, visit.next(false, false))
        assertEquals(CarWifiVisit.Action.FOREGROUND, visit.next(false, true))
        visit.consume()
        assertEquals(CarWifiVisit.Action.NONE, visit.next(false, true))
        assertEquals(CarWifiVisit.Action.NONE, visit.next(false, false))
    }

    @Test fun activeOrCancelledAttemptDoesNotRestartUntilAnotherVisit() {
        val visit = CarWifiVisit()
        val original = visit.generation
        assertEquals(CarWifiVisit.Action.CONSUME, visit.next(true, true))
        visit.consume()
        assertEquals(CarWifiVisit.Action.NONE, visit.next(false, true))
        visit.left()
        assertNotEquals(original, visit.generation)
        assertEquals(CarWifiVisit.Action.FOREGROUND, visit.next(false, true))
    }

    @Test fun learnOnlyFromSelectedPeerPictureAndTheExactTransport() {
        val wifi = CarWifiIdentity.from("BMW", bssid)!!
        val lesson = CarWifiProof(network = 10, ssid = "BMW", target = car)
        assertEquals(wifi.fingerprint(car), lesson.fingerprint(wifi, car, 10, true))
        assertNull(lesson.fingerprint(wifi, car, 10, false))
        assertNull(lesson.fingerprint(wifi, car, 11, true))
        assertNull(lesson.fingerprint(wifi, "another car", 10, true))
        assertNull(lesson.fingerprint(null, car, 10, true))
        assertNull(lesson.fingerprint(CarWifiIdentity.from("another AP", bssid), car, 10, true))
    }

    @Test fun temporaryRedactionAndDuplicateHandlesDoNotRearmManualStop() {
        val association = CarWifiAssociation<Long>()
        association.observe(10L, true)
        association.observe(11L, true)
        val manuallyStopped = association.stamps(4) { it }
        association.observe(10L, null)
        association.observe(11L, false)
        assertTrue(association.present)
        assertTrue(association.stamps(4) { it }.any(manuallyStopped::contains))
        association.retain(emptySet())
        assertFalse(association.present)
    }

    @Test fun stopSurvivesNewProcessButNotAnotherNetworkOrPhoneReboot() {
        val previousProcess = CarWifiAssociation<Long>().apply { observe(30L, true) }
        val saved = previousProcess.stamps(9) { it }
        val nextProcess = CarWifiAssociation<Long>().apply { observe(30L, true) }
        assertTrue(nextProcess.stamps(9) { it }.any(saved::contains))
        assertFalse(nextProcess.stamps(10) { it }.any(saved::contains))
        nextProcess.observe(30L, false)
        nextProcess.observe(31L, true)
        assertFalse(nextProcess.stamps(9) { it }.any(saved::contains))
    }
}
