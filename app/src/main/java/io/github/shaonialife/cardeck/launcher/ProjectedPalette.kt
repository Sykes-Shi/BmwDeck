package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import io.github.shaonialife.cardeck.R

/** Uses a scoped theme so Android and third-party apps keep their own display preferences. */
internal class ProjectedPalette(context: Context, val day: Boolean) {
    private val styled = if (day) ContextThemeWrapper(context, R.style.CarPaletteDay) else context
    private fun color(attr: Int): Int = TypedValue().also { check(styled.theme.resolveAttribute(attr, it, true)) }.data
    val surface = color(R.attr.deckSurface)
    val text = color(R.attr.deckText)
    val secondary = color(R.attr.deckSecondary)
    // Keep small secondary labels legible over the darkest region of a daylight cover.
    val mediaSecondary = if (day) ColorUtils.blendARGB(secondary, text, 0.55f) else secondary
    val accent = color(R.attr.deckAccent)
    val onAccent = color(R.attr.deckOnAccent)
    private val track = ColorStateList.valueOf(
        if (day) ColorUtils.blendARGB(secondary, surface, 0.65f) else ColorUtils.setAlphaComponent(secondary, 85),
    )

    fun background(view: View, drawable: Int) {
        view.background = styled.getDrawable(drawable)
    }

    fun appCell(cell: View, label: TextView) {
        background(cell, R.drawable.bg_app_cell_focus)
        background(label, R.drawable.bg_app_label)
        label.setTextColor(text)
    }

    private val rotaryState = intArrayOf(android.R.attr.state_activated)
    private val keyboardState = intArrayOf(android.R.attr.state_focused)
    private val ripple = ColorStateList.valueOf(color(R.attr.deckRipple))

    fun focusContent(normal: Int, nativeFocus: Boolean = false): ColorStateList =
        ColorStateList(arrayOf(if (nativeFocus) keyboardState else rotaryState, intArrayOf()), intArrayOf(onAccent, normal))

    /** The selected surface follows the original control's outline; only the dialog uses native focus. */
    fun focusButton(view: View, idle: Int, cornerDp: Int, nativeFocus: Boolean = false) {
        focusButton(view, requireNotNull(styled.getDrawable(idle)), cornerDp, nativeFocus)
    }

    private fun focusButton(view: View, idle: Drawable, cornerDp: Int, nativeFocus: Boolean = false) {
        view.defaultFocusHighlightEnabled = false
        view.background = StateListDrawable().apply {
            addState(if (nativeFocus) keyboardState else rotaryState, RippleDrawable(ripple, controlShape(cornerDp, accent), null))
            addState(intArrayOf(), idle)
        }
    }

    private fun controlShape(radiusDp: Int, fill: Int) =
        GradientDrawable().apply {
            if (radiusDp == 0) shape = GradientDrawable.OVAL
            else cornerRadius = radiusDp * styled.resources.displayMetrics.density
            setColor(fill)
        }

    private val pressTint = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()),
        intArrayOf(ripple.defaultColor, Color.TRANSPARENT),
    )

    private fun dashboardFeedback(radiusDp: Int) = RippleDrawable(
        ripple,
        controlShape(radiusDp, Color.TRANSPARENT).apply { color = pressTint },
        controlShape(radiusDp, Color.WHITE),
    )

    private fun dashboardButton(view: View, radiusDp: Int) {
        focusButton(view, dashboardFeedback(radiusDp), radiusDp)
    }

    private fun focusCover(view: View) {
        val arrow = requireNotNull(styled.getDrawable(R.drawable.ic_chev_right)).mutate().apply { setTint(onAccent) }
        val selected = LayerDrawable(arrayOf(controlShape(10, ColorUtils.setAlphaComponent(accent, 218)), arrow)).apply {
            val size = (28 * view.resources.displayMetrics.density).toInt()
            setLayerSize(1, size, size)
            setLayerGravity(1, Gravity.CENTER)
        }
        view.defaultFocusHighlightEnabled = false
        view.foreground = StateListDrawable().apply {
            addState(rotaryState, RippleDrawable(ripple, selected, null))
            addState(intArrayOf(), dashboardFeedback(10))
        }
    }

    /** Called when the theme changes or a new media view is attached, never on the playback tick. */
    fun media(view: View) {
        when (view.id) {
            R.id.dashCover -> focusCover(view)
            R.id.carMediaRoot -> view.setBackgroundColor(surface)
            R.id.carMediaCoverFrame, R.id.dashCoverFrame, R.id.dashMapUnavailable ->
                background(view, R.drawable.bg_car_media_surface)
            R.id.carMediaBack, R.id.carMediaSource, R.id.carMediaOpenOriginal -> dashboardButton(view, 12)
            R.id.dashOpenPlayer -> dashboardButton(view, 12)
            R.id.dashGoHome, R.id.dashGoWork, R.id.dashMusicApps, R.id.dashChooseNetEase, R.id.dashChooseSpotify, R.id.dashMoreMusicApps ->
                dashboardButton(view, 14)
            R.id.dashCloseMusicApps, R.id.dashPlayPause, R.id.dashPrev, R.id.dashNext -> dashboardButton(view, 0)
            R.id.carMediaPlayPause, R.id.carMediaPrevious, R.id.carMediaNext -> dashboardButton(view, 0)
        }
        when (view) {
            is TextView -> {
                // Anonymous headings and subtitles in both layout orientations retain their XML role.
                val muted = view.getTag(R.id.carMutedTextRole) as? Boolean ?: (
                    view.currentTextColor == view.context.getColor(R.color.car_text_muted)
                ).also { view.setTag(R.id.carMutedTextRole, it) }
                val normal = if (muted) mediaSecondary else text
                when (view.id) {
                    R.id.dashOpenPlayer, R.id.dashMusicApps, R.id.dashGoHome, R.id.dashGoWork -> {
                        view.setTextColor(focusContent(normal))
                        view.compoundDrawableTintList = focusContent(if (view.id == R.id.dashOpenPlayer) mediaSecondary else accent)
                    }
                    R.id.dashChooseNetEase, R.id.dashChooseSpotify, R.id.dashMoreMusicApps, R.id.carMediaSource, R.id.carMediaOpenOriginal ->
                        view.setTextColor(focusContent(normal))
                    else -> view.setTextColor(normal)
                }
            }
            is ImageView -> when (view.id) {
                R.id.carMediaPlayPause, R.id.dashPlayPause -> view.imageTintList = focusContent(accent)
                R.id.dashCloseMusicApps, R.id.dashPrev, R.id.dashNext,
                R.id.carMediaPrevious, R.id.carMediaNext, R.id.carMediaBack ->
                    view.imageTintList = focusContent(text)
            }
            is ProgressBar -> {
                view.progressTintList = ColorStateList.valueOf(accent)
                view.progressBackgroundTintList = track
            }
            is ViewGroup -> view.children.forEach(::media)
        }
    }
}
