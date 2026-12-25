package io.github.shaonialife.cardeck.audio

import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Gt5CaptureHandoffTest {
    @Test fun onlyExplicitActiveReadFailuresQualify() {
        for (reason in listOf("pipe_eof", "pipe_read_failed", "record_read_failed", "record_stalled")) {
            val handoff = CaptureHandoff()
            handoff.noteReadEnd(reason, true)
            assertTrue(handoff.readFailed)
            handoff.noteReadEnd(reason, false)
            assertFalse(handoff.readFailed)
        }
    }

    @Test fun cancelledDeadOrUnrelatedFailuresNeverQualify() {
        for (reason in listOf(null, "owner_gone", "cancelled", "service_died", "unknown_remote_error",
            "consumer_closed", "open_rejected", "read_pcm:SecurityException", "send_error")) {
            val handoff = CaptureHandoff()
            handoff.noteReadEnd(reason, true)
            assertFalse(handoff.readFailed)
        }
    }

    @Test fun finishedReaderDoesNotBypassOutstandingOwnerAndTimeoutNeverForcesRelease() {
        val finished = CountDownLatch(0)
        val handoff = CaptureHandoff()
        assertFalse(handoff.awaitRetirement(finished, 1))
        assertFalse(handoff.awaitRetirement(finished, 0))
        handoff.released.countDown()
        assertTrue(handoff.awaitRetirement(finished, 0))
    }

    @Test fun oldOwnerCannotReleaseTheNextSenderAndReaderMustHaveExited() {
        val handoff = CaptureHandoff()
        val finished = CountDownLatch(1)
        handoff.released.countDown()
        assertFalse(handoff.awaitRetirement(finished, 0))
        finished.countDown()
        assertTrue(handoff.awaitRetirement(finished, 0))
        assertFalse(CaptureHandoff().awaitRetirement(finished, 0))
    }
}
