package io.github.shaonialife.cardeck.audio

/** A report of inaudible output is meaningful only for the live sender the user marked. */
internal class Gt5LiveMark private constructor(
    val senderId: Long,
    val epoch: Long,
    private val at: Long,
) {
    fun valid(sample: SoundCheck, currentEpoch: Long?): Boolean =
        sample.at - at in 0L..15_000L && currentEpoch == epoch &&
            matches(sample.flow, senderId) && available(sample)

    fun stillSending(flow: AudioFlow, now: Long, currentEpoch: Long?): Boolean =
        now - at in 0L..15_000L && currentEpoch == epoch && matches(flow, senderId)

    companion object {
        private fun matches(flow: AudioFlow?, id: Long): Boolean =
            flow != null && flow.senderId == id && flow.running && flow.failure == null &&
                flow.packets >= 24L && flow.readAgeMs.fresh() &&
                flow.signalAgeMs.fresh() && flow.sendAgeMs.fresh()

        private fun Long?.fresh(): Boolean = this != null && this in 0L..500L

        private fun available(sample: SoundCheck): Boolean =
            sample.enabled && sample.shared && sample.playback == Playback.PLAYING &&
                sample.normalMode && !sample.loanPending && !sample.receiverBusy

        fun offer(sample: SoundCheck, epoch: Long?, gt5Aac: Boolean, ready: Boolean): Gt5LiveMark? {
            val flow = sample.flow ?: return null
            if (!gt5Aac || !ready || epoch == null || !available(sample) || !matches(flow, flow.senderId)) return null
            return Gt5LiveMark(flow.senderId, epoch, sample.at)
        }
    }
}
