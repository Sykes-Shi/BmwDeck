package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AacPacketPacingTest {
    @Test
    fun separatesBurstsWithoutMovingTheFirstPacketOfTheNextBatch() {
        val pacing = AacPacketPacing(44_100)
        assertEquals(11_609_977L, pacing.minimumGapNs)
        var now = 0L
        fun releaseAt(arrival: Long): Long {
            now = maxOf(now, arrival)
            assertTrue(pacing.awaitTurn(1L, { now }, { now += it }) { true })
            pacing.noteSendStarted(1L, now)
            return now
        }

        repeat(123 * 107) { batch ->
            val first = batch * 46_439_909L
            assertEquals(first, releaseAt(first))
            assertEquals(first + pacing.minimumGapNs, releaseAt(first + 160_000L))
        }
    }

    @Test
    fun handlesEarlyWakeupsAndStopsWhenTheMediaEpochEnds() {
        val pacing = AacPacketPacing(48_000)
        var now = 0L
        var wakeups = 0
        pacing.noteSendStarted(1L, now)
        assertTrue(pacing.awaitTurn(1L, { now }, { now += if (wakeups++ == 0) it / 2 else it }) { true })
        assertEquals(pacing.minimumGapNs, now)
        assertEquals(2, wakeups)

        pacing.noteSendStarted(1L, now)
        var current = true
        assertFalse(pacing.awaitTurn(1L, { now }, { current = false }) { current })
        assertTrue(pacing.awaitTurn(2L, { now }, { error("new epoch must start immediately") }) { true })
    }
}
