package io.github.shaonialife.cardeck.launcher

import kotlin.math.roundToInt

/** Logical canvas for the phone only. Screen selection never changes the receiver configuration. */
internal data class PreviewScreen(val width: Int, val height: Int) {
    val caption get() = "$width × $height"
    val dpi: Int get() {
        val hi = minOf((height * 1.5f).toInt(), 1620)
        val hiDpi = (hi / 1.05f / 410f * 160f).toInt().coerceIn(180, 640)
        return (height * hiDpi.toFloat() / hi).toInt().coerceIn(160, 640)
    }
    fun scaleTo(w: Int, h: Int) = minOf(w.coerceAtLeast(1).toFloat() / width, h.coerceAtLeast(1).toFloat() / height)

    companion object {
        fun choices(width: Int?, height: Int?): List<PreviewScreen> {
            val sizes = mutableListOf<PreviewScreen>()
            if (width != null && height != null && width in 720..4096 && height in 320..2160 &&
                width.toLong() * height <= 4_194_304 && width.toFloat() / height in 1.25f..4.5f) {
                sizes.add(PreviewScreen(width, height))
            }
            return (sizes + listOf(PreviewScreen(1280, 480), PreviewScreen(1280, 720),
                PreviewScreen(1920, 960), PreviewScreen(1920, 720))).distinct()
        }
    }
}

internal fun previewFraction(start: Float, pixels: Float, usable: Float): Float {
    if (usable <= 0 || !usable.isFinite() || !pixels.isFinite() || !start.isFinite()) return start
    return (VirtualLauncher.clampDashSplitFraction(start + pixels / usable) * 100).roundToInt() / 100f
}

/** Edits are staged. A width preview must not implicitly save the other controls. */
internal data class PreviewDraft(val fraction: Float, val mode: AppearanceMode, val digital: Boolean) {
    fun conflict(initial: PreviewDraft, current: PreviewDraft) =
        (fraction != initial.fraction && current.fraction != initial.fraction && current.fraction != fraction) ||
            (mode != initial.mode && current.mode != initial.mode && current.mode != mode) ||
            (digital != initial.digital && current.digital != initial.digital && current.digital != digital)
}

internal data class PreviewWidgetStyle(val day: Boolean, val digital: Boolean, val onClock: () -> Unit)
