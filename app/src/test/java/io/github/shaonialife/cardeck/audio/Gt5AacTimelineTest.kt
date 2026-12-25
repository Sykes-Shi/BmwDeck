package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Gt5AacTimelineTest {
    // Keep time in 48 kHz sample periods. Rounding each AAC frame to 21 ms would
    // introduce a false 300 ms deficit in a run of just 900 packets.
    private class Stream {
        private val timeline = Gt5AacTimeline(48_000)
        private val cursor = AudioRtpCursor(1_024L)
        private var wall = 48_000_000L
        var epoch = 0L
        val corrections = mutableListOf<Long>()

        fun packet(elapsed: Long = 1_024L, restarting: Boolean = false, confirmedByUser: Boolean = false) {
            wall += elapsed
            val nowNs = wall * 1_000_000L / 48L
            val ts = cursor.timestamp
            val seq = cursor.sequence
            val nonce = cursor.nonce
            val segment = cursor.syncPosition().segment
            val delta = timeline.correction(nowNs, ts, epoch, restarting, confirmedByUser)
            val sent = cursor.reserve(epoch, nowNs, 48_000, delta, restarting)
            if (delta != 0L) {
                assertTrue((!restarting || confirmedByUser) && sent.marker)
                assertEquals(segment + 1L, cursor.syncPosition().segment)
                assertEquals(ts + delta, sent.timestamp)
                assertEquals(seq, sent.sequence)
                assertEquals(nonce, sent.nonce)
                corrections.add(delta)
            }
        }

        fun flow(count: Int, interval: Long = 1_024L) = repeat(count) { packet(interval) }

        fun expect(vararg ms: Double) {
            assertEquals("corrections in samples: $corrections", ms.size, corrections.size)
            ms.forEachIndexed { index, expected -> assertEquals(expected, corrections[index] / 48.0, 2.0) }
        }
    }

    @Test fun firstSenderAccountsForEarlierRestartAndWaitsAfterTheLastStall() = with(Stream()) {
        flow(150)
        // Model sender 1 in 172204. The restart already inserted 17,792 samples.
        packet(392L * 48, restarting = true)
        flow(24, 448L) // 288 ms of buffered audio catches up.
        flow(300)
        packet(1_368L * 48)
        flow(60)
        packet(867L * 48)
        packet(330L * 48)
        flow(65)
        expect() // Over 2 s from the first gap, under 2 s from the last one.
        flow(320)
        // 1,368 + 867 + 330 - 3 AAC frame intervals - 288 ms already caught up.
        expect(2_213.0)
    }

    @Test fun thirdSenderAdvancesOnlyByTheResidualAfterTheBurst() = with(Stream()) {
        flow(150)
        packet(193L * 48, restarting = true) // Cursor already adds 8,240 samples.
        flow(8, 544L) // 80 ms of prior lead.
        flow(300)
        packet(691L * 48)
        flow(24, 432L) // Another 296 ms recovered after the long interval.
        flow(60)
        expect()
        flow(340)
        expect(691.0 - 1_024.0 / 48 - 80.0 - 296.0)
    }

    @Test fun bufferedAudioThatCatchesUpOrLeavesOnlySmallJitterIsNotSkipped() {
        for (remaining in listOf(0L, 180L)) with(Stream()) {
            flow(150)
            packet(1_024L + 768L * 48)
            flow(48, 1_024L - (768L - remaining))
            flow(360)
            expect()
        }
    }

    @Test fun normalTrafficAndShortStallsDoNotTriggerAJump() = with(Stream()) {
        flow(1_500)
        packet(427L * 48)
        flow(300)
        expect()
    }

    @Test fun independentStallsCanEachBeCorrectedOnceWithoutRecountingTheFirst() = with(Stream()) {
        flow(150)
        packet(1_024L + 880L * 48)
        flow(900)
        expect(880.0)
        packet(1_024L + 710L * 48)
        flow(900)
        expect(880.0, 710.0)
    }

    @Test fun interruptionAlreadyHandledByTheCursorIsNeverAddedAgain() = with(Stream()) {
        flow(150)
        packet(1_500L * 48, restarting = true)
        flow(400)
        expect()
    }

    @Test fun aLateBurstDefersCorrectionUntilAStableWindow() = with(Stream()) {
        flow(150)
        packet(1_024L + 1_000L * 48)
        flow(76)
        flow(48, 524L) // 500 ms caught up during the first stability check.
        expect()
        flow(320)
        expect(500.0)
    }

    @Test fun sparsePacketsCannotProveStableProgressBeforeExpiry() = with(Stream()) {
        flow(150)
        packet(1_024L + 800L * 48)
        flow(82, 100L * 48)
        flow(300)
        expect()
    }

    @Test fun confirmedRetryUsesTheNetDeficitIncludingTheCurrentGapOnlyOnce() = with(Stream()) {
        flow(150)
        packet(1_024L + 770L * 48)
        flow(30)
        packet(1_024L + 360L * 48, restarting = true, confirmedByUser = true)
        // The cursor must use 1,130 ms, not the sum of 1,130 ms and its own restart gap.
        expect(1_130.0)
        flow(330)
        expect(1_130.0)
    }

    @Test fun aNewMediaGrantOrBackwardsClockCancelsThePendingGap() {
        for (newGrant in listOf(true, false)) with(Stream()) {
            flow(150)
            packet(1_400L * 48)
            flow(28)
            if (newGrant) epoch++ else packet(-100L * 48)
            flow(340)
            expect()
        }
    }

    @Test fun unusuallyLargeDiscontinuityIsNotAppliedAsAnAutomaticSkip() = with(Stream()) {
        flow(150)
        packet(7_000L * 48)
        flow(350)
        expect()
    }
}
