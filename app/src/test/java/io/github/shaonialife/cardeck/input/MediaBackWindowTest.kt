package io.github.shaonialife.cardeck.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaBackWindowTest {
    @Test fun delayedBackStillBelongsToTheOpenPlayer() {
        val window = MediaBackWindow()
        val back = window.noteInput()
        assertTrue(window.accepts(back, 1_126) { true })
        assertTrue(window.accepts(back, 800) { true })
        assertFalse(window.accepts(back, 2_000) { true })
        assertFalse(window.accepts(null, 1_126) { true })
    }

    @Test fun changingDisplaySessionOrPageInvalidatesDeferredBack() {
        val window = MediaBackWindow()
        val back = window.noteInput()
        assertFalse(window.accepts(back, 1_126) { false })
    }

    @Test fun newerControllerOrTouchInputCancelsDeferredBack() {
        val window = MediaBackWindow()
        val first = window.noteInput()
        val second = window.noteInput()
        assertFalse(window.accepts(first, 1_126) { true })
        assertTrue(window.accepts(second, 1_126) { true })
    }
}
