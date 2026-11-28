package io.github.shaonialife.cardeck.render

import io.github.shaonialife.cardeck.input.CarControllerAction
import io.github.shaonialife.cardeck.input.DockControllerNavigation
import io.github.shaonialife.cardeck.launcher.ProjectedAppRailState
import org.junit.Assert.*
import org.junit.Test

class DashboardTileTest {
    @Test fun landscapeUsesFormerDockSpaceAndExcludesTheMusicCard() {
        val tile = DashboardTile.at(1920, 720, false, 948f, 0f)
        val mapSize = 932 to 688
        assertEquals(0 to 0, tile.mapPoint(16, 16, mapSize))
        assertEquals(931 to 687, tile.mapPoint(947, 703, mapSize))
        assertNull(tile.mapPoint(948, 100, mapSize))
        assertNull(tile.mapPoint(15, 100, mapSize))
        val rail = AppRailFrame(AppRailFrame.Side.LEFT, false, true, false, 1920, 720, 168, 720, 2880, 1080, 7, 1, dashboard = true)
        assertFalse(rail.containsDock(64, 90))
        assertTrue(rail.copy(expanded = true).containsDock(64, 90))
        assertTrue(rail.containsToggle(3, rail.toggleCenterY))
    }

    @Test fun portraitAndSwipingMapCoordinatesMatchTheDrawnTile() {
        val tile = DashboardTile.at(720, 1080, true, 528f, 0f)
        val mapSize = 688 to 512
        assertEquals(0 to 0, tile.mapPoint(16, 16, mapSize))
        assertEquals(687 to 511, tile.mapPoint(703, 527, mapSize))
        assertNull(tile.mapPoint(4, 90, mapSize))
        assertNull(tile.mapPoint(150, 528, mapSize))
        val sliding = DashboardTile.at(720, 1080, true, 528f, .25f)
        assertEquals(180 to 0, sliding.mapPoint(16, 16, mapSize))
    }

    @Test fun failedMapResizeStillTargetsThePreviousPhysicalMapCenter() {
        val tile = DashboardTile.at(1920, 720, false, 948f, 0f)
        val previousFullscreen = 1920 to 720
        val resized = 932 to 688
        val x = 482
        val y = 360
        assertEquals(960 to 360, tile.mapPoint(x, y, previousFullscreen))
        assertEquals(960 to 360, tile.mapPoint(x, y, previousFullscreen, downSize = previousFullscreen))
        assertNull(tile.mapPoint(x, y, resized, downSize = previousFullscreen))
        assertEquals(466 to 344, tile.mapPoint(x, y, resized))
        assertNull(tile.mapPoint(x, y, null))
    }

    @Test fun rotaryCanRevealTheHomeRailAndReturningToCardsCollapsesIt() {
        val home = ProjectedAppRailState.Scene(4, "dashboard-cards")
        val state = ProjectedAppRailState()
        state.select(home)
        val nav = DockControllerNavigation()
        assertEquals(DockControllerNavigation.Route.CONTENT, nav.route(CarControllerAction.LEFT, 100L, !state.expanded))
        assertEquals(DockControllerNavigation.Route.ENTER, nav.route(CarControllerAction.LEFT, 340L, !state.expanded))
        state.expanded = true
        assertFalse(state.select(home))
        assertTrue(state.expanded)
        state.select(ProjectedAppRailState.Scene(4, "music"))
        assertFalse(state.expanded)
        state.expanded = true
        state.select(home)
        assertFalse(state.expanded)
    }
}
