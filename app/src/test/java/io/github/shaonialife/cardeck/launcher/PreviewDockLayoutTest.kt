package io.github.shaonialife.cardeck.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewDockLayoutTest {
    @Test fun receiverScaleAppliesToRailOnly() {
        val size = PreviewScreen(1160, 540)
        val full = PreviewDockLayout(size, 100)
        assertEquals(126, full.width)
        assertEquals(420, full.dpi)
        assertEquals(PreviewScreen(1034, 540), full.grid)
        val narrow = PreviewDockLayout(size, 50)
        assertEquals(63, narrow.width)
        assertEquals(210, narrow.dpi)
        assertEquals(size.dpi, narrow.grid.dpi)
        val double = PreviewDockLayout(PreviewScreen(2320, 1080), 100)
        assertEquals(252, double.width)
        assertEquals(840, double.dpi)
        assertEquals(PreviewScreen(1160, 540), size)
    }

    @Test fun everyWidthLeavesAllFourColumnsInsideTheOriginalCanvas() {
        for (size in PreviewScreen.choices(720, 320) + PreviewScreen(720, 576)) {
            for (percent in 50..100 step 5) {
                val dock = PreviewDockLayout(size, percent)
                assertEquals(size.height, dock.grid.height)
                assertEquals(size.width, dock.grid.width + dock.width)
                assertTrue(dock.width >= 40)
                val density = size.dpi / 160f
                val cell = (dock.grid.width - (20 * density).toInt()) / 4
                assertTrue(cell >= 80 * density)
                assertTrue(dock.width + cell * 4 <= size.width)
            }
        }
    }

    @Test fun corruptWidthsClampToTheSameLimitsAsDockSettings() {
        val tiny = PreviewScreen(720, 320)
        assertEquals(40, PreviewDockLayout(tiny, -300).width)
        assertEquals(80, PreviewDockLayout(tiny, 400).width)
    }
}
