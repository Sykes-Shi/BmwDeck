package io.github.shaonialife.cardeck.audio

/**
 * Owned by one recorded track. Only AudioWatch's main-thread tick mutates this state.
 * A fresh sender must not get a fresh retry budget just by being constructed.
 */
internal class Gt5AacAutoRecovery {
    private var armed = true
    private var lastSender: Long? = null
    private var lastEpoch: Long? = null
    private var lastAt = 0L
    private var pendingAt: Long? = null
    private var healthyAt: Long? = null
    private var initialPackets = 0L
    private var lastPackets = 0L

    fun claim(
        sample: SoundCheck,
        cause: AudioRetryCause?,
        epoch: Long?,
        channelReady: Boolean,
    ): Boolean {
        val flow = sample.flow
        val now = sample.at
        val allowed = flow != null && epoch != null && channelReady && sample.enabled && sample.shared &&
            sample.normalMode && !sample.loanPending && !sample.receiverBusy && sample.playback == Playback.PLAYING
        if (!allowed || lastSender != flow?.senderId || lastEpoch != epoch || now - lastAt !in 1L..MAX_TICK_GAP_MS) {
            pendingAt = null
            healthyAt = null
        }
        lastSender = flow?.senderId
        lastEpoch = epoch
        lastAt = now
        if (!allowed || flow == null) return false

        if (!armed) {
            if (!flow.sending || cause != null) {
                healthyAt = null
                return false
            }
            if (healthyAt == null || flow.packets <= lastPackets) {
                healthyAt = now
                initialPackets = flow.packets
            }
            lastPackets = flow.packets
            if (now - checkNotNull(healthyAt) >= REARM_MS && flow.packets - initialPackets >= REARM_PACKETS) {
                armed = true
                healthyAt = null
            }
            return false
        }
        if (flow.running || cause != AudioRetryCause.AAC_TIMEOUT || !sample.canOfferRetry) {
            pendingAt = null
            return false
        }
        val since = pendingAt ?: now.also { pendingAt = it }
        if (now - since < CONFIRM_MS) return false
        // Spend before dispatch. A blocked or failed launch leaves manual recovery available.
        pendingAt = null
        armed = false
        return true
    }

    private companion object {
        const val CONFIRM_MS = 1_000L
        const val MAX_TICK_GAP_MS = 2_500L
        const val REARM_MS = 15_000L
        const val REARM_PACKETS = 300L
    }
}
