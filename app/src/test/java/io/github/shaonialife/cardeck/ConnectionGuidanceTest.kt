package io.github.shaonialife.cardeck

import io.github.shaonialife.cardeck.airplay.InitialAirPlayStatus
import org.junit.Assert.*
import org.junit.Test

class ConnectionGuidanceTest {
    private val start = ConnectionProgress(ConnectionStage.BLUETOOTH, "等待蓝牙", 10_000L, returning = false, automatic = false)

    @Test fun placeholderOnlyAffectsItsOwnOpenBluetoothChannel() {
        val hint = BluetoothIdentityHint(since = 15_000, unavailable = true)
        val issue = start.showingControlChannel(true, hint)
        assertTrue(issue.summary(15_001).contains("Shizuku"))
        assertFalse(issue.summary(50_000).contains("选择这部手机"))
        assertEquals(start, start.showingControlChannel(false, hint))
        assertFalse(start.showingControlChannel(true, hint.copy(since = 9_999)).summary(30_000).contains("Shizuku"))
        val wifi = start.at(ConnectionStage.WIFI, "正在入网", 26_000)
        assertEquals(wifi, wifi.showingControlChannel(true, hint))
    }

    @Test fun newlyConnectedBluetoothHasItsOwnWaitWindow() {
        val live = start.showingControlChannel(true, BluetoothIdentityHint(40_000, false))
        assertFalse(live.summary(54_999).contains("无线 CarPlay"))
        assertTrue(live.summary(55_000).contains("无线 CarPlay"))
        assertFalse(live.summary(55_000).contains("加入确认"))
    }

    @Test fun pendingJoinAndRegistrationHaveDifferentAdvice() {
        val loading = start.at(ConnectionStage.WIFI, "正在加入车机热点", 11_000)
        assertFalse(loading.summary(25_999).contains("加入确认"))
        assertTrue(loading.summary(26_000).contains("若开了个人热点"))
        val registered = loading.at(ConnectionStage.REGISTER, "正在登记投屏服务", 26_000)
        assertFalse(registered.summary(60_000).contains("加入确认"))
        assertTrue(registered.summary(60_000).contains("保持本车热点"))
        val invitation = registered.at(ConnectionStage.INVITATION, "等邀请", 60_001)
        assertTrue(invitation.summary(90_000).contains("若其他手机"))
    }

    @Test fun onlyAnActualStatusCodeCanRaiseTheForbiddenPrompt() {
        val pair = start.at(ConnectionStage.SESSION, "配对中", 20_000)
        for (line in listOf("RTSP/1.0 403 Forbidden", "HTTP/1.1 403")) {
            val denied = pair.showingForbidden(InitialAirPlayStatus.isForbidden(line)).summary(50_000)
            assertTrue(denied.contains("403"))
            assertFalse(denied.contains("热点不符"))
            assertFalse(denied.contains("热点冲突"))
        }
        for (line in listOf("RTSP/1.0 500 port 403", "HTTP/1.1 4030", "error 403")) {
            assertEquals(pair, pair.showingForbidden(InitialAirPlayStatus.isForbidden(line)))
        }
    }

    @Test fun laterStageOrActionOverridesPairingSignal() {
        val waiting = start.at(ConnectionStage.SESSION, "配对", 21_000).showingForbidden(true)
        val next = waiting.at(ConnectionStage.PICTURE, "正在送出第一帧", 22_000)
        assertTrue(next.summary(40_000).contains("首帧尚未送出"))
        assertFalse(next.showingForbidden(true).summary(40_000).contains("403"))
        val action = waiting.at(ConnectionStage.ACTION, "请在 Shizuku 中授权", 22_000)
        assertEquals("手动启动 · 请在 Shizuku 中授权", action.showingForbidden(true).summary(55_000))
    }

    @Test fun finalSessionFailuresDoNotGuessAMismatchedNetwork() {
        assertTrue(sessionFailureHint(true, false).contains("403"))
        assertFalse(sessionFailureHint(true, true).contains("热点"))
        assertFalse(sessionFailureHint(false, true).contains("403"))
        assertFalse(sessionFailureHint(false, false).contains("拒绝"))
    }

    @Test fun sentFrameHelpIsConditionalOnCurrentScreenReturnControl() {
        assertTrue(sentPictureHint(1_000, true).contains("若车机仍黑屏"))
        assertTrue(sentPictureHint(29_999, true).contains("返回车机投屏"))
        assertFalse(sentPictureHint(2_000, false).contains("返回车机投屏"))
        assertTrue(sentPictureHint(2_000, false).contains("CarPlay"))
        assertEquals("", sentPictureHint(30_000, true))
    }
}
