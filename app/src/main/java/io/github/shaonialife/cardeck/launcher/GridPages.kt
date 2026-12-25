package io.github.shaonialife.cardeck.launcher

/** The dashboard stays between the glanceable widgets and the first application page. */
internal object GridPages {
    const val WIDGETS = 0
    const val DASHBOARD = 1
    const val APPS = 2

    // Separate scenes prevent an expanded drawer or a delayed tap from crossing the page boundary.
    const val DASHBOARD_RAIL = "dashboard-cards"
    const val WIDGET_RAIL = "widget-cards"

    fun railKey(dashboard: Boolean, widgets: Boolean, mapFullscreen: Boolean): String? = when {
        mapFullscreen -> null
        dashboard -> DASHBOARD_RAIL
        widgets -> WIDGET_RAIL
        else -> null
    }

    fun isCardPage(key: String?) = key == DASHBOARD_RAIL || key == WIDGET_RAIL

    fun destination(dashboard: Boolean, widgets: Boolean, current: Int, pageCount: Int): Int = when {
        dashboard -> DASHBOARD
        widgets -> WIDGETS
        else -> current.coerceIn(APPS, pageCount - 1)
    }

    /** The compositor subtracts this displacement from the map's left and right edges. */
    fun tileSlide(position: Int, offset: Float): Float =
        (position - DASHBOARD + offset).coerceIn(-1f, 1f)
}
