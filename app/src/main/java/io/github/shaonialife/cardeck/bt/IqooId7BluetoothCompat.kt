package io.github.shaonialife.cardeck.bt

import android.content.Context
import android.os.Build
import io.github.shaonialife.cardeck.BuildConfig
import io.github.shaonialife.cardeck.audio.CompatAudioPrefs
import io.github.shaonialife.cardeck.audio.CompatAudioProfile
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile

internal object IqooId7BluetoothCompat {
    const val CALLBACK_WINDOW_MILLIS = 30_000L

    private val bmwName = Regex("^BMW(?:[ -]|$)", RegexOption.IGNORE_CASE)

    fun enabled(context: Context, target: TargetDevicePrefs.Target?): Boolean {
        if (!BuildConfig.COMPAT_EDITION || target == null || !Build.MODEL.equals("V2536A", ignoreCase = true)) {
            return false
        }
        return matches(BuildConfig.COMPAT_EDITION, Build.MANUFACTURER, Build.MODEL, target, CompatAudioPrefs.forTarget(context, target.address))
    }

    internal fun matchesStreamReceiver(
        selectedAddress: String?,
        peerAddress: String?,
        identity: String,
    ): Boolean =
        !selectedAddress.isNullOrBlank() &&
            selectedAddress.equals(peerAddress, ignoreCase = true) &&
            identity.trim().equals("BMW Group MGU-24-P", ignoreCase = true)

    internal fun matches(
        compatEdition: Boolean,
        manufacturer: String,
        model: String,
        target: TargetDevicePrefs.Target,
        profile: CompatAudioProfile,
    ): Boolean {
        return compatEdition &&
            model.equals("V2536A", ignoreCase = true) &&
            (manufacturer.equals("vivo", ignoreCase = true) || manufacturer.equals("iQOO", ignoreCase = true)) &&
            bmwName.containsMatchIn(target.name.trim()) &&
            TargetDevicePrefs.matches(target, profile.target) &&
            profile.head.connectionProfile in setOf(HeadUnitProfile.AUTO, HeadUnitProfile.ID7) &&
            profile.phone in setOf(PhoneProfile.AUTO, PhoneProfile.VIVO)
    }
}
