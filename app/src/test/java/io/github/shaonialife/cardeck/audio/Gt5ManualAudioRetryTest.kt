package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Gt5ManualAudioRetryTest {
    private val stats = PcmCaptureStats()
    private val pcm = ByteArray(400)

    private fun read(atMs: Long) = stats.recordRead(pcm, pcm.size, pcm.size, atMs)
    private fun silent(atMs: Long) = stats.sustainedSilence(atMs, sampleRate = 100, channels = 2)

    @Test fun twoFullPopulatedSilentWindowsPlusCurrentFreshSilentSamples() {
        stats.reset(0)
        for (i in 1..10) read(i * 1_000L)
        assertFalse(silent(10_000))
        read(10_100)
        assertTrue(silent(10_100))
        assertFalse(silent(10_601))
        pcm[0] = 1
        read(10_602)
        assertFalse(silent(10_602))
        stats.reset(10_602)
        assertFalse(silent(10_602))
    }

    @Test fun sparseZeroReadsOrRecentMusicDoNotOfferRecapture() {
        stats.reset(0)
        read(5_000)
        read(10_000)
        read(10_100)
        assertFalse(silent(10_100))
        stats.reset(0)
        for (i in 1..11) {
            pcm[0] = if (i == 7) 1 else 0
            read(i * 1_000L)
        }
        assertFalse(silent(11_000))
    }

    @Test fun incompleteOrFailedReadsDoNotCountAsPopulatedSilence() {
        stats.reset(0)
        for (i in 1..10) read(i * 1_000L)
        stats.recordRead(pcm, pcm.size - 2, pcm.size, 10_100)
        assertFalse(silent(10_100))
    }

    @Test fun pcmAndAacResumeAfterLastReservedPacketIncludingAnUncertainWrite() {
        for (codec in listOf(AudioCodec.PCM, AudioCodec.AAC_LC)) {
            val cursor = AudioSender.newRtpCursor(codec)
            cursor.reserve(0, 1_000_000_000, 48_000)
            val uncertain = cursor.reserve(0, 1_020_000_000, 48_000)
            val resumed = cursor.reserve(0, 3_020_000_000, 48_000, restarted = true)
            assertEquals(uncertain.sequence + 1, resumed.sequence)
            assertEquals(uncertain.nonce + 1, resumed.nonce)
            assertEquals(uncertain.timestamp + 96_000L, resumed.timestamp)
            assertTrue(resumed.marker)
            assertFalse(cursor.reserve(0, 3_040_000_000, 48_000).marker)
        }
    }
}
