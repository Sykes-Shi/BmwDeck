package io.github.shaonialife.cardeck.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer

class AacInputQueueTest {
    private data class Queued(val index: Int, val bytes: ByteArray, val presentationUs: Long)

    private class FakePort : AacInputPort {
        var now = 0L
        var buffer: ByteBuffer? = ByteBuffer.allocate(8)
        var onDequeue: (Long) -> Int = { 3 }
        var onBuffer: () -> Unit = {}
        var onDrain: (Long) -> Unit = {}
        var onQueue: () -> Unit = {}
        val waits = mutableListOf<Long>()
        val drainDeadlines = mutableListOf<Long>()
        val queued = mutableListOf<Queued>()
        val events = mutableListOf<String>()

        override fun dequeueInput(timeoutUs: Long): Int {
            waits += timeoutUs
            events += "dequeue"
            return onDequeue(timeoutUs)
        }

        override fun inputBuffer(index: Int): ByteBuffer? {
            onBuffer()
            return buffer
        }

        override fun queueInput(index: Int, size: Int, presentationUs: Long) {
            onQueue()
            val bytes = ByteArray(size)
            requireNotNull(buffer).duplicate().apply { flip() }.get(bytes)
            queued += Queued(index, bytes, presentationUs)
            events += "queue"
        }

        override fun drainOutput(deadlineNanos: Long) {
            drainDeadlines += deadlineNanos
            events += "drain"
            onDrain(deadlineNanos)
        }
    }

    private fun submit(
        port: FakePort,
        pcm: ByteArray = byteArrayOf(1, 2, 3, 4),
        size: Int = pcm.size,
        presentationUs: Long = 21_333L,
        isInterrupted: () -> Boolean = { false },
        lateSlotCurrent: (() -> Boolean)? = null,
    ) = AacInputQueue.submit(port, pcm, size, presentationUs, { port.now }, isInterrupted, lateSlotCurrent)

    private fun failure(block: () -> Unit): IOException {
        try {
            block()
        } catch (error: IOException) {
            return error
        }
        throw AssertionError("Expected IOException")
    }

    @Test
    fun availableInputQueuesExactlyTheRequestedBytesOnce() {
        val port = FakePort()
        submit(port, byteArrayOf(1, 2, 3, 4, 99), size = 4)
        assertEquals(1, port.queued.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), port.queued.single().bytes)
        assertEquals(21_333L, port.queued.single().presentationUs)
        assertEquals(3, port.queued.single().index)
        assertTrue(port.drainDeadlines.isEmpty())
    }

    @Test
    fun transientTimeoutRetriesTheSameFrameAndTimestamp() {
        val port = FakePort()
        var attempt = 0
        port.onDequeue = {
            port.now += 10_000_000L
            if (attempt++ == 0) -1 else 3
        }
        submit(port)
        assertEquals(listOf("dequeue", "drain", "dequeue", "queue"), port.events)
        assertEquals(1, port.queued.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), port.queued.single().bytes)
        assertEquals(21_333L, port.queued.single().presentationUs)
    }

    @Test
    fun drainingOldOutputUnlocksInputAndPreservesOutputOrder() {
        val port = FakePort()
        var inputReady = false
        val output = mutableListOf<Int>()
        port.onDequeue = { if (inputReady) 4 else -1 }
        port.onDrain = {
            output += 1
            inputReady = true
        }
        port.onQueue = { output += 2 }
        submit(port)
        assertEquals(listOf(1, 2), output)
        assertEquals(1, port.queued.size)
        assertEquals(4, port.queued.single().index)
        assertEquals(listOf(AacInputQueue.MAX_WAIT_NANOS), port.drainDeadlines)
    }

    @Test
    fun permanentlyUnavailableInputHasAnAttemptBoundEvenWithoutClockProgress() {
        val port = FakePort()
        port.onDequeue = { -1 }
        assertEquals("aac_input_timeout", failure { submit(port) }.message)
        assertEquals(AacInputQueue.MAX_ATTEMPTS, port.waits.size)
        assertTrue(port.waits.all { it == AacInputQueue.DEQUEUE_TIMEOUT_US })
        assertTrue(port.queued.isEmpty())
    }

    @Test
    fun timeSpentDrainingCountsAgainstTheSameDeadline() {
        val port = FakePort()
        port.onDequeue = { -1 }
        port.onDrain = { port.now = it }
        assertEquals("aac_input_timeout", failure { submit(port) }.message)
        assertEquals(1, port.waits.size)
        assertEquals(1, port.drainDeadlines.size)
        assertTrue(port.queued.isEmpty())
    }

    @Test
    fun lastDequeueIsLimitedToTheRemainingBudget() {
        val port = FakePort()
        var attempt = 0
        port.onDequeue = {
            if (attempt++ == 0) {
                port.now = 95_000_000L
                -1
            } else {
                port.now += 1_000_000L
                2
            }
        }
        submit(port)
        assertEquals(listOf(10_000L, 5_000L), port.waits)
        assertEquals(1, port.queued.size)
    }

    @Test
    fun inputReturnedAtDeadlineIsNotQueued() {
        val port = FakePort()
        port.onDequeue = {
            port.now = AacInputQueue.MAX_WAIT_NANOS
            3
        }
        assertEquals("aac_input_timeout", failure { submit(port) }.message)
        assertTrue(port.queued.isEmpty())
    }

    private fun latePort(nanos: Long, index: Int = 3): FakePort = FakePort().apply {
        onDequeue = {
            now = nanos
            index
        }
    }

    @Test
    fun gt5ReplaysSixObservedLateSlotsWithoutExtendingTheWait() {
        // The first event followed seven empty polls. The remaining five were first-poll returns.
        val samples = listOf(102_031L, 110_163L, 242_065L, 128_746L, 105_002L, 424_756L)
        samples.forEachIndexed { i, micros ->
            val attempts = if (i == 0) 8 else 1
            val port = FakePort()
            port.onDequeue = {
                if (port.waits.size < attempts) {
                    port.now += 10_000_000L
                    -1
                } else {
                    port.now = micros * 1_000L
                    5
                }
            }
            if (i == samples.lastIndex) {
                val error = failure { submit(port, lateSlotCurrent = { true }) } as AacInputTimeout
                assertTrue(error.slotAcquired)
                assertEquals(micros, error.elapsedUs)
                assertTrue(port.queued.isEmpty())
            } else {
                val result = submit(port, presentationUs = 45_678L, lateSlotCurrent = { true })
                assertEquals(AacInputQueue.LateSlot(micros, attempts), result)
                val queued = port.queued.single()
                assertEquals(5, queued.index)
                assertEquals(45_678L, queued.presentationUs)
                assertArrayEquals(byteArrayOf(1, 2, 3, 4), queued.bytes)
            }
            assertEquals(List(attempts) { 10_000L }, port.waits)
            assertEquals(List(attempts - 1) { 100_000_000L }, port.drainDeadlines)
        }
    }

    @Test
    fun acquiredSlotBoundariesAreInclusiveOnlyForOptedInGt5() {
        assertNull(submit(latePort(99_999_999L), lateSlotCurrent = { error("not late") }))
        for (elapsed in listOf(100_000_000L, 100_000_001L, 300_000_000L)) {
            val current = latePort(elapsed, 0)
            assertEquals(AacInputQueue.LateSlot(elapsed / 1_000L, 1), submit(current, lateSlotCurrent = { true }))
            assertEquals(0, current.queued.single().index)
            val other = latePort(elapsed)
            assertTrue(failure { submit(other) } is AacInputTimeout)
            assertTrue(other.queued.isEmpty())
        }
        val stale = latePort(300_000_001L)
        assertTrue(failure { submit(stale, lateSlotCurrent = { true }) } is AacInputTimeout)
        assertTrue(stale.queued.isEmpty())
    }

    @Test
    fun lateSlotOptInCannotExtendEmptyPollOrDrainBudget() {
        val empty = latePort(100_000_000L, -1)
        val error = failure { submit(empty, lateSlotCurrent = { error("no slot") }) } as AacInputTimeout
        assertEquals(false, error.slotAcquired)
        assertEquals(listOf("dequeue"), empty.events)
        val drained = latePort(99_000_000L, -1)
        drained.onDrain = { drained.now = it }
        val expired = failure { submit(drained, lateSlotCurrent = { error("no slot") }) } as AacInputTimeout
        assertEquals("before_dequeue", expired.stage)
        assertEquals(listOf("dequeue", "drain"), drained.events)
    }

    @Test
    fun lateSlotIsRejectedOnStopEpochChangeOrInterrupt() {
        val stopped = latePort(110_000_000L)
        stopped.onBuffer = { error("old session") }
        assertTrue(failure { submit(stopped, lateSlotCurrent = { false }) } is AacInputTimeout)
        var current = true
        val changed = latePort(110_000_000L)
        changed.onBuffer = { current = false }
        val error = failure { submit(changed, lateSlotCurrent = { current }) } as AacInputTimeout
        assertEquals("before_queue", error.stage)
        var interrupted = false
        val cancelled = latePort(110_000_000L)
        cancelled.onBuffer = { interrupted = true }
        assertTrue(
            failure { submit(cancelled, isInterrupted = { interrupted }, lateSlotCurrent = { true }) } is InterruptedIOException,
        )
        val delayed = latePort(180_000_000L)
        delayed.onBuffer = { delayed.now = 300_000_001L }
        assertTrue(failure { submit(delayed, lateSlotCurrent = { true }) } is AacInputTimeout)
        for (port in listOf(stopped, changed, cancelled, delayed)) {
            assertTrue(port.queued.isEmpty())
            assertEquals(1, port.waits.size)
        }
    }

    @Test
    fun lateSlotQueueFailurePreservesCauseAndDoesNotRetry() {
        val port = latePort(120_000_000L)
        val expected = IOException("queue_failed")
        port.onQueue = { throw expected }
        assertSame(expected, failure { submit(port, lateSlotCurrent = { true }) })
        assertEquals(1, port.waits.size)
        assertTrue(port.queued.isEmpty())
        val missing = latePort(150_000_000L)
        missing.buffer = null
        assertEquals("aac_input_buffer_missing", failure { submit(missing, lateSlotCurrent = { true }) }.message)
        assertTrue(missing.queued.isEmpty())
    }

    @Test
    fun timeoutDiagnosticsDistinguishLateInputFromBusyInputAndDrain() {
        for (status in listOf(3, -1)) {
            val port = FakePort()
            port.onDequeue = {
                port.now = AacInputQueue.MAX_WAIT_NANOS
                status
            }
            val error = failure { submit(port) } as AacInputTimeout
            assertEquals("after_dequeue", error.stage)
            assertEquals(status >= 0, error.slotAcquired)
            assertEquals(1, error.attempts)
            assertEquals(100_000L, error.elapsedUs)
            assertTrue(port.queued.isEmpty())
        }
        val draining = FakePort().apply {
            onDequeue = { -1 }
            onDrain = { throw AacInputTimeout() }
        }
        assertEquals("drain_output", (failure { submit(draining) } as AacInputTimeout).stage)
        val busy = FakePort().apply { onDequeue = { -1 } }
        val attempts = failure { submit(busy) } as AacInputTimeout
        assertEquals("attempt_limit", attempts.stage)
        assertEquals(10, attempts.attempts)
    }

    @Test
    fun missingInputBufferFailsWithoutQueuingAnEmptyFrame() {
        val port = FakePort()
        port.buffer = null
        assertEquals("aac_input_buffer_missing", failure { submit(port) }.message)
        assertTrue(port.queued.isEmpty())
    }

    @Test
    fun zeroCapacityBufferFailsBeforeQueue() {
        val port = FakePort()
        port.buffer = ByteBuffer.allocate(0)
        assertEquals("aac_input_buffer_too_small_or_read_only", failure { submit(port) }.message)
        assertTrue(port.queued.isEmpty())
    }

    @Test
    fun tooSmallBufferIsNotPartiallyWrittenOrQueued() {
        val port = FakePort()
        val original = byteArrayOf(7, 8, 9)
        port.buffer = ByteBuffer.wrap(original)
        assertEquals("aac_input_buffer_too_small_or_read_only", failure { submit(port) }.message)
        assertArrayEquals(byteArrayOf(7, 8, 9), original)
        assertTrue(port.queued.isEmpty())
    }

    @Test
    fun readOnlyBufferFailsWithoutQueue() {
        val port = FakePort()
        port.buffer = ByteBuffer.allocate(8).asReadOnlyBuffer()
        assertEquals("aac_input_buffer_too_small_or_read_only", failure { submit(port) }.message)
        assertTrue(port.queued.isEmpty())
    }

    @Test
    fun invalidSourceLengthDoesNotTouchCodec() {
        for (size in listOf(-1, 0, 5)) {
            val port = FakePort()
            assertEquals("aac_invalid_pcm_size", failure { submit(port, size = size) }.message)
            assertTrue(port.events.isEmpty())
        }
    }

    @Test
    fun unexpectedNegativeInputStatusFailsWithoutRetry() {
        val port = FakePort()
        port.onDequeue = { -2 }
        assertEquals("aac_unexpected_input_status", failure { submit(port) }.message)
        assertEquals(listOf("dequeue"), port.events)
    }

    @Test
    fun consecutiveFramesRetainTheirByteAndPresentationOrder() {
        val port = FakePort()
        var attempt = 0
        port.onDequeue = { if (attempt++ % 2 == 0) -1 else 3 }
        submit(port, byteArrayOf(1, 2, 3, 4), presentationUs = 0L)
        submit(port, byteArrayOf(5, 6, 7, 8), presentationUs = 21_333L)
        assertEquals(2, port.queued.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), port.queued[0].bytes)
        assertArrayEquals(byteArrayOf(5, 6, 7, 8), port.queued[1].bytes)
        assertEquals(listOf(0L, 21_333L), port.queued.map { it.presentationUs })
    }

    @Test
    fun cancellationBeforeDequeueDoesNotTouchCodec() {
        val port = FakePort()
        assertTrue(failure { submit(port, isInterrupted = { true }) } is InterruptedIOException)
        assertTrue(port.events.isEmpty())
    }

    @Test
    fun cancellationDuringDequeueDoesNotQueueLateInput() {
        val port = FakePort()
        var interrupted = false
        port.onDequeue = {
            interrupted = true
            3
        }
        assertTrue(failure { submit(port, isInterrupted = { interrupted }) } is InterruptedIOException)
        assertTrue(port.queued.isEmpty())
    }

    @Test
    fun queueFailureIsNotRetriedWithTheSameInputSlot() {
        val port = FakePort()
        val expected = IOException("fake_queue_failure")
        port.onQueue = { throw expected }
        assertSame(expected, failure { submit(port) })
        assertEquals(1, port.waits.size)
        assertTrue(port.queued.isEmpty())
    }

    @Test
    fun drainFailureStopsRetriesAndIsPreserved() {
        val port = FakePort()
        val expected = IOException("fake_drain_failure")
        port.onDequeue = { -1 }
        port.onDrain = { throw expected }
        assertSame(expected, failure { submit(port) })
        assertEquals(1, port.waits.size)
        assertTrue(port.queued.isEmpty())
    }

    /** The last empty poll returns after the nominal deadline. Only the zero-time poll may return a slot. */
    private fun emptyPolls(
        count: Int,
        elapsedNs: Long,
        recheck: FakePort.() -> Int = { 0 },
    ): FakePort = FakePort().apply {
        onDequeue = { wait ->
            when {
                waits.size < count -> {
                    now += 10_000_000L
                    -1
                }
                waits.size == count -> {
                    now = elapsedNs
                    -1
                }
                else -> {
                    assertEquals(count + 1, waits.size)
                    assertEquals(0L, wait)
                    recheck()
                }
            }
        }
    }

    @Test
    fun gt5ObservedEmptyPollsCanQueueTheOriginalFrameOnOneNonblockingRecheck() {
        // V70/217 on GT5: four polls at 08:21:45 and eight at 08:22:45.
        for ((attempts, micros) in listOf(4 to 120_130L, 8 to 104_645L)) {
            val port = emptyPolls(attempts, micros * 1_000L) {
                now += 21_000L
                5
            }
            val slot = submit(port, byteArrayOf(9, 7, 5, 3, 1), 4, 123_456L, lateSlotCurrent = { true })
            assertEquals(AacInputQueue.LateSlot(micros + 21L, attempts + 1, rechecked = true), slot)
            assertEquals(List(attempts) { 10_000L } + 0L, port.waits)
            assertEquals(List(attempts - 1) { 100_000_000L }, port.drainDeadlines)
            val frame = port.queued.single()
            assertEquals(5, frame.index)
            assertArrayEquals(byteArrayOf(9, 7, 5, 3), frame.bytes)
            assertEquals(123_456L, frame.presentationUs)
        }
    }

    @Test
    fun gt5RecheckIncludesBothTimeAndAttemptBoundaries() {
        for (attempts in listOf(2, 9)) {
            for (ns in listOf(100_000_000L, 150_000_000L)) {
                val port = emptyPolls(attempts, ns)
                val slot = submit(port, lateSlotCurrent = { true })
                assertEquals(AacInputQueue.LateSlot(ns / 1_000L, attempts + 1, rechecked = true), slot)
                assertEquals(0, port.queued.single().index)
                assertEquals(attempts + 1, port.waits.size)
                assertEquals(0L, port.waits.last())
            }
        }
    }

    @Test
    fun failedZeroTimeRecheckReturnsToRecoveryWithoutAnotherWaitOrDrain() {
        for (attempts in listOf(2, 4, 8, 9)) {
            val port = emptyPolls(attempts, 120_130_000L) {
                now += 15_000L
                -1
            }
            val timeout = failure { submit(port, lateSlotCurrent = { true }) } as AacInputTimeout
            assertEquals("after_recheck_empty", timeout.stage)
            assertEquals(attempts + 1, timeout.attempts)
            assertEquals(false, timeout.slotAcquired)
            assertEquals(120_145L, timeout.elapsedUs)
            assertEquals(List(attempts) { 10_000L } + 0L, port.waits)
            assertEquals(attempts - 1, port.drainDeadlines.size)
            assertTrue(port.queued.isEmpty())
        }
    }

    @Test
    fun firstEmptyResultSpentBudgetOrExcessiveAgeNeverGetsAnExtraPoll() {
        for ((attempts, ns) in listOf(1 to 120_000_000L, 10 to 100_000_000L, 4 to 150_000_001L)) {
            val port = emptyPolls(attempts, ns) { error("unexpected recheck") }
            assertTrue(failure { submit(port, lateSlotCurrent = { true }) } is AacInputTimeout)
            assertEquals(List(attempts) { 10_000L }, port.waits)
            assertTrue(port.queued.isEmpty())
        }
    }

    @Test
    fun otherProfilesAndExpiredMediaGrantsCannotRecheck() {
        val other = emptyPolls(4, 120_130_000L) { error("other profile") }
        val expired = emptyPolls(8, 104_645_000L) { error("expired grant") }
        assertTrue(failure { submit(other) } is AacInputTimeout)
        assertTrue(failure { submit(expired, lateSlotCurrent = { false }) } is AacInputTimeout)
        assertEquals(4, other.waits.size)
        assertEquals(8, expired.waits.size)
        assertTrue(other.queued.isEmpty() && expired.queued.isEmpty())
    }

    @Test
    fun recheckedSlotExpiresAtTheTighterLimitOnReturnAndBeforeQueue() {
        for (expiresOnReturn in listOf(true, false)) {
            val port = emptyPolls(4, 120_130_000L) {
                if (expiresOnReturn) now = 150_000_001L
                4
            }
            if (!expiresOnReturn) port.onBuffer = { port.now = 150_000_001L }
            assertTrue(failure { submit(port, lateSlotCurrent = { true }) } is AacInputTimeout)
            assertEquals(5, port.waits.size)
            assertTrue(port.queued.isEmpty())
        }
        val directlyAcquired = latePort(299_000_000L)
        assertEquals(AacInputQueue.LateSlot(299_000L, 1), submit(directlyAcquired, lateSlotCurrent = { true }))
        assertEquals(1, directlyAcquired.queued.size)
    }

    @Test
    fun grantChangeOrInterruptDuringRecheckOrBufferLookupCannotQueueAudio() {
        for (onReturn in listOf(true, false)) {
            for (interrupt in listOf(true, false)) {
                var interrupted = false
                var current = true
                fun invalidate() {
                    if (interrupt) interrupted = true else current = false
                }
                val port = emptyPolls(8, 104_645_000L) {
                    if (onReturn) invalidate()
                    1
                }
                if (!onReturn) port.onBuffer = { invalidate() }
                val error = failure { submit(port, isInterrupted = { interrupted }, lateSlotCurrent = { current }) }
                if (interrupt) assertTrue(error is InterruptedIOException) else assertTrue(error is AacInputTimeout)
                assertEquals(9, port.waits.size)
                assertTrue(port.queued.isEmpty())
            }
        }
    }

    @Test
    fun recheckAndQueueFailuresPreserveTheExceptionAndAreNeverRetried() {
        val pollError = IOException("recheck_failed")
        val onPoll = emptyPolls(4, 120_130_000L) { throw pollError }
        assertSame(pollError, failure { submit(onPoll, lateSlotCurrent = { true }) })
        val queueError = IOException("rechecked_slot_queue_failed")
        val onQueue = emptyPolls(4, 120_130_000L)
        var calls = 0
        onQueue.onQueue = {
            calls++
            throw queueError
        }
        assertSame(queueError, failure { submit(onQueue, lateSlotCurrent = { true }) })
        assertEquals(1, calls)
        for (port in listOf(onPoll, onQueue)) {
            assertEquals(5, port.waits.size)
            assertTrue(port.queued.isEmpty())
        }
    }
}
