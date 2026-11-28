package io.github.shaonialife.cardeck.launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicAppConfirmReleaseTest {
    private val guard = MusicAppConfirmRelease()

    @Test fun firstQuickOrphanOnSameAnchorOpensOnlyOnce() {
        guard.focus(1_000, 3)
        assertTrue(guard.release(1_050, 1_070, 1_085, 3, false, 500))
        assertFalse(guard.release(1_050, 1_070, 1_100, 3, false, 500))
    }

    @Test fun completePressOnCloseCannotOpenChooserAgain() {
        guard.down(1_010)
        guard.focus(1_010, 5)
        assertFalse(guard.release(1_010, 1_035, 1_040, 5, false, 500))
    }

    @Test fun staleCanceledOrReplacedPresentationCannotOpenChooser() {
        guard.focus(1_200, 5)
        assertFalse(guard.release(1_100, 1_215, 1_220, 5, false, 500))
        assertFalse(guard.release(1_220, 1_235, 1_240, 5, true, 500))
        assertFalse(guard.release(1_250, 1_265, 1_270, 6, false, 500))
        assertFalse(guard.release(1_300, 1_350, 2_100, 5, false, 500))
        guard.blur()
        assertFalse(guard.release(2_150, 2_170, 2_175, 5, false, 500))
    }
}
