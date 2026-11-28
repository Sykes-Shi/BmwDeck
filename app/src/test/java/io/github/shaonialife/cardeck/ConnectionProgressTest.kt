package io.github.shaonialife.cardeck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionProgressTest {
    private val start = ConnectionProgress(ConnectionStage.BLUETOOTH, "等待蓝牙", 1000, returning = false, automatic = false)

    @Test fun liveBluetoothChannelOnlyAdvancesTheBluetoothWait() {
        val open = start.showingControlChannel(true)
        assertEquals(ConnectionStage.HOTSPOT_DETAILS, open.stage)
        assertEquals(ConnectionStage.BLUETOOTH, start.showingControlChannel(false).stage)
        assertFalse(open.summary(30_000).contains("移动设备"))
        val invitation = start.at(ConnectionStage.INVITATION, "等待车机邀请", 3000)
        assertEquals(invitation, invitation.showingControlChannel(true))
    }

    @Test fun repeatUpdatesPreserveWaitAndNewStagesHaveTheirOwnWait() {
        val invited = start.at(ConnectionStage.INVITATION, "等待车机邀请", 4000)
        val updated = invited.at(ConnectionStage.INVITATION, "还在等待车机邀请", 9000)
        assertEquals(4000L, updated.stageSince)
        assertFalse(updated.summary(18_999).contains("移动设备"))
        assertTrue(updated.summary(19_000).contains("移动设备"))
        val pairing = updated.at(ConnectionStage.SESSION, "正在建立会话", 20_000)
        assertEquals(20_000L, pairing.stageSince)
        assertFalse(pairing.summary(50_000).contains("移动设备"))
    }

    @Test fun returningVehicleAndStartSourceAreIndependent() {
        assertTrue(start.summary(1000).startsWith("手动启动"))
        val returning = start.copy(returning = true, automatic = true)
        assertTrue(returning.summary(1000).startsWith("再次连接 · 车机热点触发"))
        assertTrue(returning.summary(16_000).contains("保留原配对"))
        val hotspot = returning.at(ConnectionStage.WIFI, "正在连接热点", 3000)
        assertFalse(hotspot.summary(90_000).contains("保留原配对"))
        assertFalse(hotspot.summary(90_000).contains("已送出"))
    }

    @Test fun historyRequiresAnObservedIndividualPeerAndDoesNotStoreItsAddress() {
        val key = projectionHistoryKey("aa:bb:cc:dd:ee:88")
        assertTrue(key?.matches(Regex("[0-9a-f]{64}")) == true)
        assertEquals(key, projectionHistoryKey("AA:BB:CC:DD:EE:88"))
        assertNotEquals(key, projectionHistoryKey("AA:BB:CC:DD:EE:89"))
        for (invalid in listOf(null, "", "BMW", "02:00:00:00:00:00", "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff")) {
            assertNull(projectionHistoryKey(invalid))
        }
    }
}
