package io.github.shaonialife.cardeck.iap2

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleLocationObservationTest {
    private val noon = Instant.parse("2026-11-28T12:00:00Z").toEpochMilli()
    private var now = 0L
    private var wall = noon
    private val observation = VehicleLocationObservation({ now }, { wall + now })

    private fun sentence(body: String): String {
        val checksum = body.fold(0) { value, c -> value xor c.code }
        return "$" + body + "*" + "%02X".format(checksum)
    }

    private fun rmc(time: String, status: String = "A", day: String = "281126"): String =
        sentence("GNRMC,$time,$status,1200.000,N,03400.000,E,,,$day,,,A")

    private fun report(text: String) = Iap2Csm.Frame(
        VehicleLocationObservation.LOCATION_REPORT, Iap2Csm.string(0, text),
    )

    private fun identify(vararg ids: Int) = Iap2Csm.Frame(
        Iap2MessageIds.IDENTIFICATION_INFORMATION, Iap2Csm.u16List(6, ids),
    )

    @Test fun capabilityAloneNeverBecomesARealFix() {
        assertEquals("等待车机上报", observation.summary())
        observation.observe(identify(0x1234))
        assertTrue(observation.summary().contains("未声明"))
        observation.observe(identify(VehicleLocationObservation.LOCATION_REPORT))
        assertTrue(observation.summary().contains("已声明"))
        observation.observe(Iap2Csm.Frame(0x1234, report(rmc("120000")).body))
        assertFalse(observation.summary().contains("收到"))
    }

    @Test fun functioningFeedWithFragmentedFrameAndTimingSummary() {
        val frame = Iap2Csm.encode(VehicleLocationObservation.LOCATION_REPORT, report(rmc("120000")).body)
        val parser = Iap2Csm.Parser()
        assertTrue(parser.offer(frame.copyOfRange(0, 12)).isEmpty())
        now = 500
        parser.offer(frame.copyOfRange(12, frame.size)).forEach(observation::observe)
        now = 1500
        observation.observe(report(rmc("120001")))
        val result = observation.summary()
        for (needle in listOf("新鲜", "收到 2 条", "首个有效定位 500ms", "更新间隔 1.0s")) {
            assertTrue(result, result.contains(needle))
        }
        for (needle in listOf("GNRMC", "1200.000", "03400.000", "281126")) {
            assertFalse(result, result.contains(needle))
            assertFalse(observation.finish().contains(needle))
        }
    }

    @Test fun sourceTimeAndConnectionGapsExpireEvenWhenSameFixRepeats() {
        observation.observe(report(rmc("115951")))
        now = 1500
        assertTrue(observation.summary().contains("过期"))
        observation.observe(report(rmc("120001")))
        now = 9200
        observation.observe(report(rmc("120001")))
        now = 12000
        assertTrue(observation.summary().contains("过期"))
        observation.observe(report(rmc("120012")))
        assertTrue(observation.summary().contains("新鲜"))
    }

    @Test fun staleFutureBadChecksumAndNoFixDoNotCountAsValid() {
        observation.observe(report(rmc("120015")))
        assertTrue(observation.summary().contains("时钟"))
        observation.observe(report(rmc("120000", day = "271126")))
        assertTrue(observation.summary().contains("过期"))
        observation.observe(report(rmc("120000", status = "V")))
        assertTrue(observation.summary().contains("暂无有效定位"))
        val onlyUnknown = VehicleLocationObservation({ now }, { wall })
        onlyUnknown.observe(report(rmc("120000").dropLast(2) + "ZZ"))
        assertTrue(onlyUnknown.summary().contains("未确认"))
        onlyUnknown.observe(report(sentence("PTEST,local-only")))
        assertTrue(onlyUnknown.summary().contains("未确认"))
        assertFalse(observation.summary().contains("首个"))
    }

    @Test fun ggaAtMidnightUsesNearestUtcDayAndChecksQuality() {
        wall = Instant.parse("2026-11-29T00:00:01Z").toEpochMilli()
        observation.observe(report(sentence("GPGGA,235959,1200.000,N,03400.000,E,1,8,0.8,0,M,0,M,,")))
        assertTrue(observation.summary().contains("新鲜"))
        observation.observe(report(sentence("GPGGA,000001,1200.000,N,03400.000,E,0,0,,,,,,,")))
        assertTrue(observation.summary().contains("暂无有效定位"))
    }

    @Test fun privateTelemetryInterleavedWithGgaNeverOverwritesOrRefreshesItsFix() {
        observation.observe(report(sentence("GPGGA,120000,1200.000,N,03400.000,E,1,8,0.8,0,M,0,M,,")))
        now = 2000
        observation.observe(report(sentence("PASCD,example")))
        assertTrue(observation.summary().contains("新鲜"))
        now = 11000
        observation.observe(report(sentence("PASCD,example")))
        assertTrue(observation.summary().contains("过期"))
    }

    @Test fun disconnectFreezesSummaryAndReconnectStartsClean() {
        observation.observe(report(rmc("120000")))
        val ended = observation.finish()
        now = 60000
        observation.observe(report(rmc("120100")))
        assertEquals(ended, observation.summary())
        val newSession = VehicleLocationObservation({ now }, { wall + now })
        assertEquals("等待车机上报", newSession.summary())
        newSession.observe(report(rmc("120100")))
        assertTrue(newSession.summary().contains("收到 1 条"))
    }
}
