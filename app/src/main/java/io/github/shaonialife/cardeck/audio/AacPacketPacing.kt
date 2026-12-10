package io.github.shaonialife.cardeck.audio

/** Separates AAC packets that arrive together without adding a queue or shifting RTP timestamps. */
internal class AacPacketPacing(sampleRate: Int) {
    val minimumGapNs = AacLcEncoder.FRAME_SAMPLES * 1_000_000_000L / (2L * sampleRate)
    private var lastEpoch: Long? = null
    private var lastSendStartedNs = 0L

    fun noteSendStarted(epoch: Long, nowNs: Long) {
        lastEpoch = epoch
        lastSendStartedNs = nowNs
    }

    fun awaitTurn(
        epoch: Long,
        clock: () -> Long,
        park: (Long) -> Unit,
        isCurrent: () -> Boolean,
    ): Boolean {
        while (isCurrent()) {
            // A new stream segment starts immediately. Long gaps already meet the minimum.
            if (lastEpoch != epoch) return true
            val remaining = minimumGapNs - (clock() - lastSendStartedNs)
            if (remaining <= 0L) return true
            park(remaining)
        }
        return false
    }
}
