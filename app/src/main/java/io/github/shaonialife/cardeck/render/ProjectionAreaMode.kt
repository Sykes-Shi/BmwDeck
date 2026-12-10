package io.github.shaonialife.cardeck.render

internal enum class ProjectionAreaMode(val label: String, private val bottomPermille: Int = 0) {
    FULL("整幅显示"),
    RECEIVER("跟随车机安全区域（未提供时整幅）"),
    BOTTOM_8("底部预留 8%", 80),
    BOTTOM_12_5("底部预留 12.5%", 125),
    BOTTOM_16("底部预留 16%", 160);

    fun streamArea(
        declaredArea: ProjectionArea?,
        viewWidth: Int,
        viewHeight: Int,
        streamWidth: Int,
        streamHeight: Int,
    ): ProjectionArea? {
        if (viewWidth <= 0 || viewHeight <= 0 || streamWidth <= 0 || streamHeight <= 0) return null
        return when (this) {
            FULL -> null
            RECEIVER -> declaredArea?.scaledTo(viewWidth, viewHeight, streamWidth, streamHeight)
            else -> {
                val visibleHeight = (streamHeight.toLong() * (1000 - bottomPermille) / 1000).toInt()
                if (visibleHeight > 0) ProjectionArea(0, 0, streamWidth, visibleHeight) else null
            }
        }
    }

    companion object {
        fun fromPreference(value: String?): ProjectionAreaMode = entries.firstOrNull { it.name == value } ?: FULL
    }
}
