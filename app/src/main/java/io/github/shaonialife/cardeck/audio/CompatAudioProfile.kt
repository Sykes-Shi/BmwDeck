package io.github.shaonialife.cardeck.audio

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import java.util.Locale

internal enum class HeadUnitProfile(val label: String) {
    AUTO("自动识别"),
    ID6("BMW iDrive 6"),
    ID7("BMW iDrive 7"),
    ID8("BMW iDrive 8 / 8.5"),
    ID9("BMW iDrive 9"),
    OTHER("其他车机");

    fun resolve(identity: String): HeadUnitProfile {
        if (this != AUTO) return this
        return when {
            identity.contains("IDC23", true) -> ID9
            identity.contains("NBT EVO", true) || identity.contains("NBTEVO", true) -> ID6
            identity.contains("MGU-50-P", true) -> ID7
            else -> OTHER
        }
    }
}

internal enum class PhoneProfile(val label: String) {
    AUTO("使用本机型号"),
    GT5("真我 GT5"),
    ONEPLUS("一加"),
    XIAOMI("小米 / Redmi"),
    SAMSUNG("三星"),
    OPPO("OPPO"),
    VIVO("vivo / iQOO"),
    OTHER("通用手机");

    fun resolve(brand: String, model: String): PhoneProfile {
        if (this != AUTO) return this
        val maker = brand.lowercase(Locale.ROOT)
        return when {
            maker == "realme" && model.lowercase(Locale.ROOT) in setOf("realme gt5", "realme gt 5", "rmx3820") -> GT5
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
) {
    val comboKey: String get() = "${target ?: ""}/${head.name}/${phone.name}/"

    fun order(
        declared: List<AudioProfile>,
        actualCar: HeadUnitProfile,
        actualPhone: PhoneProfile,
        canEncodeAac: (Int) -> Boolean,
    ): List<AudioProfile> {
        val eligible = declared.filter { it.codec == AudioCodec.PCM || canEncodeAac(it.sampleRate) }
        val desired = mode.codec
        if (desired != null) {
            val (matching, others) = eligible.partition { it.codec == desired }
            return if (fallback) matching + others else matching
        }
        // GT5 / ID9 的一次实测协商到了 AAC 48 kHz。仅在双方仍支持它时提前尝试。
        if (actualCar == HeadUnitProfile.ID9 && actualPhone == PhoneProfile.GT5) {
            return eligible.sortedByDescending { it.codec == AudioCodec.AAC_LC && it.sampleRate == 48_000 }
        }
        return eligible
    }
}

internal object CompatAudioPrefs {
    private fun prefs(context: Context) = context.getSharedPreferences("compat_audio_profiles_v1", Context.MODE_PRIVATE)

    fun forTarget(context: Context, targetAddress: String?): CompatAudioProfile {
        val address = targetAddress?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT) ?: return CompatAudioProfile()
        val prefs = prefs(context)
        val headName = prefs.getString("$address/car", null)
        val phoneName = prefs.getString("$address/phone", null)
        val base = CompatAudioProfile(
            target = address,
            head = HeadUnitProfile.entries.firstOrNull { it.name == headName } ?: HeadUnitProfile.AUTO,
            phone = PhoneProfile.entries.firstOrNull { it.name == phoneName } ?: PhoneProfile.AUTO,
        )
        val modeName = prefs.getString(base.comboKey + "mode", null)
        return base.copy(
            mode = CompatAudioMode.entries.firstOrNull { it.name == modeName } ?: CompatAudioMode.AUTO,
            fallback = prefs.getBoolean(base.comboKey + "fallback", true),
        )
    }

    fun choosePair(context: Context, profile: CompatAudioProfile) {
        val address = profile.target ?: return
        prefs(context).edit()
            .putString("$address/car", profile.head.name)
            .putString("$address/phone", profile.phone.name)
            .apply()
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
