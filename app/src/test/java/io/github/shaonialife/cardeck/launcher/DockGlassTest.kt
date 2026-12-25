package io.github.shaonialife.cardeck.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DockGlassTest {
    @Test fun leftStripStartsAtTheFullWallpaperOriginAndReadsAcrossTheSeam() {
        val glass = DockGlass.style(126, 540, false, true, 20, 40)
        assertEquals(16f, glass.blurPx, .001f)
        val sample = requireNotNull(glass.sample(126, 540, 1160, 540, false))
        assertEquals(DockGlass.Sample(174, 540, 0, 0), sample)
    }

    @Test fun bottomBarPreservesEveryRowOfTheOriginalWallpaper() {
        for (thickness in listOf(40, 63, 112, 126, 252)) {
            for (blur in listOf(1, 40, 100)) {
                val bar = DockGlass.style(1080, thickness, true, false, 20, blur)
                val area = requireNotNull(bar.sample(1080, thickness, 1080, 1920, true))
                assertEquals(1080, area.width)
                assertTrue(area.height in (thickness + 1)..(2 * thickness))
                assertEquals(1920, area.srcY + area.height)
                for (y in 0 until thickness) assertEquals(1920 - thickness + y, area.srcY + y - area.dstY)
            }
        }
    }

    @Test fun tintIsIndependentOfBlurAndCanBeTurnedOff() {
        for (day in listOf(false, true)) {
            var last = -1
            for (value in 0..100) {
                val glass = DockGlass.style(112, 480, false, day, value, 0)
                assertNull(glass.sample(112, 480, 1280, 480, false))
                assertTrue(glass.middleAlpha in last..glass.edgeAlpha)
                assertTrue(glass.edgeAlpha in 0..255)
                if (value == 0 || value == 100) {
                    assertEquals(value * 255 / 100, glass.middleAlpha)
                    assertEquals(glass.middleAlpha, glass.edgeAlpha)
                }
                if (value == 20) {
                    assertTrue(glass.middleAlpha in 75..125)
                    assertTrue(glass.edgeAlpha in 145..190)
                }
                last = glass.middleAlpha
            }
        }
    }

    @Test fun roundCornersAndClearMarginsScaleWithWidthAndRotation() {
        for (t in listOf(40, 54, 63, 108, 112, 126, 224, 252, 504)) {
            val side = DockGlass.style(t, 2160, false, true, 20, 40)
            val bar = DockGlass.style(2160, t, true, false, 20, 40)
            assertEquals(side.insetX, bar.insetY, 0f)
            assertEquals(side.insetY, bar.insetX, 0f)
            assertEquals(side.radius, bar.radius, 0f)
            assertTrue(side.insetX > side.stroke && side.insetY > side.stroke)
            assertTrue(side.radius > side.insetX && 2 * (side.radius + side.insetX) < t)
            assertTrue(requireNotNull(side.sample(t, 2160, 3840, 2160, false)).width <= 2 * t)
        }
    }

    @Test fun clampsMissingOrMismatchedStreamAndOutOfRangeSettings() {
        val glass = DockGlass.style(126, 540, false, false, -30, 145)
        assertEquals(0, glass.edgeAlpha)
        assertEquals(40f, glass.blurPx, .001f)
        assertNull(glass.sample(0, 540, 1160, 540, false))
        assertNull(glass.sample(126, 540, 110, 540, false))
        assertNull(glass.sample(126, 540, 1160, 510, false))
        assertEquals(150, requireNotNull(glass.sample(126, 540, 150, 540, false)).width)
        assertEquals(0, requireNotNull(glass.sample(540, 126, 540, 150, true)).srcY)
    }

    @Test fun gridReservesTheDockOnceEvenWhenCreatedOnTheFullDashboard() {
        assertEquals(1716, appGridSpan(1910, 1716, 1f))
        assertEquals(1716, appGridSpan(1716, 1716, 1f))
        assertEquals(1172, appGridSpan(1280, 1172, 1f))
        assertEquals(852, appGridSpan(960, 852, 1f))
        assertEquals(852, appGridSpan(852, 852, 1f))
        assertEquals(540, appGridSpan(540, 540, 1f))
    }

    @Test fun gridAccountsForSupersamplingAndZeroSizeDuringDisplayRecreation() {
        assertEquals(2574, appGridSpan(2865, 1716, 1.5f))
        assertEquals(2573, appGridSpan(2573, 1716, 1.5f))
        assertEquals(0, appGridSpan(0, 1716, 1f))
        assertEquals(1716, appGridSpan(1716, 0, 1f))
    }
}
