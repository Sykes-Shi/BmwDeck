package io.github.shaonialife.cardeck.launcher.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class MapUiScaleTest {
    @Test fun defaultEnlargesMapWhileKeepingThePreviousSizeSelectable() {
        assertEquals(270, MapUiScale.densityDpi(MapUiScale.DEFAULT))
        assertEquals(250, MapUiScale.densityDpi(125))
    }

    @Test fun originalSizeRemainsAvailable() {
        assertEquals(200, MapUiScale.densityDpi(100))
    }

    @Test fun largestOptionIsBounded() {
        assertEquals(300, MapUiScale.densityDpi(150))
        assertEquals(320, MapUiScale.densityDpi(160))
    }

    @Test fun upgradesPreviousChoicesButKeepsTheNormalSizeAndAllowsManualRollback() {
        assertEquals(100, MapUiScale.fromV61(100))
        assertEquals(135, MapUiScale.fromV61(125))
        assertEquals(160, MapUiScale.fromV61(150))
        assertEquals(135, MapUiScale.fromV61(-3))
        assertEquals(150, MapUiScale.normalise(150))
    }

    @Test fun invalidStoredValuesUseSafeDefault() {
        listOf(Int.MIN_VALUE, -1, 0, 124, 151, Int.MAX_VALUE).forEach {
            assertEquals(135, MapUiScale.normalise(it))
            assertEquals(270, MapUiScale.densityDpi(it))
        }
    }

    @Test fun bmwDashboardExposesObservedWideLayoutAtPreferredOrLargestUsableScale() {
        assertEquals(200, MapUiScale.baiduTileDensity(250, 1232, 688))
        assertEquals(200, MapUiScale.baiduTileDensity(200, 1182, 688))
        assertEquals(252, MapUiScale.baiduTileDensity(300, 1418, 825))
        assertEquals(250, MapUiScale.baiduTileDensity(250, 1920, 1080))
        assertEquals(208, MapUiScale.baiduTileDensity(270, 932, 688))
        assertEquals(216, MapUiScale.baiduTileDensity(320, 932, 688))
        assertEquals(200, MapUiScale.baiduTileDensity(250, 932, 688))
    }

    @Test fun smallLandscapeTilesKeepTheExistingMinimumAndPortraitTilesKeepThePreference() {
        assertEquals(200, MapUiScale.baiduTileDensity(300, 700, 650))
        assertEquals(300, MapUiScale.baiduTileDensity(300, 650, 700))
    }
}
