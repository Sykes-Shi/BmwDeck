package io.github.shaonialife.cardeck.bt

import java.io.Closeable

/** Owns one listener generation; opening a socket never holds the lifecycle lock. */
internal class BluetoothListenerOwner<S : Closeable> {
    internal class Run<S> internal constructor(
        val id: Long,
        val targetAddress: String?,
        val recoveryEnabled: Boolean,
    ) {
        internal var socket: S? = null
        internal var recoveryUsed = false

        fun matches(address: String?): Boolean =
            targetAddress != null && address != null && targetAddress.equals(address, ignoreCase = true)
    }

    enum class Recovery { REOPENED, DISABLED, TARGET_CHANGED, EXHAUSTED, STALE }

    private val lock = Any()
    private var nextId = 0L
    private var current: Run<S>? = null

    val isActive: Boolean get() = synchronized(lock) { current != null }
    val isRunning: Boolean get() = synchronized(lock) { current?.socket != null }

    fun start(targetAddress: String?, recoveryEnabled: Boolean, open: () -> S): Run<S>? {
        val run = synchronized(lock) {
            if (current != null) return null
            Run<S>(++nextId, targetAddress, recoveryEnabled).also { current = it }
        }
        val opened = try {
            open()
        } catch (error: Exception) {
            finish(run)
            throw error
        }
        val installed = synchronized(lock) {
            if (current !== run) false else {
                run.socket = opened
                true
            }
        }
        if (!installed) close(opened)
        return run.takeIf { installed }
    }

    fun isCurrent(run: Run<S>): Boolean = synchronized(lock) { current === run }

    fun socket(run: Run<S>): S? = synchronized(lock) { if (current === run) run.socket else null }

    /** Consumes the one retry before opening; failure, stop and a changed target cannot reset it. */
    fun recover(run: Run<S>, currentTarget: () -> String?, open: () -> S): Recovery {
        val selectedAtFailure = currentTarget()
        val failedAndRefusal = synchronized(lock) {
            if (current !== run) return Recovery.STALE
            val failed = run.socket
            run.socket = null
            val refusal = when {
                !run.recoveryEnabled -> Recovery.DISABLED
                !run.matches(selectedAtFailure) -> Recovery.TARGET_CHANGED
                run.recoveryUsed -> Recovery.EXHAUSTED
                else -> null
            }.also { reason ->
                if (reason == null) run.recoveryUsed = true else current = null
            }
            failed to refusal
        }
        close(failedAndRefusal.first)
        val refusal = failedAndRefusal.second
        if (refusal != null) return refusal
        // Stop or a target change may have arrived while closing the failed listener.
        val selectedBeforeOpen = currentTarget()
        val beforeOpen = synchronized(lock) {
            when {
                current !== run -> Recovery.STALE
                !run.matches(selectedBeforeOpen) -> {
                    current = null
                    Recovery.TARGET_CHANGED
                }
                else -> null
            }
        }
        if (beforeOpen != null) return beforeOpen
        val reopened = try {
            open()
        } catch (error: Exception) {
            finish(run)
            throw error
        }
        val selectedAfterOpen = try {
            currentTarget()
        } catch (error: Exception) {
            close(reopened)
            finish(run)
            throw error
        }
        val result = synchronized(lock) {
            when {
                current !== run -> Recovery.STALE
                !run.matches(selectedAfterOpen) -> {
                    current = null
                    Recovery.TARGET_CHANGED
                }
                else -> {
                    run.socket = reopened
                    Recovery.REOPENED
                }
            }
        }
        if (result != Recovery.REOPENED) close(reopened)
        return result
    }

    /** A late old accept loop can only release its own generation. */
    fun finish(run: Run<S>) {
        val socket = synchronized(lock) {
            if (current !== run) return
            current = null
            run.socket.also { run.socket = null }
        }
        close(socket)
    }

    fun stop() {
        val socket = synchronized(lock) {
            val run = current
            current = null
            run?.socket.also { run?.socket = null }
        }
        close(socket)
    }

    private fun close(socket: S?) {
        if (socket != null) runCatching { socket.close() }
    }
}
