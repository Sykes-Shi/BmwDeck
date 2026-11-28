package io.github.shaonialife.cardeck.launcher

/** A focus-mode transition may consume CENTER-down. Only the reversible chooser may use its orphan release. */
internal class MusicAppConfirmRelease {
    private var focusedSince = Long.MAX_VALUE
    private var presentation = -1L
    private var handledThrough = Long.MIN_VALUE

    fun focus(now: Long, revision: Long) {
        focusedSince = now
        presentation = revision
    }

    fun blur() {
        focusedSince = Long.MAX_VALUE
    }

    fun down(downTime: Long) {
        handledThrough = maxOf(handledThrough, downTime)
    }

    fun release(downTime: Long, eventTime: Long, now: Long, revision: Long, canceled: Boolean, tapLimitMs: Long): Boolean {
        val unseen = downTime > handledThrough
        handledThrough = maxOf(handledThrough, downTime)
        return unseen && !canceled && revision == presentation && downTime >= focusedSince &&
            eventTime in downTime..now && now - downTime < tapLimitMs
    }
}
