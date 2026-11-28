package io.github.shaonialife.cardeck.render

/** Visible map tile on the card homepage, in encoded pixels measured from the top left. */
internal data class DashboardTile(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom

    fun mapPoint(x: Int, y: Int, appliedSize: Pair<Int, Int>?, downSize: Pair<Int, Int>? = null): Pair<Int, Int>? {
        if (appliedSize == null || (downSize != null && downSize != appliedSize) || !contains(x, y)) return null
        val (mapWidth, mapHeight) = appliedSize
        if (mapWidth <= 0 || mapHeight <= 0) return null
        return ((x - left) * mapWidth / (right - left)).toInt().coerceIn(0, mapWidth - 1) to
            ((y - top) * mapHeight / (bottom - top)).toInt().coerceIn(0, mapHeight - 1)
    }

    companion object {
        fun at(width: Int, height: Int, portrait: Boolean, edge: Float, slideFraction: Float): DashboardTile {
            val margin = CARD_MARGIN_PX.toFloat()
            val slide = width * slideFraction
            val splitEdge = if (edge > margin) edge else (if (portrait) height else width) / 2f - DASH_GAP_PX / 2f
            return DashboardTile(margin - slide, margin, (if (portrait) width - margin else splitEdge) - slide,
                if (portrait) splitEdge else height - margin)
        }
    }
}
