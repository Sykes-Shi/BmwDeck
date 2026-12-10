package io.github.shaonialife.cardeck.net

import java.util.concurrent.atomic.AtomicReference

/** One client owns the startup state; IDC23 can also reset before the main-screen SETUP. */
internal class ProjectionDesktopStartup(private val watchBeforeRecord: Boolean = false) {
    private enum class Phase { BEFORE_RECORD, STARTING, RESET, ATTACH_FINISHED }

    private val phase = AtomicReference(Phase.BEFORE_RECORD)
    private val skipped = AtomicReference<String?>()

    val wasReset: Boolean get() = phase.get() == Phase.RESET
    val firstSkippedStage: String? get() = skipped.get()

    /** Called on the pairing or GL thread. Never wait for the thread that owns desktop attachment. */
    fun canContinueAt(stage: String): Boolean {
        if (!wasReset) return true
        skipped.compareAndSet(null, stage)
        return false
    }

    fun beginRecord() {
        phase.compareAndSet(Phase.BEFORE_RECORD, Phase.STARTING)
    }

    fun onEventReaderExit(reason: String, locallyClosed: Boolean) {
        if (!locallyClosed && reason == "connection_reset") {
            if (watchBeforeRecord) phase.compareAndSet(Phase.BEFORE_RECORD, Phase.RESET)
            phase.compareAndSet(Phase.STARTING, Phase.RESET)
        }
    }

    /** Completes the startup window only if a remote reset has not already ended it. */
    fun finishAttach(): Boolean = phase.compareAndSet(Phase.STARTING, Phase.ATTACH_FINISHED)
}
