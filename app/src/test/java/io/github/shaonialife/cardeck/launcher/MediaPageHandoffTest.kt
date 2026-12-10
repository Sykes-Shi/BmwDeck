package io.github.shaonialife.cardeck.launcher

import io.github.shaonialife.cardeck.launcher.MediaPageHandoff.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaPageHandoffTest {
    @Test fun shellAcceptanceOrFramesFromThePreviousWindowCannotSelectMedia() {
        val handoff = MediaPageHandoff(startedAt = 100)
        assertEquals(Action.WAIT, handoff.advance(200, 14, false))
        handoff.onWindowDrawn(14)
        assertEquals(Action.WAIT, handoff.advance(300, 14, false))
        assertEquals(Action.SELECT, handoff.advance(400, 15, false))
        assertEquals(Action.WAIT, handoff.advance(500, 16, false))
        assertEquals(Action.REQUEST_KEYFRAME, handoff.advance(550, 16, true))
        assertEquals(Action.DONE, handoff.advance(600, 16, true))
    }

    @Test fun missingWindowOrComposedOutputReturnsToDashboardAndIgnoresLateFrames() {
        val unopened = MediaPageHandoff(1_000)
        assertEquals(Action.RETURN_HOME, unopened.advance(6_000, 10, false))
        unopened.onWindowDrawn(10)
        assertEquals(Action.DONE, unopened.advance(6_050, 11, true))

        val unseen = MediaPageHandoff(1_000)
        unseen.onWindowDrawn(2)
        assertEquals(Action.SELECT, unseen.advance(1_500, 3, false))
        assertEquals(Action.RETURN_HOME, unseen.advance(3_500, 4, false))
    }
}
