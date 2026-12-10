package io.github.shaonialife.cardeck.bt

import io.github.shaonialife.cardeck.audio.CompatAudioProfile
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IqooId7BluetoothCompatTest {
    private val car = TargetDevicePrefs.Target("02:64:00:00:00:07", "BMW 12345")
    private val profile = CompatAudioProfile(target = car.address)

    @Test
    fun permitsBmwCandidateBeforePairingAndWithTheMatchingSavedProfile() {
        assertTrue(IqooId7BluetoothCompat.matches(true, "vivo", "V2536A", car, profile))
        val selected = profile.copy(head = HeadUnitProfile.ID7, phone = PhoneProfile.VIVO)
        assertTrue(IqooId7BluetoothCompat.matches(true, "iQOO", "v2536a", car, selected))
    }

    @Test
    fun streamRecoveryRequiresTheSelectedPeerAndMgu24Identification() {
        val selected = "02:64:00:00:00:09"
        val model = "BMW Group MGU-24-P"
        assertTrue(IqooId7BluetoothCompat.matchesStreamReceiver(selected, selected.lowercase(), model))
        assertFalse(IqooId7BluetoothCompat.matchesStreamReceiver(selected, null, model))
        assertFalse(IqooId7BluetoothCompat.matchesStreamReceiver(null, null, model))
        assertFalse(IqooId7BluetoothCompat.matchesStreamReceiver(selected, car.address, model))
        assertFalse(IqooId7BluetoothCompat.matchesStreamReceiver(selected, selected, "BMW Group MGU-50-P"))
        assertFalse(IqooId7BluetoothCompat.matchesStreamReceiver(selected, selected, "Other MGU-24-P"))
    }

    @Test
    fun preservesOtherEditionsPhonesAndTargetProfiles() {
        assertFalse(IqooId7BluetoothCompat.matches(false, "vivo", "V2536A", car, profile))
        assertFalse(IqooId7BluetoothCompat.matches(true, "vivo", "V2546A", car, profile))
        assertFalse(IqooId7BluetoothCompat.matches(true, "other", "V2536A", car, profile))
        assertFalse(IqooId7BluetoothCompat.matches(true, "vivo", "V2536A", car.copy(name = "Headphones"), profile))
        assertFalse(IqooId7BluetoothCompat.matches(true, "vivo", "V2536A", car, profile.copy(target = null)))
        assertFalse(IqooId7BluetoothCompat.matches(true, "vivo", "V2536A", car, profile.copy(target = "02:64:00:00:00:08")))
        assertFalse(IqooId7BluetoothCompat.matches(true, "vivo", "V2536A", car, profile.copy(head = HeadUnitProfile.ID8)))
        assertFalse(IqooId7BluetoothCompat.matches(true, "vivo", "V2536A", car, profile.copy(phone = PhoneProfile.SAMSUNG)))
    }
}
