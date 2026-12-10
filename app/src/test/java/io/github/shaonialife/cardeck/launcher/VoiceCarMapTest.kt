package io.github.shaonialife.cardeck.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCarMapTest {
    private val root = "RootTask id=72 bounds=[0,0][800,600] displayId=0 userId=0"
    private val leaf = "  taskId=72: com.baidu.naviauto/.Start bounds=[0,0][800,600] userId=0 visible=true topActivity=ComponentInfo{com.baidu.naviauto/com.baidu.baidumaps.MapsActivity}"
    private val snapshot = listOf(root, " configuration={...}", leaf).joinToString("\n")

    @Test fun onlyMovesExactVisibleSingleAppTaskOfCurrentUserOnThePhone() {
        assertEquals(72, visibleVoiceMapTask(snapshot, 0, 0))
        assertNull(visibleVoiceMapTask(snapshot, 1, 0))
        assertNull(visibleVoiceMapTask(snapshot, 0, 11))
        assertNull(visibleVoiceMapTask(snapshot.replace("visible=true","visible=false"), 0, 0))
        assertNull(visibleVoiceMapTask(snapshot.replace("com.baidu.naviauto/", "com.baidu.BaiduMap/"), 0, 0))
        assertNull(visibleVoiceMapTask(snapshot.replace("topActivity=ComponentInfo{com.baidu.naviauto/", "topActivity=ComponentInfo{other.app/"), 0, 0))
        assertNull(visibleVoiceMapTask(snapshot + "\n  taskId=73: unknown", 0, 0))
        assertNull(visibleVoiceMapTask(snapshot.replace("RootTask id=72", "RootTask id=1"), 0, 0))
    }

    @Test fun waitsForTheNavigationActivityBaiduCreatesAfterItsLauncher() {
        val activity = BaiduMapActivity("com.baidu.naviauto/com.baidu.baidumaps.MapsActivity", 127)
        val histories = """
            Display #0 (activities from top to bottom):
              * Hist  #0: ActivityRecord{b23 u0 ${activity.component} t127}
                Intent { act=com.baidu.map.act.navigate_page cmp=${activity.component} }
              * Hist  #0: ActivityRecord{b10 u0 ${activity.component} t123}
                Intent { act=android.intent.action.MAIN cmp=${activity.component} }
        """.trimIndent()
        assertEquals(true, hasBaiduNavigationIntent(histories, activity))
        assertEquals(false, hasBaiduNavigationIntent(histories, activity.copy(taskId=123)))
    }

    @Test fun recognizesPhoneBixbyFocusOnlyOnThePhysicalDisplayAndCurrentUser() {
        val focus = "  mCurrentFocus=Window{abc u0 com.samsung.android.bixby.agent/.Voice}"
        val physical = "  Display: mDisplayId=0 (organized)"
        val car = "  Display #7 (activities from top to bottom):"
        assertEquals(true, physicalBixbyShown("$physical\n$focus", 0))
        assertEquals(false, physicalBixbyShown("$physical\n$car\n$focus", 0))
        assertEquals(false, physicalBixbyShown("$physical\n$focus", 10))
        assertEquals(false, physicalBixbyShown("$physical\n${focus.replace(".agent/", ".agent.fake/")}", 0))
        assertNull(physicalBixbyShown("DUMP TIMEOUT", 0))
    }

    @Test fun remembersPhoneRoutesEvenWhenCoveredAndRejectsTheirOldPanelAfterWeather() {
        val covered = snapshot.replace("visible=true","visible=false") + "\n" + snapshot.replace("displayId=0","displayId=7").replace("72","89")
        assertEquals(setOf(72), phoneVoiceMapTasks(covered, 0))
        assertEquals(emptySet<Int>(), phoneVoiceMapTasks(covered, 10))
        assertEquals(false, acceptPhoneVoiceMap(true, false, null, guidance=true, settled=true))
        assertEquals(false, acceptPhoneVoiceMap(true, false, "map_link", guidance=true, settled=true))
        assertEquals(true, acceptPhoneVoiceMap(true, false, "navigate", guidance=true, settled=false))
    }

    @Test fun physicalWakeCanCatchAFastLaunchBeforeTheBaselineOnlyWithNewEvidence() {
        assertEquals(false, acceptPhoneVoiceMap(true, true, null, guidance=true, settled=true))
        assertEquals(false, acceptPhoneVoiceMap(true, true, "map_link", guidance=false, settled=true))
        assertEquals(true, acceptPhoneVoiceMap(true, true, "map_link", guidance=true, settled=true))
        assertEquals(true, acceptPhoneVoiceMap(true, false, "map_link", true, true, appearedDuringWake=true))
        assertEquals(false, acceptPhoneVoiceMap(true, false, null, true, true, appearedDuringWake=true))
        assertEquals(false, acceptPhoneVoiceMap(true, false, "map_link", false, true, appearedDuringWake=true))
        assertEquals(false, acceptPhoneVoiceMap(false, true, "other_map_action", guidance=true, settled=true))
        assertEquals(true, acceptPhoneVoiceMap(false, false, null, guidance=true, settled=false))
        assertEquals(false, acceptPhoneVoiceMap(false, false, null, guidance=false, settled=true))
    }

    @Test fun oldPhysicalTaskNeedsPositiveHomeThenNewNavigationWithAFreshBaiduLaunch() {
        assertEquals(true, acceptPhoneVoiceMap(true, false, "map_link", true, true, wasHome=true))
        assertEquals(false, acceptPhoneVoiceMap(true, false, null, true, true, wasHome=true))
        assertEquals(false, acceptPhoneVoiceMap(true, false, "map_link", false, true, wasHome=true))
        val home = "TASK pkg id=72 userId=0 displayId=0\n2 V 0,0-50,50 -\n4 V 0,0-20,10 ba_home_search_box_input\n4 V 0,12-20,22 ba_home_search_box_tab_container"
        val guide = "TASK pkg id=72 userId=0 displayId=0\n2 V 0,0-50,50 -\n4 V 0,0-20,10 ba_pro_navi_toolbar_main_exit\n4 V 0,4-20,14 ba_guide_panel_bg\n6 V 0,0-12,6 bnav_rg_icar_guide_panel_container"
        assertEquals(PhoneVoiceMapScene.HOME, phoneVoiceMapScene(home, 72))
        assertEquals(PhoneVoiceMapScene.GUIDANCE, phoneVoiceMapScene(guide, 72))
        assertEquals(PhoneVoiceMapScene.UNKNOWN, phoneVoiceMapScene(guide.replace("2 V ", "2 G "), 72))
        assertEquals(PhoneVoiceMapScene.UNKNOWN, phoneVoiceMapScene(guide.replace("2 V 0,0-50,50", "2 V 0,0-0,0"), 72))
        assertEquals(PhoneVoiceMapScene.UNKNOWN, phoneVoiceMapScene(guide.replace("displayId=0","displayId=7"), 72))
        assertEquals(PhoneVoiceMapScene.UNKNOWN, phoneVoiceMapScene(home + "\ntimeout", 72))
    }

    @Test fun requiresAShownSessionOfBixbyForThisUser() {
        val data = "  mUser=0\n  mComponent=com.samsung.android.bixby.agent/.Service\n  Active session:\n    mShown=true"
        assertEquals(true, physicalBixbyShown(data, 0))
        assertEquals(false, physicalBixbyShown(data.replace("mShown=true", "mShown=false"), 0))
        assertEquals(false, physicalBixbyShown(data.replace("Active session:", "Service info:"), 0))
        assertEquals(false, physicalBixbyShown(data.replace(".agent/", ".agent.fake/"), 0))
        assertEquals(false, physicalBixbyShown("Display #0\n$data", 10))
    }

    @Test fun ignoresActivitiesOnOtherScreensAndHistoricalPhoneTasks() {
        val dump = """
            Display #8 (activities from top to bottom):
                topResumedActivity=ActivityRecord{abc u0 com.baidu.naviauto/.MapsActivity t85}
            Display #0 (activities from top to bottom):
                topResumedActivity=ActivityRecord{e01 u0 com.baidu.BaiduMap/.Main t66}
                * Hist #1: ActivityRecord{ef1 u0 com.baidu.naviauto/.MapsActivity t72}
        """.trimIndent()
        assertNull(phoneBaiduAutoActivity(dump))
        assertEquals(85, baiduOnMapDisplay(8, dump).activity?.taskId)
    }
}
