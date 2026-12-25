package io.github.shaonialife.cardeck.audio

internal enum class Playback(val label: String) {
    PLAYING("播放中"), PAUSED("已暂停"), UNKNOWN("播放状态未知")
}

internal data class AudioFlow(
    val senderId: Long,
    val running: Boolean,
    val readAgeMs: Long?,
    val signalAgeMs: Long?,
    val sendAgeMs: Long?,
    val packets: Long,
    val failure: String?,
    val allowBeforePlayback: Boolean = false,
) {
    private fun Long?.recent() = this != null && this in 0L..1_500L
    val signal get() = running && readAgeMs.recent() && signalAgeMs.recent()
    val sending get() = running && sendAgeMs.recent()
    val captureLabel get() = when {
        !running -> "采音已停"
        !readAgeMs.recent() -> "等待采音"
        !signal -> "采样静音"
        else -> "采到声音"
    }
}

internal data class SoundCheck(
    val at: Long,
    val playback: Playback,
    val positionMs: Long?,
    val enabled: Boolean,
    val shared: Boolean,
    val normalMode: Boolean,
    val loanPending: Boolean,
    val receiverBusy: Boolean,
    val flow: AudioFlow?,
) {
    val canOfferRetry get() = enabled && shared && normalMode && !loanPending && !receiverBusy &&
        flow?.failure != null && !flow.signal &&
        (playback == Playback.PLAYING || (!flow.running && flow.allowBeforePlayback))

    val label get() = when {
        !enabled -> "本次未共享声音"
        !normalMode -> "等待手机通话或语音结束"
        loanPending -> "等待车机归还主音频"
        receiverBusy -> "车机暂时占用声音"
        !shared -> "等待共享授权"
        flow == null -> playback.label + " · 等待音频通道"
        else -> playback.label + " · " + flow.captureLabel + if (flow.sending) " · 正在发包" else " · 暂无发包"
    }

    fun advice(ready: Boolean): String = when {
        !enabled -> "下次连接时选择共享声音。"
        !normalMode || loanPending || receiverBusy -> "请等通话、语音或车机占用结束，恢复播放后再听。"
        !shared -> "请检查本次共享屏幕和声音的授权。"
        canOfferRetry && playback != Playback.PLAYING && ready ->
            "${flow?.failure}。可先点「仅恢复声音」重启手机采音，再播放音乐确认车内是否有声。"
        canOfferRetry && playback != Playback.PLAYING ->
            "${flow?.failure}。音频通道暂未就绪，请保留日志。"
        playback == Playback.PAUSED -> "播放器已暂停。先点播放，再听车内声音。"
        flow == null -> "请检查手机的共享授权和音频模式。"
        flow.signal && flow.sending -> "手机采到了声音，最近也发出了音频包。请在车内确认当前音源和媒体音量。"
        playback == Playback.UNKNOWN -> "请先确认播放器正在播放。"
        canOfferRetry && ready -> "${flow.failure}。可以单独重启一次手机采音，地图和投屏保持连接。"
        canOfferRetry -> "${flow.failure}。当前音频通道暂不支持单独恢复，请保留日志。"
        flow.signal -> "采音有信号，暂未看到新的音频包。请稍后查看发送状态。"
        else -> "请保持播放，等待 10 至 15 秒后再看采音和发包状态。"
    }

    fun fields() = "atMs=$at playback=$playback positionMs=$positionMs enabled=$enabled shared=$shared " +
        "normalMode=$normalMode mainAudioPending=$loanPending receiverBusy=$receiverBusy " +
        "sender=${flow?.senderId} running=${flow?.running} readAgeMs=${flow?.readAgeMs} " +
        "signalAgeMs=${flow?.signalAgeMs} sendAgeMs=${flow?.sendAgeMs} packets=${flow?.packets} failure=${flow?.failure}"
}

/** One instance per video session. Keep only state, never media content or track names. */
internal class SoundHistory {
    private val before = ArrayDeque<SoundCheck>()
    private var markedAt: Long? = null

    fun sample(value: SoundCheck, emit: (String) -> Unit) {
        while (before.isNotEmpty() && value.at - before.first().at > WINDOW) before.removeFirst()
        if (before.size == 12) before.removeFirst()
        before.addLast(value)
        val mark = markedAt ?: return
        val delta = value.at - mark
        if (delta in 1L..(WINDOW + 1_500)) emit(line(mark, value))
        if (delta >= WINDOW) markedAt = null
    }

    fun mark(value: SoundCheck, emit: (String) -> Unit) {
        val previous = markedAt
        if (previous != null && value.at - previous in 0L..WINDOW) {
            emit(line(value.at, value))
        } else {
            before.filter { value.at - it.at in 1L..WINDOW }.forEach { emit(line(value.at, it)) }
            emit(line(value.at, value))
        }
        markedAt = value.at
    }

    fun end(emit: (String) -> Unit) {
        markedAt?.let { emit("AUDIO-MARK: markMs=$it sessionEnded=true") }
        before.clear()
        markedAt = null
    }

    private fun line(mark: Long, value: SoundCheck) =
        "AUDIO-MARK: markMs=$mark deltaMs=${value.at - mark} ${value.fields()}"

    private companion object { const val WINDOW = 10_000L }
}
