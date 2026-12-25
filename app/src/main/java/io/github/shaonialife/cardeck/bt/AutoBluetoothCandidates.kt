package io.github.shaonialife.cardeck.bt

import android.bluetooth.BluetoothClass
import java.util.UUID

/** Android exposes ParcelUuid wrappers. Require an actual UUID before comparing a service. */
internal inline fun <T> advertisesAccessoryIap2(services: Array<out T>?, readUuid: (T) -> UUID): Boolean =
    services?.any { readUuid(it) == Iap2BluetoothClient.ACCESSORY_IAP2_UUID } == true

/** One instance per outbound loop. Explicitly selected targets bypass auto detection. */
internal class AutoBluetoothCandidates {
    enum class Skip(val label: String) {
        PERSONAL_AUDIO("个人音频设备"),
        NO_SERVICE("未发现车机 iAP2 服务"),
    }

    private val probed = mutableSetOf<String>()

    fun skipReason(address: String, deviceClass: Int?, cached: () -> Boolean, refresh: () -> Boolean): Skip? {
        // Some MFi headphones advertise the same UUID as a head unit.
        when (deviceClass) {
            BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
            BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
            BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            BluetoothClass.Device.AUDIO_VIDEO_MICROPHONE,
            BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
            -> return Skip.PERSONAL_AUDIO
        }
        // A late SDP update can arrive after timeout. Re-read the cache each round,
        // while limiting expensive active discovery to once per peer per run.
        if (cached() || (probed.add(address) && refresh())) return null
        return Skip.NO_SERVICE
    }
}
