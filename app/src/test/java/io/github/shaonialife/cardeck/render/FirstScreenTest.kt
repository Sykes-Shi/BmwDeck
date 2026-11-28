package io.github.shaonialife.cardeck.render

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstScreenTest {
    @Test fun dashboardWaitsForAFreshFrameFromTheDrawnGridDisplay() {
        val grid = GridFrameFence(hi = true, previousFrame = 4)
        assertFalse(canPresentFirstScreen(true, false, true, 5, null))
        assertFalse(canPresentFirstScreen(true, false, false, 9, grid))
        assertFalse(canPresentFirstScreen(true, false, true, 4, grid))
        assertTrue(canPresentFirstScreen(true, false, true, 5, grid))
    }

    @Test fun directlyOpenedMapOrAppMustHaveItsOwnTexture() {
        assertFalse(canPresentFirstScreen(false, true, false, 0, null))
        assertTrue(canPresentFirstScreen(true, true, false, 1, null))
    }
}
