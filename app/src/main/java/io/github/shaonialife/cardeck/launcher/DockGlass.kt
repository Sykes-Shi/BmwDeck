package io.github.shaonialife.cardeck.launcher

import kotlin.math.ceil
import kotlin.math.roundToInt

/** Coordinates are stream pixels. The raw wallpaper and the blur must sample the same origin. */
internal data class DockGlass(
    val insetX: Float,
    val insetY: Float,
    val radius: Float,
    val stroke: Float,
    val blurPx: Float,
    val edgeAlpha: Int,
    val middleAlpha: Int,
) {
    data class Sample(val width: Int, val height: Int, val srcY: Int, val dstY: Int)

    /** Include neighbouring pixels across the inner seam, but never a full-screen blur layer. */
    fun sample(viewW: Int, viewH: Int, bitmapW: Int, bitmapH: Int, bottom: Boolean): Sample? {
        if (blurPx <= 0f || viewW <= 0 || viewH <= 0 || bitmapW < viewW || bitmapH < viewH) return null
        val extra = ceil(blurPx * 3).toInt()
        val w = if (bottom) viewW else minOf(bitmapW, viewW + extra)
        val h = if (bottom) minOf(bitmapH, viewH + extra) else viewH
        return Sample(w, h, if (bottom) bitmapH - h else 0, viewH - h)
    }

    companion object {
        fun style(width: Int, height: Int, bottom: Boolean, day: Boolean, scrim: Int, blur: Int): DockGlass {
            val thickness = minOf(width, height).coerceAtLeast(0).toFloat()
            val side = thickness * .067f
            val end = thickness * .087f
            val amount = scrim.coerceIn(0, 100) / 100f
            // Extra tint under the clock and home icon. At zero, only the glass edge remains.
            fun opacity(base: Float): Int =
                (255f * (amount + base * (1f - amount) * minOf(1f, amount * 5f))).roundToInt()
            return DockGlass(
                insetX = if (bottom) end else side,
                insetY = if (bottom) side else end,
                radius = thickness * .245f,
                stroke = (thickness * .012f).coerceAtLeast(1f),
                blurPx = thickness / 126f * 40f * (blur.coerceIn(0, 100) / 100f),
                edgeAlpha = opacity(if (day) .53f else .57f),
                middleAlpha = opacity(if (day) .22f else .25f),
            )
        }
    }
}
