package io.github.shaonialife.cardeck.audio

/** 本机混音与媒体包的只读观察，不推断接收端是否出声。 */
internal enum class Gt5AudioStatus {
    STOPPED, WAITING_FIRST, STALE, SILENT, SENDING;

    companion object {
        // 连接页每秒刷新一次。此阈值只影响显示，不触发重连或重新采音。
        private const val RECENT_NS = 2_000_000_000L

        fun from(running: Boolean, packets: AudioSendStats.Snapshot, sustainedSilence: Boolean): Gt5AudioStatus {
            if (!running) return STOPPED
            val last = packets.lastSuccessfulSendElapsedNs ?: return WAITING_FIRST
            if (packets.sampledAtElapsedNs - last > RECENT_NS) return STALE
            return if (sustainedSilence) SILENT else SENDING
        }
    }
}
