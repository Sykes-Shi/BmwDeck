package io.github.shaonialife.cardeck.bt

import android.content.Context
import io.github.shaonialife.cardeck.BuildConfig
import io.github.shaonialife.cardeck.audio.CompatAudioPrefs
import io.github.shaonialife.cardeck.audio.CompatAudioProfile
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile

/** RFCOMM compatibility for the owner's selected BMW and Xiaomi profile. */
internal object XiaomiBluetoothProfileCompat {
    private const val PREFS = "bt_pair_compatibility"

    private fun preferenceKey(profile: CompatAudioProfile): String = profile.comboKey + "preserve_profiles"

    internal fun resolveSetting(
        compatEdition: Boolean,
        profile: CompatAudioProfile,
        readBoolean: (String) -> Boolean?,
    ): Boolean? {
        if (!compatEdition || profile.target.isNullOrBlank() || profile.universal) return null
        if (profile.head != HeadUnitProfile.BMW_UNCLASSIFIED || profile.phone != PhoneProfile.XIAOMI_24129PN74C) return null
        return readBoolean(preferenceKey(profile)) ?: true
    }

    fun setting(context: Context, profile: CompatAudioProfile): Boolean? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return resolveSetting(BuildConfig.COMPAT_EDITION, profile) { key ->
            if (prefs.contains(key)) prefs.getBoolean(key, true) else null
        }
    }

    fun enabled(context: Context, selectedAddress: String?): Boolean {
        if (!BuildConfig.COMPAT_EDITION || selectedAddress.isNullOrBlank()) return false
        return setting(context, CompatAudioPrefs.forTarget(context, selectedAddress)) == true
    }

    fun setEnabled(context: Context, profile: CompatAudioProfile, enabled: Boolean) {
        if (setting(context, profile) != null) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(preferenceKey(profile), enabled).apply()
        }
    }
}
