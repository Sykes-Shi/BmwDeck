package io.github.shaonialife.cardeck.audio

import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer

internal class AacInputTimeout : IOException("aac_input_timeout")

/** Bound codec restarts within an interruption, using actual packet progress to authorize a new retry. */
internal class AacTimeoutRecovery {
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

    fun <T> encode(
        isCurrent: () -> Boolean,
        restart: () -> Boolean,
        onSupplemental: () -> Unit = {},
        encodeFrame: () -> T,
    ): T {
        try {
            return encodeFrame()
        } catch (timeout: AacInputTimeout) {
            if (!isCurrent()) throw timeout
            val supplemental = restarts == 1 && hasPacketProgress(SUPPLEMENTAL_NANOS, SUPPLEMENTAL_PACKETS)
            if (restarts != 0 && !supplemental) throw timeout
            restarts++
            clearPacketProgress()
            if (supplemental) onSupplemental()
            if (!restart() || !isCurrent()) throw timeout
            return encodeFrame()
        }
    }

    private companion object {
        const val MIN_STABLE_NANOS = 15_000_000_000L
        const val MIN_STABLE_PACKETS = 300
        const val SUPPLEMENTAL_NANOS = 5_000_000_000L
        const val SUPPLEMENTAL_PACKETS = 200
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
    const val MAX_ATTEMPTS = 10
    const val DEQUEUE_TIMEOUT_US = 10_000L

    /**
     * 暂无输入槽不等于这一帧可丢弃：先释放已完成输出，再限时重试同一 PCM。
     * 超出预算明确终止本轮音频，不让 RTP 继续却悄悄缩短音频采样时间线。
     */
    fun submit(
        port: AacInputPort,
        pcm: ByteArray,
        size: Int,
        presentationUs: Long,
        clockNanos: () -> Long = System::nanoTime,
        isInterrupted: () -> Boolean = { Thread.currentThread().isInterrupted },
    ) {
        if (size <= 0 || size > pcm.size) throw IOException("aac_invalid_pcm_size")
        val deadlineNanos = clockNanos() + MAX_WAIT_NANOS
        repeat(MAX_ATTEMPTS) {
            if (isInterrupted()) throw InterruptedIOException("aac_input_interrupted")
            val remainingNanos = deadlineNanos - clockNanos()
            if (remainingNanos <= 0) throw AacInputTimeout()
            val waitUs = minOf(DEQUEUE_TIMEOUT_US, remainingNanos / 1_000L)
            val index = port.dequeueInput(waitUs)
            if (isInterrupted()) throw InterruptedIOException("aac_input_interrupted")
            if (deadlineNanos - clockNanos() <= 0) throw AacInputTimeout()
            if (index >= 0) {
                val buffer = port.inputBuffer(index) ?: throw IOException("aac_input_buffer_missing")
                if (buffer.isReadOnly || buffer.capacity() < size) {
                    throw IOException("aac_input_buffer_too_small_or_read_only")
                }
                buffer.clear()
                buffer.put(pcm, 0, size)
                port.queueInput(index, size, presentationUs)
                return
            }
            if (index != TRY_AGAIN_LATER) throw IOException("aac_unexpected_input_status")
            port.drainOutput(deadlineNanos)
        }
        throw AacInputTimeout()
    }
}
