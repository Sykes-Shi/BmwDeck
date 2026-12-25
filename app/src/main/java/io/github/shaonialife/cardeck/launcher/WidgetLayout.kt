package io.github.shaonialife.cardeck.launcher

import java.time.LocalDate
import kotlin.math.min

/** The pager draws its dots over the bottom of each page. Keep all three targets above them. */
internal data class WidgetBounds(val x: Int, val y: Int, val width: Int, val height: Int)

internal fun widgetBounds(
    width: Int, height: Int, dotsHeight: Int, leftInset: Int = 0, bottomInset: Int = 0,
): List<WidgetBounds> {
    val left = leftInset.coerceIn(0, (width - 1).coerceAtLeast(0))
    val bottom = bottomInset.coerceIn(0, (height - 1).coerceAtLeast(0))
    return widgetBoundsInArea(width - left, height - bottom, dotsHeight, left)
}

private fun widgetBoundsInArea(width: Int, height: Int, dotsHeight: Int, left: Int): List<WidgetBounds> {
    val available = (height - dotsHeight.coerceIn(0, height / 5)).coerceAtLeast(1)
    val portrait = available > width
    val short = min(width, available)
    val gap = (short * 0.042f).toInt()
    val outer = (short * 0.062f).toInt()
    val across = if (portrait) available else width
    val span = ((across - outer * 2 - gap * 2) / 3).coerceIn(1, (short * 1.18f).toInt().coerceAtLeast(1))
    val side = min(short - outer * 2, (span * if (portrait) 1.33f else 1.12f).toInt()).coerceAtLeast(1)
    val start = (across - span * 3 - gap * 2) / 2
    return List(3) { index ->
        val position = start + index * (span + gap)
        if (portrait) WidgetBounds(left + (width - side) / 2, position, side, span)
        else WidgetBounds(left + position, (available - side) / 2, span, side)
    }
}

internal fun monthCells(date: LocalDate): List<Int?> {
    val lead = date.withDayOfMonth(1).dayOfWeek.value - 1
    val used = lead + date.lengthOfMonth()
    return List(((used + 6) / 7) * 7) { index ->
        (index - lead + 1).takeIf { it in 1..date.lengthOfMonth() }
    }
}

internal fun weatherDescription(code: Int?): String = when (code) {
    0 -> "晴"
    1 -> "晴间多云"
    2 -> "多云"
    3 -> "阴"
    45, 48 -> "雾"
    51, 53, 55 -> "毛毛雨"
    56, 57, 66, 67 -> "冻雨"
    61 -> "小雨"
    63 -> "中雨"
    65 -> "大雨"
    71, 73, 75, 77 -> "降雪"
    80, 81, 82 -> "阵雨"
    85, 86 -> "阵雪"
    95, 96, 99 -> "雷雨"
    else -> ""
}
