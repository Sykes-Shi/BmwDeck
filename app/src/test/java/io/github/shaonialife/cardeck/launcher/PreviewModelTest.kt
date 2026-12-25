package io.github.shaonialife.cardeck.launcher

import org.junit.Assert.*
import org.junit.Test

class PreviewModelTest {
    private val base = PreviewDraft(.5f, AppearanceMode.VEHICLE, false)

    @Test fun prefersRealLandscapeDimensionsAndSkipsDuplicatePresets() {
        val choices = PreviewScreen.choices(1920, 720)
        assertEquals(PreviewScreen(1920, 720), choices.first())
        assertEquals(1, choices.count { it == choices.first() })
        assertEquals(PreviewScreen(1440, 540), PreviewScreen.choices(1440, 540).first())
    }

    @Test fun invalidOrPortraitResolutionDoesNotCreateOversizedLayout() {
        val fallback = PreviewScreen.choices(null, null)
        for ((w, h) in listOf(480 to 1280, 0 to 0, 99999 to 480, 4096 to 2160, 4096 to 320)) {
            assertEquals(fallback, PreviewScreen.choices(w, h))
        }
        assertEquals(PreviewScreen(1280, 480), fallback.first())
    }

    @Test fun visualCanvasFitsOuterWindowWithoutStretchOrCrop() {
        for (size in PreviewScreen.choices(1440, 540)) {
            for ((w, h) in listOf(2000 to 640, 800 to 400, 1440 to 250, 540 to 700)) {
                val scale = size.scaleTo(w, h)
                assertTrue(size.width * scale <= w + .01f)
                assertTrue(size.height * scale <= h + .01f)
                assertTrue(scale > 0f)
                assertTrue(size.dpi in 160..640)
            }
        }
    }

    @Test fun splitMatchesActualDashboardAndClampsAtCarLimits() {
        val usable = 1280f - 32f - 24f
        assertEquals(.2f, previewFraction(.5f, -5000f, usable), .0001f)
        assertEquals(.8f, previewFraction(.5f, 5000f, usable), .0001f)
        for (steps in -30..30) {
            val fraction = previewFraction(.5f, steps * usable / 100, usable)
            val panel = VirtualLauncher.dashSplitGeom(1280, fraction)
            assertEquals(fraction, panel.fraction, .0001f)
            assertEquals((usable * fraction).toInt(), panel.tileLen)
            assertTrue(panel.otherStart < 1280)
        }
    }

    @Test fun invalidDragLeavesStagedSettingsUntouched() {
        for (bad in listOf(0f, Float.NaN, Float.POSITIVE_INFINITY)) assertEquals(.5f, previewFraction(.5f, 90f, bad), .0001f)
        assertEquals(.5f, previewFraction(.5f, Float.NaN, 1040f), .0001f)
    }

    @Test fun untouchedPreferencesAndIdenticalUpdatesDoNotConflict() {
        val layoutOnly = base.copy(fraction = .45f)
        val changedTheme = base.copy(mode = AppearanceMode.DAY, digital = true)
        assertFalse(layoutOnly.conflict(base, changedTheme))
        assertFalse(layoutOnly.conflict(base, layoutOnly))
        assertTrue(layoutOnly.conflict(base, base.copy(fraction = .67f)))
        assertTrue(changedTheme.conflict(base, base.copy(mode = AppearanceMode.NIGHT)))
    }
}
