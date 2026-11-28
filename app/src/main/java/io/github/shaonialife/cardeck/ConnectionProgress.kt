package io.github.shaonialife.cardeck

import java.security.MessageDigest
import java.util.Locale

/** These are observations by the phone. In particular, a sent picture is not display feedback. */
internal enum class ConnectionStage(val title: String) {
    BLUETOOTH("等蓝牙"),
    HOTSPOT_DETAILS("等热点"),
    WIFI("连热点"),
    INVITATION("等邀请"),
    SESSION("连投屏"),
    PICTURE("等画面"),
    ACTION("待处理"),
}

internal data class ConnectionProgress(
    val stage: ConnectionStage,
    val detail: String,
    val stageSince: Long,
    val returning: Boolean,
    val automatic: Boolean,
) {
    fun at(next: ConnectionStage, message: String, now: Long) =
        copy(stage = next, detail = message, stageSince = if (stage == next) stageSince else now)

    fun showingControlChannel(open: Boolean) =
        if (stage == ConnectionStage.BLUETOOTH && open)
            copy(stage = ConnectionStage.HOTSPOT_DETAILS, detail = "车机蓝牙已连接，等待热点信息")
        else this

    val origin: String
        get() = if (automatic) "车机热点触发" else "手动启动"

    fun summary(now: Long): String {
        val heading = if (returning) "再次连接 · $origin" else origin
        val guidance = when {
            now - stageSince < 15_000L -> ""
            stage != ConnectionStage.BLUETOOTH && stage != ConnectionStage.INVITATION -> ""
            returning -> "\n可保留原配对，在车机「移动设备」中重新选这部手机。"
            else -> "\n请在车机的移动设备列表选择这部手机，确认 Apple CarPlay。"
        }
        return "$heading · $detail$guidance"
    }
}

/** Only a selected/observed Bluetooth peer can identify a previous successful car. */
internal fun projectionHistoryKey(address: String?): String? {
    if (address == null || !bluetoothAddress.matches(address)) return null
    val normalized = address.uppercase(Locale.ROOT)
    if (normalized == "02:00:00:00:00:00" || normalized == "00:00:00:00:00:00" || normalized == "FF:FF:FF:FF:FF:FF") return null
    val bytes = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.US_ASCII))
    return bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }
}

private val bluetoothAddress = Regex("(?i)(?:[a-f0-9]{2}:){5}[a-f0-9]{2}")
