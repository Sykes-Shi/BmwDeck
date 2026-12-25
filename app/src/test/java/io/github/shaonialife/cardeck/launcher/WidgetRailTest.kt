package io.github.shaonialife.cardeck.launcher

import io.github.shaonialife.cardeck.render.AppRailFrame
import org.junit.Assert.*
import org.junit.Test

class WidgetRailTest {
    private val rail = ProjectedAppRailState()
    private fun page(dashboard: Boolean, widgets: Boolean, fullscreen: Boolean = false) =
        GridPages.railKey(dashboard, widgets, fullscreen)?.let { ProjectedAppRailState.Scene(8, it) }

    @Test fun openingClockPageNeverCarriesOverTheDashboardDrawer() {
        rail.select(page(true, false))
        val old = rail.generation
        rail.expanded = true
        assertTrue(rail.select(page(false, true)))
        assertFalse(rail.expanded)
        assertNotEquals(old, rail.generation)
        assertTrue(GridPages.isCardPage(rail.scene?.key))
        assertNotEquals(GridPages.DASHBOARD_RAIL, rail.scene?.key)
    }

    @Test fun samePageRefreshPreservesOpenDrawerAndSwipeBackCollapsesIt() {
        rail.select(page(false, true))
        rail.expanded = true
        assertFalse(rail.select(page(false, true)))
        assertTrue(rail.expanded)
        assertTrue(rail.select(page(true, false)))
        assertFalse(rail.expanded)
    }

    @Test fun appsAndFullscreenMapsDoNotInheritWidgetDrawer() {
        assertNull(page(false, false))
        assertNull(page(false, true, true))
        assertNull(page(true, false, true))
        assertFalse(GridPages.isCardPage("music"))
        assertFalse(GridPages.isCardPage(null))
    }

    @Test fun drawerNeverCropsTheClockOrCalendarAndClosingRestoresTheFullWidth() {
        for (scale in 1..3) {
            val w = 1280 * scale
            val h = 480 * scale
            val dock = 108 * scale
            val dots = 18 * scale
            val before = widgetBounds(w, h, dots)
            val open = widgetBounds(w, h, dots, leftInset = dock)
            assertTrue(open.first().x >= dock)
            assertTrue(open.last().x + open.last().width < w)
            assertTrue(open.zipWithNext().all { (a, b) -> a.x + a.width < b.x })
            assertTrue(before.first().x < open.first().x)
            assertEquals(before, widgetBounds(w, h, dots, 0, 0))
        }
    }

    @Test fun expandedBottomDrawerLeavesThreeVisibleCards() {
        val open = widgetBounds(720, 1280, 42, bottomInset = 130)
        assertEquals(3, open.size)
        assertTrue(open.zipWithNext().all { (a, b) -> a.y + a.height < b.y })
        assertTrue(open.last().y + open.last().height < 1280 - 130)
    }

    @Test fun noInvisibleDockOnEitherScreenShape() {
        for (side in listOf(AppRailFrame.Side.LEFT, AppRailFrame.Side.BOTTOM)) {
            val wide = side == AppRailFrame.Side.LEFT
            val w = if (wide) 1920 else 720
            val h = if (wide) 720 else 1280
            val frame = AppRailFrame(side, false, true, false, w, h, if (wide) 168 else w,
                if (wide) h else 130, w * 2, h * 2, 8, 2, widgets = true)
            assertTrue(frame.grid)
            assertFalse(frame.dashboard)
            assertFalse(frame.containsDock(10, h - 1))
            assertTrue(frame.containsToggle(frame.toggleCenterX, frame.toggleCenterY))
            assertTrue(frame.copy(expanded = true).containsDock(10, h - 1))
            assertEquals(w, frame.contentWidth)
            assertEquals(h, frame.contentHeight)
        }
    }
}
