package io.github.shaonialife.cardeck.audio

internal enum class AudioRetryCause(val label: String) {
    AAC_TIMEOUT("AAC 输入超时，发送已停止"),
    CAPTURE_LOST("手机采音管道中断"),
    RETIRED("继续上次手动恢复"),
    SILENCE("持续采到全零 PCM"),
    CONFIRMED_LIVE("用户确认手机有信号且发包时车内无声"),
    ;

    // Only a confirmed terminal failure can be repaired before playback on GT5 + ID9.
    // Retiring a silent sender during an earlier attempt is not a capture failure.
    fun allowBeforePlayback(gt5Id9: Boolean): Boolean =
        gt5Id9 && (this == AAC_TIMEOUT || this == CAPTURE_LOST)
}

/** A rejected tap is separate from a retry which actually starts. No automatic audio changes. */
internal enum class AudioRetryBlock(val hint: String) {
    SESSION_CHANGED("连接或共享状态已变化，请查看当前投屏状态"),
    BUSY("正在恢复手机采音，请稍候"),
    MAIN_AUDIO_PENDING("车机正在使用主音频，请等归还后再试"),
    CAPTURE_CHANGED("采音状态已变化，本次未重启，请查看手机音频状态"),
    CHANNEL_NOT_READY("音频通道暂未就绪，请稍后再试"),
    PHONE_MODE("手机暂未回到普通声音模式，请等通话或语音结束后再试"),
    PLAYBACK_INACTIVE("未检测到播放，请先播放音乐再试"),
    ;

    companion object {
        /** Recheck the sender and the active session at the tap and again on the worker. */
        inline fun check(
            current: Boolean,
            mainAudioPending: Boolean,
            eligible: Boolean,
            channelReady: () -> Boolean,
            phoneReady: () -> Boolean,
            playbackReady: () -> Boolean = { true },
        ): AudioRetryBlock? = when {
            !current -> SESSION_CHANGED
            mainAudioPending -> MAIN_AUDIO_PENDING
            !eligible -> CAPTURE_CHANGED
            !channelReady() -> CHANNEL_NOT_READY
            !phoneReady() -> PHONE_MODE
            !playbackReady() -> PLAYBACK_INACTIVE
            else -> null
        }
    }
}
