package io.github.shaonialife.cardeck.launcher

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.media.NetEaseCarEdition
import kotlin.math.roundToInt

internal enum class DashboardMusicApp(val button: Int, val label: String, private val appPackage: String) {
    NETEASE(R.id.dashChooseNetEase, "网易云音乐", NetEaseCarEdition.MOBILE),
    SPOTIFY(R.id.dashChooseSpotify, "Spotify", "com.spotify.music");

    fun launcher(context: Context): ComponentName? {
        if (this == NETEASE) NetEaseCarEdition.launcher(context)?.let { return it }
        return context.packageManager.getLaunchIntentForPackage(appPackage)?.component?.takeIf { it.packageName == appPackage }
    }

    fun show(view: TextView, target: ComponentName?, palette: ProjectedPalette) {
        val installed = target != null
        view.text = if (installed) label else "$label\n未安装"
        view.isEnabled = installed
        view.alpha = if (installed) 1f else 0.72f
        val icon = VirtualLauncher.peekCachedApps()?.find { it.component == target }?.icon?.constantState
            ?.newDrawable(view.resources)?.mutate()
        val face: Drawable? = icon ?: view.context.getDrawable(R.drawable.ic_music_apps)?.mutate()?.apply { setTint(palette.secondary) }
        val side = (24 * view.resources.displayMetrics.density).roundToInt()
        face?.setBounds(0, 0, side, side)
        view.setCompoundDrawablesRelative(face, null, null, null)
    }
}

/** Size against the card, since the dashboard divider can move without a configuration change. */
internal fun bindMusicAppLayout(panel: View) {
    val density = panel.resources.displayMetrics.density
    val cover = panel.findViewById<View>(R.id.dashCoverFrame)
    val title = panel.findViewById<TextView>(R.id.dashMediaTitle)
    val artist = panel.findViewById<TextView>(R.id.dashMediaArtist)
    panel.addOnLayoutChangeListener { card, _, _, _, _, _, _, _, _ ->
        val side = minOf((card.width * 0.26f).toInt(), (card.height * 0.19f).toInt(), (84 * density).toInt())
        if (side > 0 && side != cover.layoutParams.width) {
            cover.layoutParams = cover.layoutParams.apply { width = side; height = side }
        }
        val titleLines = if (card.width < 220 * density && card.height < 320 * density) 1 else 2
        if (title.maxLines != titleLines) {
            title.maxLines = titleLines
            artist.maxLines = titleLines
        }
    }
    val trigger = panel.findViewById<TextView>(R.id.dashMusicApps)
    panel.findViewById<View>(R.id.dashMusicHeader).addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
        val caption = if (right - left >= 192 * density) "音乐应用" else ""
        if (trigger.text != caption) {
            trigger.text = caption
            trigger.compoundDrawablePadding = if (caption.isEmpty()) 0 else (6 * density).roundToInt()
        }
    }
    val list = panel.findViewById<LinearLayout>(R.id.dashMusicAppList)
    list.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
        val wide = right - left >= 265 * density
        val direction = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (list.tag == direction) return@addOnLayoutChangeListener
        list.tag = direction
        list.orientation = direction
        val gap = (6 * density).roundToInt()
        for (index in 0 until list.childCount) {
            val child = list.getChildAt(index)
            val lp = child.layoutParams as LinearLayout.LayoutParams
            lp.width = if (wide) 0 else LinearLayout.LayoutParams.MATCH_PARENT
            lp.weight = if (wide) 1f else 0f
            lp.marginStart = if (index > 0 && wide) gap else 0
            lp.topMargin = if (index > 0 && !wide) gap else 0
            child.layoutParams = lp
        }
    }
}
