package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class Gt5AudioStatusTest {
    private val stats = AudioSendStats()

    private fun send(at: Long, ok: Boolean = true) =
        stats.recordSend(at - 1, at, 12, 48, 352, ok)

    private fun status(at: Long, running: Boolean = true, silent: Boolean = false) =
        Gt5AudioStatus.from(running, stats.snapshot(at), silent)

    @Test fun runningBeforeFirstSuccessfulMediaPacketStillWaits() {
        stats.reset(0)
        assertEquals(Gt5AudioStatus.WAITING_FIRST, status(1))
        send(10, false)
        assertEquals(Gt5AudioStatus.WAITING_FIRST, status(12, silent = true))
        send(20)
        assertEquals(Gt5AudioStatus.SENDING, status(21))
    }

    @Test fun staleBoundaryIsMeasuredFromLastSuccessNotTheLastAttempt() {
        send(3)
        send(2_000_000_002, false)
        assertEquals(Gt5AudioStatus.SENDING, status(2_000_000_003))
        assertEquals(Gt5AudioStatus.STALE, status(2_000_000_004))
        assertEquals(Gt5AudioStatus.STALE, status(2_000_000_004, silent = true))
        send(2_000_000_005)
        assertEquals(Gt5AudioStatus.SENDING, status(2_000_000_006))
    }

    @Test fun twoWindowsOfZerosAreDistinctFromNoPacketsAndClearOnNewMusic() {
        val pcm = PcmCaptureStats()
        val zero = ByteArray(400)
        pcm.reset(0)
        repeat(11) { pcm.recordRead(zero, zero.size, zero.size, (it + 1) * 1_000L) }
        send(11_000_000_000L)
        assertEquals(Gt5AudioStatus.SILENT, status(11_000_000_001L, silent = pcm.sustainedSilence(11_000, 100, 2)))
        zero[0] = 1
        pcm.recordRead(zero, zero.size, zero.size, 11_100)
        assertEquals(Gt5AudioStatus.SENDING, status(11_100_000_000L, silent = pcm.sustainedSilence(11_100, 100, 2)))
    }

    @Test fun stoppedOrNewSenderCannotReuseAnOldSuccess() {
        send(10)
        assertEquals(Gt5AudioStatus.STOPPED, status(11, running = false, silent = true))
        stats.reset(12)
        assertEquals(Gt5AudioStatus.WAITING_FIRST, status(13))
    }
}
