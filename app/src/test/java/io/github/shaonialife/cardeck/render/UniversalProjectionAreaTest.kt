package io.github.shaonialife.cardeck.render

import io.github.shaonialife.cardeck.audio.CompatAudioProfile
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile
import io.github.shaonialife.cardeck.input.CarControllerAction
import io.github.shaonialife.cardeck.input.SafeAreaTouchMapper
import io.github.shaonialife.cardeck.input.TouchReports.Contact
import io.github.shaonialife.cardeck.launcher.CarAppPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UniversalProjectionAreaTest {
    private val declared = ProjectionArea(4, 6, 1910, 834)
    private val car = "02:64:00:00:00:0C"
    private val universal = CompatAudioProfile(target = car, universal = true)
    private val gt5 = CompatAudioProfile(target = car, head = HeadUnitProfile.ID9, phone = PhoneProfile.GT5)

    @Test
    fun defaultsStayFullForUniversalAndDeclaredForTheExistingGt5Profile() {
        assertEquals(ProjectionAreaMode.FULL, universal.projectionAreaMode)
        assertEquals(ProjectionAreaMode.RECEIVER, gt5.projectionAreaMode)
        assertEquals(ProjectionAreaMode.FULL, gt5.copy(avoidBottomBar = false).projectionAreaMode)
        assertEquals(ProjectionAreaMode.FULL, ProjectionAreaMode.fromPreference(null))
        assertEquals(ProjectionAreaMode.FULL, ProjectionAreaMode.fromPreference("unknown"))
    }

    @Test
    fun manualChoiceOnlyAppliesToItsSelectedUniversalProfile() {
        val manual = universal.copy(universalAreaMode = ProjectionAreaMode.BOTTOM_16)
        assertEquals(manual.universalAreaMode, ProjectionAreaMode.fromPreference("BOTTOM_16"))
        assertEquals(ProjectionAreaMode.BOTTOM_16, manual.forPeer(car).projectionAreaMode)
        assertEquals(ProjectionAreaMode.FULL, manual.forPeer("02:64:00:00:00:0D").projectionAreaMode)
        assertEquals(ProjectionAreaMode.FULL, manual.copy(target = null).projectionAreaMode)
        assertEquals(ProjectionAreaMode.RECEIVER, gt5.copy(universalAreaMode = manual.universalAreaMode).projectionAreaMode)
        assertNotEquals(gt5.comboKey, manual.comboKey)
        assertNotEquals(manual.comboKey, manual.copy(target = "02:64:00:00:00:0D").comboKey)
    }

    @Test
    fun followsOnlyTheAvailableDeclaredRegionOrUsesTheFullFrame() {
        assertEquals(declared, ProjectionAreaMode.RECEIVER.streamArea(declared, 1920, 960, 1920, 960))
        assertNull(ProjectionAreaMode.FULL.streamArea(declared, 1920, 960, 1920, 960))
        assertNull(ProjectionAreaMode.RECEIVER.streamArea(null, 1920, 960, 1920, 960))
        assertNull(ProjectionAreaMode.RECEIVER.streamArea(declared, 0, 0, 1920, 960))
    }

    @Test
    fun manualAreasReserveTheRequestedPartOfTheEncodedFrameWithoutADeclaration() {
        for ((mode, height) in listOf(ProjectionAreaMode.BOTTOM_8 to 1104,
                ProjectionAreaMode.BOTTOM_12_5 to 1050, ProjectionAreaMode.BOTTOM_16 to 1008)) {
            val expected = ProjectionArea(0, 0, 2400, height)
            assertEquals(expected, mode.streamArea(null, 1920, 960, 2400, 1200))
            assertEquals(expected, mode.streamArea(declared, 1920, 960, 2400, 1200))
        }
        assertNull(ProjectionAreaMode.BOTTOM_16.streamArea(null, 1920, 960, 0, 0))
    }

    @Test
    fun aRotaryPointerAndDirectTouchReachTheSameVisibleCorner() {
        val area = checkNotNull(ProjectionAreaMode.BOTTOM_12_5.streamArea(null, 1920, 960, 1920, 960))
        val target = VideoBarControls.Target(1, 1, 10, false, "sample.app/.Screen", 9)
        val pointer = CarAppPoint(target, area.width - 1, area.height - 2, width = area.width, height = area.height)
            .steer(CarControllerAction.DOWN, 1)
        val mapper = SafeAreaTouchMapper(area, 1920, 960, 1920, 960)
        assertEquals(1919 to 839, pointer.x to pointer.y)
        assertEquals(pointer.x to pointer.y, mapper.map(Contact(0, pointer.x, area.top + pointer.y, true)))
        assertNull(mapper.map(Contact(1, 100, area.bottom, true)))
        assertNull(mapper.map(Contact(1, 100, area.bottom - 1, true)))
    }
}
