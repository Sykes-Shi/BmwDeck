package io.github.shaonialife.cardeck.audio

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import io.github.shaonialife.cardeck.BuildConfig
import io.github.shaonialife.cardeck.bt.TargetDevicePrefs
import io.github.shaonialife.cardeck.render.ProjectionAreaMode
import java.util.Locale

internal enum class HeadUnitProfile(val label: String) {
    AUTO("自动识别"),
    ID6("BMW iDrive 6"),
    ID7("BMW iDrive 7"),
    ID8("BMW iDrive 8 / 8.5"),
    ID9("BMW iDrive 9"),
    OTHER("其他车机"),
    BMW_UNCLASSIFIED("BMW（iDrive 代际待确认）"),
    BMW_G01_ID7("BMW G01 iDrive 7");

    val connectionProfile: HeadUnitProfile get() = if (this == BMW_G01_ID7) ID7 else this

    fun resolve(identity: String): HeadUnitProfile {
        if (this != AUTO) return connectionProfile
        return when {
            identity.contains("IDC23", true) -> ID9
            identity.contains("NBT EVO", true) || identity.contains("NBTEVO", true) -> ID6
            identity.contains("MGU-50-P", true) || identity.contains("MGU-24-P", true) -> ID7
            else -> OTHER
        }
    }
}

internal enum class PhoneProfile(val label: String) {
    AUTO("使用本机型号"),
    GT5("真我 GT5"),
    ONEPLUS_15("一加 15（PLK110）"),
    ONEPLUS("一加"),
    XIAOMI("小米 / Redmi"),
    SAMSUNG("三星"),
    OPPO("OPPO"),
    VIVO("vivo / iQOO"),
    OTHER("通用手机"),
    XIAOMI_24129PN74C("小米 24129PN74C"),
    HONOR_MAGIC7_PRO_PTP_AN10("荣耀 Magic7 Pro（PTP-AN10）"),
    REDMI_K90_PRO_MAX("红米 K90 Pro Max（25102RKBEC）");

    val connectionProfile: PhoneProfile
        get() = when (this) {
            HONOR_MAGIC7_PRO_PTP_AN10 -> OTHER
            REDMI_K90_PRO_MAX -> XIAOMI
            else -> this
        }

    fun resolve(brand: String, model: String): PhoneProfile {
        if (this != AUTO) return connectionProfile
        val maker = brand.lowercase(Locale.ROOT)
        return when {
            maker == "realme" && model.lowercase(Locale.ROOT) in setOf("realme gt5", "realme gt 5", "rmx3820") -> GT5
            maker == "xiaomi" && model.equals("24129PN74C", ignoreCase = true) -> XIAOMI_24129PN74C
            maker == "oneplus" && model.equals("PLK110", ignoreCase = true) -> ONEPLUS_15
            maker.contains("oneplus") -> ONEPLUS
            maker in setOf("xiaomi", "redmi", "poco") -> XIAOMI
            maker.contains("samsung") -> SAMSUNG
            maker.contains("oppo") -> OPPO
            maker in setOf("iqoo", "vivo") -> VIVO
            else -> OTHER
        }
    }
}

internal enum class CompatAudioMode(val label: String, val codec: AudioCodec?) {
    AUTO("自动", null),
    PCM("手动 · PCM", AudioCodec.PCM),
    AAC("手动 · AAC", AudioCodec.AAC_LC),
}

/** 一次连接使用同一份档案，包括连接后再授权声音的情况。 */
internal data class CompatAudioProfile(
    val target: String? = null,
    val head: HeadUnitProfile = HeadUnitProfile.AUTO,
    val phone: PhoneProfile = PhoneProfile.AUTO,
    val mode: CompatAudioMode = CompatAudioMode.AUTO,
    val fallback: Boolean = true,
    val avoidBottomBar: Boolean = true,
    val universal: Boolean = false,
    val universalAreaMode: ProjectionAreaMode = ProjectionAreaMode.FULL,
) {
    val useGt5Id9SafeArea: Boolean get() = useGt5Id9Fixes && avoidBottomBar

    val projectionAreaMode: ProjectionAreaMode
        get() = when {
            universal && !target.isNullOrBlank() -> universalAreaMode
            useGt5Id9SafeArea -> ProjectionAreaMode.RECEIVER
            else -> ProjectionAreaMode.FULL
        }

    // 精确诊断档案使用原有连接档案的设置键。
    val comboKey: String
        get() = if (universal) "$target/universal/" else "${target ?: ""}/${head.connectionProfile.name}/${phone.connectionProfile.name}/"

    val useGt5Id9Fixes: Boolean
        get() = !universal && !target.isNullOrBlank() && head == HeadUnitProfile.ID9 && phone == PhoneProfile.GT5

    fun useGt5Id9StartupRecovery(brand: String, model: String, receiverIdentity: String): Boolean =
        useGt5Id9Fixes && PhoneProfile.AUTO.resolve(brand, model) == PhoneProfile.GT5 &&
            receiverIdentity.startsWith("BMW IDC23-", ignoreCase = true)

    val useOnePlusId6Fixes: Boolean
        get() = !universal && !target.isNullOrBlank() && head == HeadUnitProfile.ID6 && phone == PhoneProfile.ONEPLUS_15

    fun useOnePlusId6AacPacing(brand: String, model: String, receiverIdentity: String, codec: AudioCodec): Boolean =
        useOnePlusId6Fixes && codec == AudioCodec.AAC_LC &&
            PhoneProfile.AUTO.resolve(brand, model) == PhoneProfile.ONEPLUS_15 &&
            HeadUnitProfile.AUTO.resolve(receiverIdentity) == HeadUnitProfile.ID6

    fun useMagic7ProId9Diagnostics(manufacturer: String, model: String): Boolean =
        !universal && !target.isNullOrBlank() && head == HeadUnitProfile.ID9 && phone == PhoneProfile.HONOR_MAGIC7_PRO_PTP_AN10 &&
            manufacturer.equals("HONOR", ignoreCase = true) && model.equals("PTP-AN10", ignoreCase = true)

    fun useMagic7ProId9StartupRecovery(manufacturer: String, model: String, receiverIdentity: String): Boolean =
        useMagic7ProId9Diagnostics(manufacturer, model) &&
            HeadUnitProfile.AUTO.resolve(receiverIdentity) == HeadUnitProfile.ID9

    fun forPeer(address: String?): CompatAudioProfile =
        if (target != null && target.equals(address, ignoreCase = true)) this else CompatAudioProfile()

    fun order(
        declared: List<AudioProfile>,
        actualCar: HeadUnitProfile,
        actualPhone: PhoneProfile,
        canEncodeAac: (Int) -> Boolean,
    ): List<AudioProfile> {
        val eligible = declared.filter { it.codec == AudioCodec.PCM || canEncodeAac(it.sampleRate) }
        val desired = mode.codec
        if (useOnePlusId6Fixes) {
            return listOfNotNull(eligible.firstOrNull { desired == null || it.codec == desired })
        }
        if (desired != null) {
            val (matching, others) = eligible.partition { it.codec == desired }
            return if (fallback) matching + others else matching
        }
        // GT5 / ID9 的一次实测协商到了 AAC 48 kHz。仅在双方仍支持它时提前尝试。
        if (!universal && actualCar == HeadUnitProfile.ID9 && actualPhone == PhoneProfile.GT5) {
            return eligible.sortedByDescending { it.codec == AudioCodec.AAC_LC && it.sampleRate == 48_000 }
        }
        return eligible
    }
}

internal object CompatAudioPrefs {
    private fun prefs(context: Context) = context.getSharedPreferences("compat_audio_profiles_v1", Context.MODE_PRIVATE)

    /** The preference belongs to the selected paired car; a stale dialog or an unrelated peer cannot activate it. */
    private fun selectedAddress(context: Context, address: String?): String? {
        if (!BuildConfig.COMPAT_EDITION || address.isNullOrBlank()) return null
        val target = TargetDevicePrefs.get(context) ?: return null
        return if (TargetDevicePrefs.matches(target, address)) target.address.uppercase(Locale.ROOT) else null
    }

    fun isUniversal(context: Context, address: String?): Boolean {
        val selected = selectedAddress(context, address) ?: return false
        return prefs(context).getBoolean("$selected/universal", false)
    }

    fun setUniversal(context: Context, address: String, enabled: Boolean) {
        val selected = selectedAddress(context, address) ?: return
        prefs(context).edit().putBoolean("$selected/universal", enabled).apply()
    }

    fun forTarget(context: Context, targetAddress: String?): CompatAudioProfile {
        val address = targetAddress?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT) ?: return CompatAudioProfile()
        val prefs = prefs(context)
        val base = if (isUniversal(context, address)) {
            // An unmatched pair must also skip model-specific handlers that match AUTO.
            CompatAudioProfile(address, HeadUnitProfile.OTHER, PhoneProfile.OTHER, universal = true)
        } else {
            val headName = prefs.getString("$address/car", null)
            val phoneName = prefs.getString("$address/phone", null)
            CompatAudioProfile(
                target = address,
                head = HeadUnitProfile.entries.firstOrNull { it.name == headName } ?: HeadUnitProfile.AUTO,
                phone = PhoneProfile.entries.firstOrNull { it.name == phoneName } ?: PhoneProfile.AUTO,
            )
        }
        val modeName = prefs.getString(base.comboKey + "mode", null)
        return base.copy(
            mode = CompatAudioMode.entries.firstOrNull { it.name == modeName } ?: CompatAudioMode.AUTO,
            fallback = !base.useOnePlusId6Fixes && prefs.getBoolean(base.comboKey + "fallback", true),
            avoidBottomBar = prefs.getBoolean(base.comboKey + "safe_area", true),
            universalAreaMode = if (base.universal) {
                ProjectionAreaMode.fromPreference(prefs.getString(base.comboKey + "projection_area", null))
            } else ProjectionAreaMode.FULL,
        )
    }

    fun choosePair(context: Context, profile: CompatAudioProfile) {
        val address = profile.target ?: return
        if (profile.universal) return
        prefs(context).edit()
            .putString("$address/car", profile.head.name)
            .putString("$address/phone", profile.phone.name)
            .apply()
    }

    fun saveUniversalArea(context: Context, profile: CompatAudioProfile, mode: ProjectionAreaMode) {
        if (profile.universal && isUniversal(context, profile.target)) {
            prefs(context).edit().putString(profile.comboKey + "projection_area", mode.name).apply()
        }
    }

    fun saveSafeArea(context: Context, profile: CompatAudioProfile, enabled: Boolean) {
        if (profile.useGt5Id9Fixes) {
            prefs(context).edit().putBoolean(profile.comboKey + "safe_area", enabled).apply()
        }
    }

    /** Build 183 kept a single display preference. Attribute it once to the pair selected at upgrade. */
    fun migrateLegacySafeArea(context: Context) {
        val prefs = prefs(context)
        val legacy = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("safe_area_migrated", false) || !legacy.contains("use_receiver_safe_area")) return
        val profile = forTarget(context, TargetDevicePrefs.get(context)?.address)
        val edit = prefs.edit().putBoolean("safe_area_migrated", true)
        val key = profile.comboKey + "safe_area"
        if (profile.useGt5Id9Fixes && !prefs.contains(key)) {
            edit.putBoolean(key, legacy.getBoolean("use_receiver_safe_area", true))
        }
        edit.apply()
    }

    fun saveMode(context: Context, profile: CompatAudioProfile) {
        if (profile.target == null) return
        prefs(context).edit()
            .putString(profile.comboKey + "mode", profile.mode.name)
            .putBoolean(profile.comboKey + "fallback", profile.fallback)
            .apply()
    }

    fun lastReport(context: Context, profile: CompatAudioProfile): String? =
        profile.target?.let { prefs(context).getString(profile.comboKey + "report", null) }

    fun report(context: Context, profile: CompatAudioProfile, message: String) {
        if (profile.target == null) return
        prefs(context).edit().putString(profile.comboKey + "report", message).apply()
    }

    fun phoneFor(profile: CompatAudioProfile): PhoneProfile = profile.phone.resolve(Build.BRAND, Build.MODEL)

    /** 查询发送器实际使用的编码格式。每种采样率只查一次。 */
    fun aacEncoderName(rate: Int): String? = runCatching {
        val format = AacLcEncoder.mediaFormat(rate, AudioSender.CHANNELS, 192_000)
        MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
    }.getOrNull()
}
