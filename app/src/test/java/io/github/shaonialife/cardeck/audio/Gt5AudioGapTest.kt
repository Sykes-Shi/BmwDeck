package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Gt5AudioGapTest {
    @Test fun firstSendAndShortGapsOnlySetTheNextBaseline() {
        val trace = Gt5AudioGap()
        trace.read(300_000_000L)
        assertNull(trace.sent(1, 300_000_000, 301_000_000, 302_000_000))
        trace.encoded(180_000_000L)
        assertNull(trace.sent(1, 499_000_000, 500_000_000, 501_999_999))
        val gap = checkNotNull(trace.sent(1, 700_000_000, 701_000_000, 701_999_999))
        assertEquals(200_000_000L, gap.gapNs)
        assertEquals(0, gap.reads)
        assertEquals(0, gap.encodes)
    }

    @Test fun aBatchWithDelayedOutputCountsEveryInputExactlyOnce() {
        val trace = Gt5AudioGap()
        trace.sent(0, 0, 0, 0)
        repeat(3) {
            trace.read(15_000_000)
            trace.encoded(170_000_000)
        }
        val gap = checkNotNull(trace.sent(0, 561_000_000, 580_000_000, 649_001_000))
        assertEquals(3, gap.reads)
        assertEquals(3, gap.encodes)
        assertEquals(45_000_000L, gap.readNs)
        assertEquals(510_000_000L, gap.encodeNs)
        assertEquals(19_000_000L, gap.prepareNs)
        assertEquals(69_001_000L, gap.socketNs)
        assertEquals(6_000_000L, gap.otherNs)
        assertTrue(gap.fields().contains("gapUs=649001"))
        val next = checkNotNull(trace.sent(0, 650_000_000, 653_000_000, 1_218_093_000))
        assertEquals(0L, next.readNs)
        assertEquals(0L, next.encodeNs)
        assertEquals(565_093_000L, next.socketNs)
    }

    @Test fun aLoanOrADifferentMediaGrantDoesNotCountAsAStutter() {
        val trace = Gt5AudioGap()
        trace.sent(0, 0, 0, 0)
        trace.read(5_000_000_000L)
        assertNull(trace.sent(1, 5_000_000_000L, 5_000_000_001L, 5_000_000_002L))
        trace.encoded(230_000_000L)
        val gap = checkNotNull(trace.sent(1, 5_240_000_000L, 5_241_000_000L, 5_245_000_000L))
        assertEquals(0L, gap.readNs)
        assertEquals(230_000_000L, gap.encodeNs)
    }
}
