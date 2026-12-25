package io.github.shaonialife.cardeck

import java.security.MessageDigest
import java.util.Locale

/** These are observations by the phone. In particular, a sent picture is not display feedback. */
internal enum class ConnectionStage(val title: String) {
    BLUETOOTH("等蓝牙"),
    HOTSPOT_DETAILS("等热点"),
    WIFI("连热点"),
    REGISTER("登记中"),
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
    private val addressUnavailable: Boolean = false,
    private val waitingForPermit: Boolean = false,
) {
    fun at(next: ConnectionStage, message: String, now: Long) =
        copy(stage = next, detail = message, stageSince = if (stage == next) stageSince else now,
            addressUnavailable = false, waitingForPermit = false)

    fun showingControlChannel(open: Boolean, identity: BluetoothIdentityHint? = null): ConnectionProgress {
        if (!open || stage != ConnectionStage.BLUETOOTH) return this
        val live = identity?.takeIf { it.since >= stageSince }
        return copy(
            stage = ConnectionStage.HOTSPOT_DETAILS,
            stageSince = live?.since ?: stageSince,
            detail = if (live?.unavailable == true) "本机蓝牙地址不可用，请检查 Shizuku 是否运行并授权"
                else "车机蓝牙已连接，等待热点信息",
            addressUnavailable = live?.unavailable == true,
        )
    }

    fun showingForbidden(forbidden: Boolean): ConnectionProgress =
        if (stage == ConnectionStage.SESSION && forbidden)
            copy(detail = "车机返回 403，正在等待投屏许可。请保留配对，确认车机已选择这部手机。", waitingForPermit = true)
        else this

    val origin: String
        get() = if (automatic) "车机热点触发" else "手动启动"

    fun summary(now: Long): String {
        val heading = if (returning) "再次连接 · $origin" else origin
        val guidance = when {
            now - stageSince < 15_000L || addressUnavailable || waitingForPermit -> ""
            else -> when (stage) {
                ConnectionStage.BLUETOOTH -> if (returning) "可保留原配对，在车机「移动设备」中重新选这部手机。"
                    else "请在车机「移动设备」中选择这部手机，确认 Apple CarPlay。"
                ConnectionStage.HOTSPOT_DETAILS -> "请在车机打开无线 CarPlay，选择这部手机。"
                ConnectionStage.WIFI -> "请查看手机上的 WLAN 加入确认。若开了个人热点，请先关闭。"
                ConnectionStage.REGISTER -> "请保持本车热点连接，在车机选择这部手机。"
                ConnectionStage.INVITATION -> "请在车机「移动设备」中选这部手机。若其他手机正使用 CarPlay，请先断开它。"
                ConnectionStage.SESSION -> "请在车机确认 CarPlay 连接请求。"
                ConnectionStage.PICTURE -> "首帧尚未送出。请检查手机是否有待确认的投屏授权。"
                ConnectionStage.ACTION -> ""
            }
        }
        return "$heading · $detail" + if (guidance.isEmpty()) "" else "\n$guidance"
    }
}

/** Per control link. Only availability and an elapsed timestamp reach the UI. */
internal data class BluetoothIdentityHint(val since: Long, val unavailable: Boolean)

internal fun sessionFailureHint(forbidden: Boolean, setupFailed: Boolean): String = when {
    forbidden -> "车机返回 403。请在车机确认允许这部手机使用 CarPlay，再重新连接。"
    setupFailed -> "投屏会话建立失败，请在车机选择这部手机的 CarPlay 后重试。"
    else -> "投屏会话已结束，可在车机「移动设备」中重新选这部手机"
}

internal fun sentPictureHint(elapsed: Long, canReturn: Boolean): String = when {
    elapsed !in 0L until 30_000L -> ""
    canReturn -> "\n若车机仍黑屏，点「返回车机投屏」。"
    else -> "\n若车机仍黑屏，请在车机选择这部手机的 CarPlay。"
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
