package io.github.shaonialife.cardeck.audio

/**
 * Called only by the GT5 AAC writer. Account for work between consecutive successful
 * socket returns. A codec can consume several inputs before emitting its next frame, or
 * emit a batch in one call. Never charge a read or an encode to two different packets.
 */
internal class Gt5AudioGap {
    private var lastEnd = -1L
    private var lastEpoch = -1L
    private var reads = 0
    private var encodes = 0
    private var readNs = 0L
    private var encodeNs = 0L

    fun read(durationNs: Long) {
        reads++
        readNs += durationNs.coerceAtLeast(0L)
    }

    fun encoded(durationNs: Long) {
        encodes++
        encodeNs += durationNs.coerceAtLeast(0L)
    }

    data class Interval(
        val endNs: Long, val gapNs: Long,
        val reads: Int, val readNs: Long, val encodes: Int, val encodeNs: Long,
        val prepareNs: Long, val socketNs: Long,
    ) {
        val otherNs get() = (gapNs - readNs - encodeNs - prepareNs - socketNs).coerceAtLeast(0L)

        fun fields() =
            "endElapsedNs=$endNs gapUs=${gapNs / 1_000L} reads=$reads readUs=${readNs / 1_000L} " +
                "encodes=$encodes encodeUs=${encodeNs / 1_000L} prepareUs=${prepareNs / 1_000L} " +
                "socketUs=${socketNs / 1_000L} otherUs=${otherNs / 1_000L}"
    }

    fun sent(epoch: Long, beginNs: Long, socketNs: Long, endNs: Long): Interval? {
        val gap = endNs - lastEnd
        val record = if (lastEnd >= 0L && epoch == lastEpoch && gap >= 200_000_000L &&
            beginNs >= lastEnd && socketNs in beginNs..endNs
        ) {
            Interval(endNs, gap, reads, readNs, encodes, encodeNs, socketNs - beginNs, endNs - socketNs)
        } else null
        lastEpoch = epoch
        lastEnd = endNs
        reads = 0
        encodes = 0
        readNs = 0L
        encodeNs = 0L
        return record
    }
}
