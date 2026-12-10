package io.github.shaonialife.cardeck.launcher

/** The startActivity reply, the first Android draw, and a frame on the encoder surface are distinct. */
internal class MediaPageHandoff(startedAt: Long) {
    enum class Action { WAIT, SELECT, REQUEST_KEYFRAME, RETURN_HOME, DONE }

    var baseFrame: Int? = null
        private set
    private var selected = false
    private var finished = false
    private var since = startedAt

    fun onWindowDrawn(nativeFrame: Int): Boolean {
        if (baseFrame != null || finished) return false
        baseFrame = nativeFrame
        return true
    }

    fun advance(now: Long, nativeFrame: Int, presented: Boolean): Action {
        if (finished) return Action.DONE
        if (selected && presented) {
            finished = true
            return Action.REQUEST_KEYFRAME
        }
        val firstWindowFrame = baseFrame
        if (!selected && firstWindowFrame != null && nativeFrame > firstWindowFrame) {
            selected = true
            since = now
            return Action.SELECT
        }
        if (now - since >= if (selected) 2_000L else 5_000L) {
            finished = true
            return Action.RETURN_HOME
        }
        return Action.WAIT
    }
}
