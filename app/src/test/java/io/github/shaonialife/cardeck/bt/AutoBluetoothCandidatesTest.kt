package io.github.shaonialife.cardeck.bt

import android.bluetooth.BluetoothClass
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBluetoothCandidatesTest {
    private val vehicle = "01:23:45:67:89:AB"
    private val candidates = AutoBluetoothCandidates()
    private val caff = UUID.fromString("00000000-deca-fade-deca-deafdecacaff")
    private val cafe = UUID.fromString("00000000-deca-fade-deca-deafdecacafe")
    private data class Wrapped(val uuid: UUID)

    @Test fun readsTheWrappedAccessoryUuidAndRejectsThePhoneUuid() {
        val services = arrayOf(Wrapped(cafe), Wrapped(caff))
        assertTrue(advertisesAccessoryIap2(services) { it.uuid })
        assertFalse(advertisesAccessoryIap2(arrayOf(Wrapped(cafe))) { it.uuid })
        assertFalse(advertisesAccessoryIap2<Wrapped>(null) { it.uuid })
    }

    @Test fun personalAudioIsSkippedEvenIfItAdvertisesTheSameService() {
        for (deviceClass in listOf(0x404, 0x410, 0x414, 0x418, 0x41c, 0x428)) {
            val result = candidates.skipReason("headphones", deviceClass, { error("must skip before SDP") }, { true })
            assertEquals(AutoBluetoothCandidates.Skip.PERSONAL_AUDIO, result)
        }
    }

    @Test fun handsfreeCarAudioAndUnknownClassesCanAdvertiseCarPlay() {
        for (deviceClass in listOf(BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE, BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO, null)) {
            assertNull(candidates.skipReason(vehicle, deviceClass, { true }, { error("unexpected refresh") }))
        }
    }

    @Test fun lateSdpResponseCanRecoverWithoutRepeatingDiscovery() {
        var attempts = 0
        fun probe(address: String, nowInCache: Boolean) = candidates.skipReason(address, null, { nowInCache }) {
            attempts++
            false
        }
        repeat(3) { assertEquals(AutoBluetoothCandidates.Skip.NO_SERVICE, probe(vehicle, false)) }
        assertNull(probe(vehicle, true))
        assertEquals(1, attempts)
        assertEquals(AutoBluetoothCandidates.Skip.NO_SERVICE, probe("other", false))
        assertEquals(2, attempts)
        assertNull(AutoBluetoothCandidates().skipReason(vehicle, null, { false }, { true }))
    }
}
