package io.github.shaonialife.cardeck.audio

import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer

internal class AacInputTimeout(
    val stage: String = "unknown",
    val attempts: Int = 0,
    val slotAcquired: Boolean = false,
    val elapsedUs: Long = 0L,
) : IOException("aac_input_timeout")

/** Bound codec restarts within an interruption, using actual packet progress to authorize a new retry. */
internal class AacTimeoutRecovery(
    private val window: SupplementalWindow = SupplementalWindow.DEFAULT,
) {
    // A short second stall on GT5 can follow several seconds of healthy AAC output.
    // Only the second attempt changes. The full rearm window is shared by both policies.
    enum class SupplementalWindow(val nanos: Long, val packets: Int) {
        DEFAULT(5_000_000_000L, 200),
        GT5_ID9(1_500_000_000L, 64),
    }

    private var restarts = 0
    private var stableSinceNanos = 0L
    private var lastPacketNanos: Long? = null
    private var stablePackets = 0

    fun notePacketSent(sentAtNanos: Long): Boolean {
        if (restarts == 0) return false
        val previous = lastPacketNanos
        if (previous == null || sentAtNanos <= previous || sentAtNanos - previous > MAX_PACKET_GAP_NANOS) {
            stableSinceNanos = sentAtNanos
            stablePackets = 0
        }
        lastPacketNanos = sentAtNanos
        if (stablePackets < MIN_STABLE_PACKETS) stablePackets++
        if (!hasPacketProgress(MIN_STABLE_NANOS, MIN_STABLE_PACKETS)) return false
        restarts = 0
        clearPacketProgress()
        return true
    }

    private fun hasPacketProgress(minimumNanos: Long, minimumPackets: Int): Boolean {
        val last = lastPacketNanos ?: return false
        return stablePackets >= minimumPackets && last - stableSinceNanos >= minimumNanos
    }

    fun clearPacketProgress() {
        lastPacketNanos = null
        stablePackets = 0
    }

    private fun trace(timeout: AacInputTimeout, action: String, log: (String) -> Unit) {
        val span = lastPacketNanos?.let { (it - stableSinceNanos) / 1_000_000L } ?: 0L
        val packets = if (stablePackets == MIN_STABLE_PACKETS) "$stablePackets+" else stablePackets.toString()
        log(
            "AUDIO: AAC 输入等待 stage=${timeout.stage} attempts=${timeout.attempts} " +
                "slotAcquired=${timeout.slotAcquired} elapsedUs=${timeout.elapsedUs} " +
                "stableMs=$span stablePackets=$packets restarts=$restarts action=$action",
        )
    }

    fun <T> encode(
        isCurrent: () -> Boolean,
        restart: () -> Boolean,
        onSupplemental: () -> Unit = {},
        onDecision: (String) -> Unit = {},
        encodeFrame: () -> T,
    ): T {
        try {
            return encodeFrame()
        } catch (timeout: AacInputTimeout) {
            if (!isCurrent()) {
                trace(timeout, "session_changed", onDecision)
                throw timeout
            }
            val supplemental = restarts == 1 && hasPacketProgress(window.nanos, window.packets)
            if (restarts != 0 && !supplemental) {
                trace(timeout, if (restarts == 1) "insufficient_progress" else "limit", onDecision)
                throw timeout
            }
            trace(timeout, if (supplemental) "supplemental" else "restart", onDecision)
            restarts++
            clearPacketProgress()
            if (supplemental) onSupplemental()
            if (!restart() || !isCurrent()) throw timeout
            return try {
                encodeFrame()
            } catch (repeat: AacInputTimeout) {
                trace(repeat, "same_frame_failed", onDecision)
                throw repeat
            }
        }
    }

    private companion object {
        const val MIN_STABLE_NANOS = 15_000_000_000L
        const val MIN_STABLE_PACKETS = 300
        const val MAX_PACKET_GAP_NANOS = 1_000_000_000L
    }
}

/** 只抽出同步 codec 的输入边界，让背压、超时和整帧提交能用真实字节缓冲测试。 */
internal interface AacInputPort {
    fun dequeueInput(timeoutUs: Long): Int

    fun inputBuffer(index: Int): ByteBuffer?

    fun queueInput(index: Int, size: Int, presentationUs: Long)

    /** 必须非阻塞地取现成输出，并遵守同一单调时间截止点。 */
    fun drainOutput(deadlineNanos: Long)
}

internal object AacInputQueue {
    private const val TRY_AGAIN_LATER = -1
    const val MAX_WAIT_NANOS = 100_000_000L
    // GT5 only: age limit for a slot already returned by the codec, never a dequeue budget.
    private const val MAX_ACQUIRED_AGE_NANOS = 300_000_000L
    private const val RECHECK_CUTOFF_NANOS = 150_000_000L
    const val MAX_ATTEMPTS = 10
    const val DEQUEUE_TIMEOUT_US = 10_000L

    data class LateSlot(val elapsedUs: Long, val attempts: Int, val rechecked: Boolean = false)

    /**
     * 暂无输入槽不等于这一帧可丢弃：先释放已完成输出，再限时重试同一 PCM。
     * 仅 GT5＋ID9 提供 lateSlotCurrent。迟到的有效槽仍可在原媒体段内提交一次；
     * 连续空槽刚超时时，可用剩余次数做一次零等待检查。只在迟到且提交成功时返回诊断信息。
     */
    fun submit(
        port: AacInputPort,
        pcm: ByteArray,
        size: Int,
        presentationUs: Long,
        clockNanos: () -> Long = System::nanoTime,
        isInterrupted: () -> Boolean = { Thread.currentThread().isInterrupted },
        lateSlotCurrent: (() -> Boolean)? = null,
    ): LateSlot? {
        if (size <= 0 || size > pcm.size) throw IOException("aac_invalid_pcm_size")
        val started = clockNanos()
        val deadlineNanos = started + MAX_WAIT_NANOS
        fun timeout(stage: String, attempts: Int, slotAcquired: Boolean = false): Nothing =
            throw AacInputTimeout(stage, attempts, slotAcquired, (clockNanos() - started).coerceAtLeast(0L) / 1_000L)
        repeat(MAX_ATTEMPTS) { attempt ->
            if (isInterrupted()) throw InterruptedIOException("aac_input_interrupted")
            val remainingNanos = deadlineNanos - clockNanos()
            if (remainingNanos <= 0) timeout("before_dequeue", attempt)
            val waitUs = minOf(DEQUEUE_TIMEOUT_US, remainingNanos / 1_000L)
            var index = port.dequeueInput(waitUs)
            if (isInterrupted()) throw InterruptedIOException("aac_input_interrupted")
            var elapsed = clockNanos() - started
            var calls = attempt + 1
            // A scheduled-out codec call can return TRY_AGAIN after the deadline even
            // though the next buffer is already available. Never wait or drain here.
            val recheck = index == TRY_AGAIN_LATER && calls in 2 until MAX_ATTEMPTS &&
                elapsed in MAX_WAIT_NANOS..RECHECK_CUTOFF_NANOS && lateSlotCurrent?.invoke() == true
            if (recheck) {
                if (isInterrupted()) throw InterruptedIOException("aac_input_interrupted")
                if (clockNanos() - started > RECHECK_CUTOFF_NANOS) timeout("before_recheck", calls)
                index = port.dequeueInput(0L)
                calls++
                if (isInterrupted()) throw InterruptedIOException("aac_input_interrupted")
                elapsed = clockNanos() - started
                if (index == TRY_AGAIN_LATER) timeout("after_recheck_empty", calls)
                if (index < 0) throw IOException("aac_unexpected_input_status")
            }
            val ageLimit = if (recheck) RECHECK_CUTOFF_NANOS else MAX_ACQUIRED_AGE_NANOS
            val late = elapsed >= MAX_WAIT_NANOS
            if (late && (index < 0 || elapsed > ageLimit || lateSlotCurrent?.invoke() != true)) {
                timeout(if (recheck) "after_recheck_stale" else "after_dequeue", calls, index >= 0)
            }
            if (index >= 0) {
                val buffer = port.inputBuffer(index) ?: throw IOException("aac_input_buffer_missing")
                if (buffer.isReadOnly || buffer.capacity() < size) {
                    throw IOException("aac_input_buffer_too_small_or_read_only")
                }
                buffer.clear()
                buffer.put(pcm, 0, size)
                if (late) {
                    // Looking up or filling the buffer can span cancellation or a change of media epoch.
                    if (isInterrupted()) throw InterruptedIOException("aac_input_interrupted")
                    if (lateSlotCurrent?.invoke() != true || clockNanos() - started > ageLimit) {
                        timeout("before_queue", calls, true)
                    }
                }
                port.queueInput(index, size, presentationUs)
                return if (late) LateSlot(elapsed / 1_000L, calls, recheck) else null
            }
            if (index != TRY_AGAIN_LATER) throw IOException("aac_unexpected_input_status")
            try {
                port.drainOutput(deadlineNanos)
            } catch (_: AacInputTimeout) {
                timeout("drain_output", attempt + 1)
            }
        }
        timeout("attempt_limit", MAX_ATTEMPTS)
    }
}
