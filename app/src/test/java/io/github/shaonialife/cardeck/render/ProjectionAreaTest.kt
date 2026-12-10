package io.github.shaonialife.cardeck.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProjectionAreaTest {
    private val safeArea = mapOf(
        "originXPixels" to 4L,
        "originYPixels" to 6L,
        "widthPixels" to 1910L,
        "heightPixels" to 834L,
        "drawUIOutsideSafeArea" to false,
    )
    private val activeView = mapOf(
        "originXPixels" to 0L,
        "originYPixels" to 6L,
        "widthPixels" to 1920L,
        "heightPixels" to 834L,
        "safeArea" to safeArea,
    )
    private val display = mapOf(
        "widthPixels" to 1920L,
        "heightPixels" to 960L,
        "initialViewArea" to 0L,
        "viewAreas" to listOf(activeView),
    )

    @Test
    fun usesTheDeclaredSafeAreaWithinTheFullId9Frame() {
        val area = ProjectionArea.fromDisplay(display)!!
        assertEquals(ProjectionArea(4, 6, 1910, 834), area)
        assertEquals(120, area.glBottom(960))
        assertEquals(area, area.scaledTo(1920, 960, 1920, 960))
    }

    @Test
    fun scalesBothEdgesInwardWhenTheyFallBetweenPixels() {
        val area = ProjectionArea.fromDisplay(display)!!
        assertEquals(ProjectionArea(5, 8, 2387, 1042), area.scaledTo(1920, 960, 2400, 1200))
    }

    @Test
    fun selectsTheInitialView() {
        val alternateView = activeView + ("safeArea" to (safeArea + ("originXPixels" to 8L)))
        val withAlternateView = display + ("initialViewArea" to 1L) + ("viewAreas" to listOf(activeView, alternateView))
        assertEquals(ProjectionArea(8, 6, 1910, 834), ProjectionArea.fromDisplay(withAlternateView))
        assertNull(ProjectionArea.fromDisplay(withAlternateView + ("initialViewArea" to 2L)))
    }

    @Test
    fun fallsBackIfTheDisplayDoesNotRestrictDrawing() {
        val unrestricted = activeView + ("safeArea" to (safeArea + ("drawUIOutsideSafeArea" to true)))
        assertNull(ProjectionArea.fromDisplay(display + ("viewAreas" to listOf(unrestricted))))
        assertNull(ProjectionArea.fromDisplay(display - "viewAreas"))
    }

    @Test
    fun fallsBackForSafeAreasOutsideEitherTheViewOrTheFrame() {
        val outsideView = activeView + ("safeArea" to (safeArea + ("originYPixels" to 7L)))
        val outsideFrame = activeView + ("safeArea" to (safeArea + ("originXPixels" to Int.MAX_VALUE.toLong())))
        assertNull(ProjectionArea.fromDisplay(display + ("viewAreas" to listOf(outsideView))))
        assertNull(ProjectionArea.fromDisplay(display + ("viewAreas" to listOf(outsideFrame))))
    }
}
