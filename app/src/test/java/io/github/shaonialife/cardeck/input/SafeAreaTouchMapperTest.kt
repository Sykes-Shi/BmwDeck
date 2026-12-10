package io.github.shaonialife.cardeck.input

import io.github.shaonialife.cardeck.input.TouchReports.Contact
import io.github.shaonialife.cardeck.render.ProjectionArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafeAreaTouchMapperTest {
    private val area = ProjectionArea(4, 6, 1910, 834)
    private val mapper = SafeAreaTouchMapper(area, 1920, 960, 1920, 960)

    @Test
    fun mapsTouchesAtBothVisibleEdges() {
        assertEquals(0 to 0, mapper.map(Contact(0, 4, 6, true)))
        assertEquals(1909 to 833, mapper.map(Contact(1, 1913, 839, true)))
    }

    @Test
    fun blocksGesturesBeginningInTheClimateBarUntilRelease() {
        assertNull(mapper.map(Contact(0, 80, 900, true)))
        assertNull(mapper.map(Contact(0, 80, 811, true)))
        assertNull(mapper.map(Contact(0, 80, 811, false)))
        assertEquals(76 to 805, mapper.map(Contact(0, 80, 811, true)))
    }

    @Test
    fun preservesTheReleaseOfADragThatLeavesTheArea() {
        assertEquals(76 to 805, mapper.map(Contact(0, 80, 811, true)))
        assertEquals(76 to 833, mapper.map(Contact(0, 80, 890, true)))
        assertEquals(76 to 833, mapper.map(Contact(0, 0, 0, false)))
        assertNull(mapper.map(Contact(0, 0, 0, false)))
    }

    @Test
    fun scalesBeforeMappingIntoTheLocalArea() {
        val scaled = area.scaledTo(1920, 960, 2400, 1200)!!
        val zoomed = SafeAreaTouchMapper(scaled, 1920, 960, 2400, 1200)
        assertEquals(95 to 742, zoomed.map(Contact(0, 80, 600, true)))
    }
}
