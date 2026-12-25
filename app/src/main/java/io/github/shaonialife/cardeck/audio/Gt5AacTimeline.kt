package io.github.shaonialife.cardeck.audio

/**
 * One clock per recorded GT5 AAC track. Only the RTP writer calls this, under the cursor lock.
 * The input timestamp already includes all previous marker, wake and restart corrections.
 * A pause in delivery can be just queued PCM. Compare sample progress to monotonic time
 * again after the backlog drains, rather than adding the whole pause to the timestamp.
 */
internal class Gt5AacTimeline(private val sampleRate: Int) {
    @Volatile var lastDeficitSamples = 0L
        private set
    private var epochId: Long? = null
    private var originNs = 0L
    private var originTs = 0L
    private var lastNs = 0L
    private var lastTs = 0L
    private var pendingNs: Long? = null
    private var checkNs = 0L
    private var checkDeficit = 0L
    private var checkPackets = 0

    private fun anchor(now: Long, ts: Long, epoch: Long) {
        epochId = epoch
        originNs = now
        originTs = ts
        lastNs = now
        lastTs = ts
        lastDeficitSamples = 0L
        pendingNs = null
    }

    private fun deficit(now: Long, ts: Long): Long =
        (now - originNs) / 1_000L * sampleRate / 1_000_000L - (ts - originTs)

    fun correction(
        nowNs: Long,
        timestamp: Long,
        epoch: Long,
        restarting: Boolean = false,
        confirmedByUser: Boolean = false,
    ): Long {
        if (epoch != epochId || nowNs < lastNs || timestamp < lastTs) {
            anchor(nowNs, timestamp, epoch)
            return 0L
        }
        val interval = nowNs - lastNs
        lastNs = nowNs
        lastTs = timestamp
        lastDeficitSamples = deficit(nowNs, timestamp)
        if (restarting) {
            // The cursor already compensates for the final packet gap on a restart.
            // A confirmed live retry may include an older deficit too. The caller takes
            // the maximum of the two, never their sum.
            if (confirmedByUser) {
                pendingNs = null
                return bounded(lastDeficitSamples)
            }
            if (pendingNs != null) defer(nowNs)
            return 0L
        }
        if (interval >= GAP_NS) defer(nowNs)
        val start = pendingNs ?: return 0L
        val age = nowNs - start
        if (age > MAX_SETTLE_NS) {
            pendingNs = null
            return 0L
        }
        if (age < SETTLE_NS - CHECK_NS) return 0L
        val current = lastDeficitSamples
        if (checkPackets == 0) {
            checkNs = nowNs
            checkDeficit = current
            checkPackets = 1
            return 0L
        }
        checkPackets++
        if (nowNs - checkNs < CHECK_NS || checkPackets < 18) return 0L
        if (kotlin.math.abs(current - checkDeficit) > sampleRate / 16) {
            // A burst is still catching up, or a new stall occurred. Sample again.
            checkPackets = 0
            return 0L
        }
        pendingNs = null
        return bounded(minOf(current, checkDeficit))
    }

    private fun defer(nowNs: Long) {
        pendingNs = nowNs
        checkPackets = 0
    }

    private fun bounded(samples: Long): Long =
        if (samples in sampleRate / 4L..sampleRate * 5L) samples else 0L

    private companion object {
        const val GAP_NS = 600_000_000L
        const val SETTLE_NS = 2_000_000_000L
        const val CHECK_NS = 500_000_000L
        const val MAX_SETTLE_NS = 8_000_000_000L
    }
}
