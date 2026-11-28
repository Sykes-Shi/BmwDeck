package io.github.shaonialife.cardeck.render

internal data class GridFrameFence(val hi: Boolean, val previousFrame: Int)

internal fun canPresentFirstScreen(
    sourceReady: Boolean,
    showingAppOrMap: Boolean,
    activeHi: Boolean,
    frameCount: Int,
    grid: GridFrameFence?,
): Boolean = sourceReady && (showingAppOrMap || (grid != null && grid.hi == activeHi && frameCount > grid.previousFrame))
