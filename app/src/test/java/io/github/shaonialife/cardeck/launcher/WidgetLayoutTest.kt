package io.github.shaonialife.cardeck.launcher

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetLayoutTest {
    @Test fun mondayFirstMonthFitsLeapDaysAndSixWeekMonths() {
        for (year in 2024..2032) for (month in 1..12) {
            val date = LocalDate.of(year, month, 1)
            val cells = monthCells(date)
            assertTrue(cells.size in setOf(28, 35, 42))
            assertEquals(date.dayOfWeek.value - 1, cells.indexOf(1))
            assertEquals((1..date.lengthOfMonth()).toList(), cells.filterNotNull())
        }
    }

    @Test fun noOverlapWithNeighboursOrPagerDots() {
        for ((width, height) in listOf(1920 to 720, 1280 to 480, 800 to 480, 3840 to 720, 480 to 800, 720 to 1440)) {
            val cards = widgetBounds(width, height, 42)
            assertEquals(3, cards.size)
            cards.forEach {
                assertTrue(it.width > 0 && it.height > 0 && it.x >= 0 && it.y >= 0)
                assertTrue(it.x + it.width <= width && it.y + it.height <= height - 42)
            }
            for ((left, right) in cards.zipWithNext()) {
                assertTrue(if (width > height) left.x + left.width < right.x else left.y + left.height < right.y)
            }
        }
    }

    @Test fun unknownConditionsDoNotImplySunshine() {
        assertEquals("", weatherDescription(null))
        assertEquals("", weatherDescription(9))
        assertEquals("雷雨", weatherDescription(95))
        assertEquals("冻雨", weatherDescription(66))
        assertEquals("阵雪", weatherDescription(85))
    }
}
