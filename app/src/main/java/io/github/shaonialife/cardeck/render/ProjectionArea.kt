package io.github.shaonialife.cardeck.render

/** Projection content bounds in top-left-origin screen pixels. */
data class ProjectionArea(val left: Int, val top: Int, val width: Int, val height: Int) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height

    fun scaledTo(viewWidth: Int, viewHeight: Int, streamWidth: Int, streamHeight: Int): ProjectionArea? {
        val left = ((left.toLong() * streamWidth + viewWidth - 1) / viewWidth).toInt()
        val top = ((top.toLong() * streamHeight + viewHeight - 1) / viewHeight).toInt()
        val right = (right.toLong() * streamWidth / viewWidth).toInt()
        val bottom = (bottom.toLong() * streamHeight / viewHeight).toInt()
        return if (right > left && bottom > top) ProjectionArea(left, top, right - left, bottom - top) else null
    }

    internal fun glBottom(frameHeight: Int): Int = frameHeight - bottom

    companion object {
        internal fun fromDisplay(display: Map<*, *>?): ProjectionArea? {
            display ?: return null
            val screenWidth = display.pixelInt("widthPixels") ?: return null
            val screenHeight = display.pixelInt("heightPixels") ?: return null
            val views = display["viewAreas"] as? List<*> ?: return null
            val initialView = if (display.containsKey("initialViewArea")) {
                display.pixelInt("initialViewArea") ?: return null
            } else {
                0
            }
            val viewMap = views.getOrNull(initialView) as? Map<*, *> ?: return null
            val view = rect(viewMap, screenWidth, screenHeight) ?: return null
            val safeMap = viewMap["safeArea"] as? Map<*, *> ?: return null
            if (safeMap["drawUIOutsideSafeArea"] != false) return null
            val safe = rect(safeMap, screenWidth, screenHeight) ?: return null
            if (safe.left < view.left || safe.top < view.top || safe.right > view.right || safe.bottom > view.bottom) {
                return null
            }
            return safe.takeUnless { it.left == 0 && it.top == 0 && it.width == screenWidth && it.height == screenHeight }
        }

        private fun rect(fields: Map<*, *>, screenWidth: Int, screenHeight: Int): ProjectionArea? {
            val left = fields.pixelInt("originXPixels") ?: return null
            val top = fields.pixelInt("originYPixels") ?: return null
            val width = fields.pixelInt("widthPixels") ?: return null
            val height = fields.pixelInt("heightPixels") ?: return null
            if (width == 0 || height == 0 || left.toLong() + width > screenWidth || top.toLong() + height > screenHeight) {
                return null
            }
            return ProjectionArea(left, top, width, height)
        }

        private fun Map<*, *>.pixelInt(key: String): Int? {
            val value = when (val pixel = this[key]) {
                is Long -> pixel
                is Int -> pixel.toLong()
                else -> return null
            }
            return value.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
        }
    }
}
