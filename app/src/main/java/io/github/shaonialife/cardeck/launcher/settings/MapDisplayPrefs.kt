package io.github.shaonialife.cardeck.launcher.settings

import android.content.Context

/** 只改变车机地图的布局密度；不修改手机字体、视频像素或触摸坐标。 */
object MapDisplayPrefs {
    private const val KEY = "map_ui_scale_percent_v62"
    private const val LEGACY_KEY = "map_ui_scale_percent"
    private const val WIDE_CRUISE = "baidu_cruise_wide_tile"

    fun wideCruise(context: Context): Boolean =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(WIDE_CRUISE, true)

    fun setWideCruise(context: Context, enabled: Boolean) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(WIDE_CRUISE, enabled).apply()
    }

    fun percent(context: Context): Int {
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.contains(KEY)) return MapUiScale.normalise(prefs.getInt(KEY, MapUiScale.DEFAULT))
        return MapUiScale.fromV61(prefs.getInt(LEGACY_KEY, 125))
    }

    fun setPercent(context: Context, percent: Int) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            .putInt(KEY, MapUiScale.normalise(percent)).apply()
    }

    fun densityDpi(context: Context): Int = MapUiScale.densityDpi(percent(context))
}

internal object MapUiScale {
    const val DEFAULT = 135

    fun normalise(percent: Int): Int = when (percent) {
        100, 125, 135, 150, 160 -> percent
        else -> DEFAULT
    }

    fun fromV61(percent: Int): Int = when (percent) {
        100 -> 100
        150 -> 160
        else -> DEFAULT
    }

    fun densityDpi(percent: Int): Int = 200 * normalise(percent) / 100

    /** Use the wide Baidu layout as the starting point. Larger presets may enlarge the
     * controls one small step on a card that still has room for the turn panel and map. */
    fun baiduTileDensity(requestedDpi: Int, width: Int, height: Int): Int {
        if (width <= height || height <= 0) return requestedDpi
        val fit = minOf(width * 160L / 945, height * 160L / 550)
        val enlargement = when {
            requestedDpi >= 320 -> 16
            requestedDpi >= 300 -> 12
            requestedDpi >= 270 -> 8
            else -> 0
        }
        val widthLimit = (width * 160L / 680).coerceAtLeast(200)
        return minOf(requestedDpi.toLong(), fit.coerceAtLeast(200) + enlargement, widthLimit).toInt()
    }
}
