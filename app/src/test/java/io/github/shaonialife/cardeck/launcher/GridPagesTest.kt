package io.github.shaonialife.cardeck.launcher

import io.github.shaonialife.cardeck.render.DashboardTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GridPagesTest {
    @Test fun restoredWidgetsAndDirectAppListHaveDistinctDestinations() {
        assertEquals(GridPages.DASHBOARD, GridPages.destination(true, false, 0, 3))
        assertEquals(GridPages.WIDGETS, GridPages.destination(false, true, 1, 3))
        assertEquals(GridPages.APPS, GridPages.destination(false, false, GridPages.WIDGETS, 3))
        assertEquals(GridPages.APPS, GridPages.destination(false, false, GridPages.DASHBOARD, 3))
        assertEquals(4, GridPages.destination(false, false, 4, 6))
        assertEquals(3, GridPages.destination(false, false, 5, 4))
    }

    @Test fun rotaryCanCrossBothEdgesOfTheDashboardAndReturnFromWidgets() {
        val cards = listOf(10, 30, 50).map { ControllerFocusTraversal.Point(it, 10) }
        val first = ControllerFocusTraversal.move(cards, 0, false)
        val last = ControllerFocusTraversal.move(cards, cards.lastIndex, true)
        assertEquals(GridPages.WIDGETS, GridPages.DASHBOARD + first.pageDelta)
        assertEquals(GridPages.APPS, GridPages.DASHBOARD + last.pageDelta)
        assertEquals(GridPages.DASHBOARD, GridPages.WIDGETS + last.pageDelta)
    }

    @Test fun liveMapMovesWithTheDashboardAndCannotCoverTheAdjacentPage() {
        fun tile(position: Int, offset: Float) =
            DashboardTile.at(1200, 540, false, 600f, GridPages.tileSlide(position, offset))
        val center = tile(GridPages.DASHBOARD, 0f)
        assertEquals(center.left + 300f, tile(GridPages.WIDGETS, .75f).left, .01f)
        assertEquals(center.left - 300f, tile(GridPages.DASHBOARD, .25f).left, .01f)
        assertFalse(tile(GridPages.WIDGETS, 0f).contains(1199, 300))
        assertFalse(tile(GridPages.APPS, 0f).contains(1, 300))
        assertEquals(1f, GridPages.tileSlide(GridPages.APPS + 1, .5f), .01f)
    }
}
