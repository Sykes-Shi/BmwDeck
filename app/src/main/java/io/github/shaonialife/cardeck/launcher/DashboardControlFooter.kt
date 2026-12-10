package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.shaonialife.cardeck.R
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Commute buttons anchor the bottom corners. Only a narrow card needs a separate transport row. */
class DashboardControlFooter(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    private lateinit var transport: View
    private lateinit var navigation: View
    private lateinit var destinations: List<TextView>
    private var iconsVisible: Boolean? = null
    private val icons = mutableListOf<Drawable?>()

    override fun onFinishInflate() {
        super.onFinishInflate()
        transport = findViewById(R.id.dashTransportActions)
        navigation = findViewById(R.id.dashNavigationActions)
        destinations = listOf(findViewById(R.id.dashGoHome), findViewById(R.id.dashGoWork))
        for (button in destinations) {
            icons += button.compoundDrawablesRelative[0]?.mutate()?.also { it.setBounds(0, 0, dp(18), dp(18)) }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val play = transport.findViewById<View>(R.id.dashPlayPause)
        val playParams = play.layoutParams as LinearLayout.LayoutParams
        val compactTransport = available < dp(158)
        val playWidth = dp(if (compactTransport) 48 else 54)
        if (playParams.width != playWidth) {
            playParams.width = playWidth
            playParams.leftMargin = dp(if (compactTransport) 0 else 4)
            playParams.rightMargin = playParams.leftMargin
            transport.forceLayout()
        }
        val unconstrained = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        transport.measure(unconstrained, unconstrained)
        val besideTransport = (available - transport.measuredWidth) / 2 - dp(5)
        val widestText = destinations.maxOf { ceil(it.paint.measureText(it.text.toString())).toInt() }
        val compactWidth = maxOf(dp(48), widestText + dp(8))
        val twoRows = navigation.visibility == VISIBLE && besideTransport < compactWidth
        val buttonSpace = if (twoRows) available / 2 - dp(2) else besideTransport
        val showIcons = buttonSpace >= widestText + dp(18 + 6 + 16)
        if (iconsVisible != showIcons) {
            for ((i, button) in destinations.withIndex()) {
                val inset = dp(if (showIcons) 8 else 4)
                button.setPaddingRelative(inset, 0, inset, 0)
                button.setCompoundDrawablesRelative(if (showIcons) icons[i] else null, null, null, null)
            }
            iconsVisible = showIcons
        }
        for (button in destinations) {
            val limit = maxOf(button.minWidth, buttonSpace)
            if (button.maxWidth != limit) button.maxWidth = limit
        }
        val params = transport.layoutParams as LayoutParams
        params.bottomMargin = if (twoRows) navigation.layoutParams.height + dp(2) else 0
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
