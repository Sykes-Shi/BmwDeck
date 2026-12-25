package io.github.shaonialife.cardeck.audio

import org.junit.Assert.*
import org.junit.Test

class SoundCheckTest {
    private val silent = AudioFlow(7L, true, 1L, 14_200L, 1L, 930L, "持续采到全零 PCM")
    private val sample = SoundCheck(16_000L, Playback.PLAYING, 3_000L, true, true, true, false, false, silent)

    @Test fun staleReaderCannotReenableOrInvalidateCurrentOwner() {
        val state = io.github.shaonialife.cardeck.airplay.EventReaderState<Any>()
        val first = Any()
        val second = Any()
        state.bind(first)
        assertFalse(state.active(first))
        state.started(first)
        assertTrue(state.active(first))
        state.bind(second)
        state.started(first)
        assertFalse(state.active(first))
        assertFalse(state.active(second))
        state.started(second)
        state.ended(first)
        assertTrue(state.active(second))
        state.ended(second)
        state.started(second)
        assertFalse(state.active(second))
    }

    @Test fun callInterruptsBatchWithoutAdvancingRetainedCursor() {
        val cursor = AudioRtpCursor(480L)
        fun write(batch: Long, active: Long?) = if (canSendAudioFrame(true, batch, active))
            cursor.reserve(batch, 100L, 48_000) else null
        val first = checkNotNull(write(0, 0))
        assertNull(write(0, null))
        assertNull(write(0, 1))
        assertFalse(canSendAudioFrame(false, 1, 1))
        val resumed = checkNotNull(write(1, 1))
        assertEquals(first.nonce + 1L, resumed.nonce)
        assertEquals((first.sequence + 1) and 65535, resumed.sequence)
        assertTrue(resumed.marker)
    }

    @Test fun silentPacketsDifferFromGoodAudio() {
        assertTrue(sample.canOfferRetry)
        assertTrue(sample.label.contains("采样静音"))
        assertTrue(sample.label.contains("正在发包"))
        assertTrue(sample.advice(true).contains("单独"))
        assertFalse(sample.advice(false).contains("可以单独"))
        val healthy = sample.copy(flow = silent.copy(signalAgeMs = 21, failure = null))
        assertFalse(healthy.canOfferRetry)
        assertTrue(healthy.advice(true).contains("音源"))
    }

    @Test fun onlyCurrentPlaybackAndAvailableAudioCanRecover() {
        listOf(
            sample.copy(playback = Playback.PAUSED), sample.copy(playback = Playback.UNKNOWN),
            sample.copy(enabled = false), sample.copy(shared = false), sample.copy(loanPending = true),
            sample.copy(receiverBusy = true), sample.copy(normalMode = false), sample.copy(flow = null),
            sample.copy(flow = silent.copy(failure = null)), sample.copy(flow = silent.copy(signalAgeMs = 0L)),
        ).forEach { assertFalse(it.toString(), it.canOfferRetry) }
        assertTrue(sample.copy(playback = Playback.PAUSED).advice(false).contains("暂停"))
        assertTrue(sample.copy(loanPending = true).label.contains("归还"))
    }

    @Test fun stoppedAndStaleCountersDoNotClaimPlayback() {
        val stopped = silent.copy(running = false, signalAgeMs = 0L)
        assertFalse(stopped.signal)
        assertFalse(stopped.sending)
        assertTrue(sample.copy(flow = stopped).canOfferRetry)
        val stale = silent.copy(signalAgeMs = 5_000L, sendAgeMs = 2_000L, failure = null)
        assertFalse(stale.signal)
        assertFalse(stale.sending)
        assertTrue(sample.copy(flow = stale).label.contains("暂无发包"))
    }

    @Test fun lastSignalExpiresAcrossSilentWindowsAndResets() {
        val stats = PcmCaptureStats(100L)
        val pcm = ByteArray(40)
        stats.reset(0L)
        pcm[0] = 1
        stats.recordRead(pcm, 40, 40, 100L)
        pcm[0] = 0
        stats.recordRead(pcm, 40, 40, 200L)
        stats.recordRead(pcm, 40, 40, 201L)
        assertEquals(101L, stats.signalAgeMs(201L))
        assertFalse(stats.sustainedSilence(201L, 100, 2))
        stats.recordRead(pcm, 40, 40, 300L)
        stats.recordRead(pcm, 40, 40, 301L)
        assertTrue(stats.sustainedSilence(301L, 100, 2))
        assertFalse(stats.sustainedSilence(802L, 100, 2))
        stats.reset(900L)
        assertNull(stats.signalAgeMs(910L))
        assertFalse(stats.sustainedSilence(910L, 100, 2))
    }

    @Test fun idleSamplingIsBoundedAndNotLoggedUntilTap() {
        val lines = mutableListOf<String>()
        val history = SoundHistory()
        for (i in 0..99) history.sample(sample.copy(at = 1_000L * i)) { lines.add(it) }
        assertTrue(lines.isEmpty())
        history.mark(sample.copy(at = 100_000L)) { lines.add(it) }
        assertEquals(11, lines.size)
        assertTrue(lines.first().contains("deltaMs=-10000 "))
        assertTrue(lines.last().contains("deltaMs=0 "))
        for (i in 101..130) history.sample(sample.copy(at = 1_000L * i)) { lines.add(it) }
        assertEquals(21, lines.size)
        assertTrue(lines.last().contains("deltaMs=10000 "))
        assertTrue(lines.all { it.contains("markMs=100000 ") && it.contains("signalAgeMs=") })
    }

    @Test fun repeatedTapExtendsWindowAndDisconnectIsolatesCars() {
        val lines = mutableListOf<String>()
        val h = SoundHistory()
        h.sample(sample.copy(at = 15_000L)) { lines.add(it) }
        h.mark(sample) { lines.add(it) }
        h.mark(sample.copy(at = 16_100L)) { lines.add(it) }
        assertEquals(3, lines.size)
        h.sample(sample.copy(at = 17_000L, loanPending = true)) { lines.add(it) }
        assertTrue(lines.last().contains("markMs=16100 deltaMs=900"))
        assertTrue(lines.last().contains("mainAudioPending=true"))
        h.end { lines.add(it) }
        assertTrue(lines.last().contains("sessionEnded"))
        lines.clear()
        h.sample(sample.copy(at = 18_000L, flow = null)) { lines.add(it) }
        assertTrue(lines.isEmpty())
        h.mark(sample.copy(at = 18_100L, flow = null)) { lines.add(it) }
        assertEquals(2, lines.size)
        assertTrue(lines.none { it.contains("sender=7") })
    }
}
