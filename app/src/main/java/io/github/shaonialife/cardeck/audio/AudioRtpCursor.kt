package io.github.shaonialife.cardeck.audio

/** A media grant can change within one encrypted stream. Only the RTP marker and wall-clock
 * anchor start a new segment; the packet number, sample cursor and key nonce are never reset. */
internal class AudioRtpCursor(private val samplesPerPacket: Long) {
    var sequence = 0
        private set
    @Volatile var timestamp = 0L
        private set
    var nonce = 0L
        private set
    @Volatile var lastEpoch: Long? = null
        private set

    internal data class SyncPosition(val timestamp: Long, val epoch: Long?, val segment: Long)
    internal data class PacketPosition(
        val sequence: Int,
        val timestamp: Long,
        val nonce: Long,
        val marker: Boolean,
        val missingSamples: Long,
    )

    private var segment = 0L
    private var lastPacketAtNanos: Long? = null
    private var gt5Timeline: Gt5AacTimeline? = null

    @Synchronized
    fun gt5AacTimeline(sampleRate: Int): Gt5AacTimeline =
        gt5Timeline ?: Gt5AacTimeline(sampleRate).also { gt5Timeline = it }

    @Synchronized fun syncPosition() = SyncPosition(timestamp, lastEpoch, segment)

    @Synchronized
    fun advance(epoch: Long, missingSamples: Long = 0L, restarted: Boolean = false) {
        if (restarted || missingSamples > 0 || epoch != (lastEpoch ?: 0L)) segment++
        sequence = (sequence + 1) and 0xFFFF
        timestamp += samplesPerPacket + missingSamples
        nonce++
        lastEpoch = epoch
    }

    /** Reserve before encryption and send, including when a UDP write later fails. */
    @Synchronized
    fun reserve(
        epoch: Long,
        atNanos: Long,
        sampleRate: Int,
        wakeGap: Long = 0L,
        restarted: Boolean = false,
    ): PacketPosition {
        val previous = lastPacketAtNanos
        val restartGap = if (restarted && previous != null) {
            val elapsedMs = (atNanos - previous).coerceAtLeast(0L) / 1_000_000L
            (elapsedMs * sampleRate / 1_000L - samplesPerPacket).coerceAtLeast(0L)
        } else 0L
        val missingSamples = maxOf(wakeGap, restartGap)
        val marker = restarted || missingSamples > 0 || epoch != lastEpoch
        val packet = PacketPosition(sequence, timestamp + missingSamples, nonce, marker, missingSamples)
        advance(epoch, missingSamples, restarted)
        lastPacketAtNanos = atNanos
        return packet
    }
}

/** A negative ICMP response silences this optional port. When BMW returns main audio,
 * allow just one new timing anchor after the first packet of that new media segment. */
internal class AudioSyncCadence {
    private var quietEpoch: Long? = null

    fun allow(epoch: Long): Boolean {
        if (quietEpoch == epoch) return false
        if (quietEpoch != null) quietEpoch = epoch
        return true
    }

    fun refused(epoch: Long) {
        quietEpoch = epoch
    }
}

/** A stale batch lost its turn to a phone call, not its transport. */
internal fun canSendAudioFrame(running: Boolean, batchEpoch: Long, currentEpoch: Long?) =
    running && currentEpoch == batchEpoch
