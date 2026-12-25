package io.github.shaonialife.cardeck.bt

import io.github.shaonialife.cardeck.audio.CompatAudioProfile
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class K90ProMaxG01Id7DiagnosticsTest {
    private val car = "02:64:00:00:00:05"
    private val otherCar = "02:64:00:00:00:06"
    private val pair = CompatAudioProfile(car, HeadUnitProfile.BMW_G01_ID7, PhoneProfile.REDMI_K90_PRO_MAX)

    @Test
    fun requiresExactSavedPairAndActualPhone() {
        assertTrue(matches(address = car.lowercase()))
        assertFalse(matches(compat = false))
        assertFalse(matches(manufacturer = "Honor"))
        assertFalse(matches(model = "other-Xiaomi"))
        assertFalse(matches(profile = null))
        assertFalse(matches(profile = pair.copy(target = null)))
        assertFalse(matches(address = null))
        assertFalse(matches(address = otherCar))
        assertFalse(matches(profile = pair.copy(head = HeadUnitProfile.ID7)))
        assertFalse(matches(profile = pair.copy(phone = PhoneProfile.XIAOMI)))
        assertFalse(matches(profile = pair.copy(head = HeadUnitProfile.ID6, phone = PhoneProfile.XIAOMI)))
    }

    @Test
    fun missingOrDefaultDimensionsCannotEnableDiagnostics() {
        assertFalse(matches(profile = pair.copy(head = HeadUnitProfile.AUTO)))
        assertFalse(matches(profile = pair.copy(phone = PhoneProfile.AUTO)))
        assertFalse(matches(profile = pair.copy(universal = true)))
        assertFalse(matches(profile = CompatAudioProfile(target = car)))
        assertEquals(HeadUnitProfile.ID7, HeadUnitProfile.BMW_G01_ID7.resolve("unclassified"))
        assertEquals(PhoneProfile.XIAOMI, PhoneProfile.REDMI_K90_PRO_MAX.resolve("Xiaomi", "25102RKBEC"))
        assertEquals(PhoneProfile.XIAOMI, PhoneProfile.AUTO.resolve("Xiaomi", "25102RKBEC"))
        assertEquals(pair.copy(head = HeadUnitProfile.ID7, phone = PhoneProfile.XIAOMI).comboKey, pair.comboKey)
    }

    @Test
    fun preservesExistingIqooConnectionForTheG01Selection() {
        val target = TargetDevicePrefs.Target(car, "BMW Test")
        val iqoo = pair.copy(phone = PhoneProfile.VIVO)
        assertTrue(IqooId7BluetoothCompat.matches(true, "vivo", "V2536A", target, iqoo))
        assertFalse(matches(profile = iqoo))
    }

    @Test
    fun recordsOnlyTheFirstFailureForTheSelectedPeer() {
        var time = 100L
        val logs = mutableListOf<String>()
        val diagnostics = K90ProMaxG01Id7Diagnostics(car, 1L, { time }, { true }, logs::add)
        val error = IOException("private exception body")

        diagnostics.outboundFailed(car, otherCar, "create_socket", 12L, false, error)
        diagnostics.outboundFailed(otherCar, car, "create_socket", 12L, false, error)
        time = 230L
        diagnostics.outboundFailed(car, car, "connect_socket", 80L, true, error)
        diagnostics.outboundFailed(car, car, "create_socket", 12L, false, error)

        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("run=1 atMs=130 stage=connect_socket result=failed elapsedMs=80 profilesDisconnected=true"))
        assertTrue(logs.single().contains("androidCode="))
        assertFalse(logs.single().contains(error.message!!))
        assertFalse(logs.single().contains(car))
    }

    @Test
    fun ignoresLateEventsAndOtherPeers() {
        val logs = mutableListOf<String>()
        var current = true
        val diagnostics = K90ProMaxG01Id7Diagnostics(car, 3L, { 0L }, { current }, logs::add)

        diagnostics.listenerResult(true)
        diagnostics.inboundAccepted(car, otherCar)
        diagnostics.inboundAccepted(otherCar, car)
        diagnostics.inboundAccepted(car, car)
        diagnostics.inboundAccepted(car, car)
        diagnostics.outboundConnected(car, otherCar)
        diagnostics.outboundConnected(car, car)
        diagnostics.outboundConnected(car, car)
        current = false
        diagnostics.listenerResult(false)
        diagnostics.outboundFailed(car, car, "create_socket", 0L, false, IOException())

        assertEquals(
            listOf(
                "K90-G01-DIAG: run=3 atMs=0 stage=listen result=active",
                "K90-G01-DIAG: run=3 atMs=0 stage=accept result=connected",
                "K90-G01-DIAG: run=3 atMs=0 stage=connect_socket result=connected",
            ),
            logs,
        )
    }

    private fun matches(
        compat: Boolean = true,
        manufacturer: String = "Xiaomi",
        model: String = "25102RKBEC",
        profile: CompatAudioProfile? = pair,
        address: String? = car,
    ): Boolean = K90ProMaxG01Id7Diagnostics.matches(compat, manufacturer, model, profile, address)
}
