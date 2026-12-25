package io.github.shaonialife.cardeck.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class WidgetWeatherTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val now = Instant.parse("2026-12-13T07:00:00Z").toEpochMilli()
    private val sample = WidgetWeatherState("南通", 9, 8, 10, 51, now)

    @Test fun cityNamesMatchShortChineseNamesWithoutDamagingShortOrInternationalInput() {
        assertEquals("南通", weatherSearchTerm("  南通市 "))
        assertEquals("上海", weatherSearchTerm("上海市"))
        assertEquals("南通", weatherSearchTerm("南通"))
        assertEquals("沙县", weatherSearchTerm("沙县"))
        assertEquals("New York", weatherSearchTerm("New York "))
        assertEquals("", weatherSearchTerm("  "))
    }

    @Test fun noConfiguredCityAndNoObservationAreDistinctFromZeroDegrees() {
        assertEquals("请在手机选城市", WidgetWeatherState().forDisplay(now, shanghai).status)
        assertNull(WidgetWeatherState("南通").forDisplay(now, shanghai).temp)
        assertEquals(0, sample.copy(temp = 0, low = -5).forDisplay(now, shanghai).temp)
    }

    @Test fun offlineObservationsHaveAVisibleAgeLimit() {
        assertEquals(sample, sample.forDisplay(now + 5 * 60_000, shanghai))
        assertEquals("缓存", sample.forDisplay(now + 30 * 60_000, shanghai).status)
        assertNull(sample.forDisplay(now + 181 * 60_000, shanghai).temp)
        assertNull(sample.forDisplay(now - 6 * 60_000, shanghai).temp)
    }

    @Test fun newDayClearsYesterdaysRangeUsingTheChosenCityTimeZone() {
        val late = sample.copy(updatedAt = Instant.parse("2026-12-13T15:45:00Z").toEpochMilli())
        val nextDay = Instant.parse("2026-12-13T16:00:00Z").toEpochMilli()
        assertNull(late.forDisplay(nextDay, shanghai).high)
        assertEquals(late, late.forDisplay(nextDay, ZoneId.of("UTC")))
    }
}
