package io.github.shaonialife.cardeck.airplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InitialAirPlayStatusTest {
    @Test
    fun onlyForbiddenStatusCodesQualifyForTheWifiCheck() {
        assertTrue(InitialAirPlayStatus.isForbidden("RTSP/1.0 403 Forbidden"))
        assertTrue(InitialAirPlayStatus.isForbidden("HTTP/1.1  403\r\n"))
        for (line in listOf("HTTP/1.1 200 message 403", "RTSP/1.0 4030", "errno=403", "403", "RTSP/1.0 401")) {
            assertFalse(line, InitialAirPlayStatus.isForbidden(line))
        }
    }
}
