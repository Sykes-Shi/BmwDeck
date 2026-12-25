package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.render.CARD_MARGIN_PX
import io.github.shaonialife.cardeck.render.DASH_GAP_PX
import kotlin.math.roundToInt

/** Measure the deck at the requested logical resolution; Android inverts this scale for touch. */
internal class PreviewStage @JvmOverloads constructor(
    context: Context, private val size: PreviewScreen = PreviewScreen(1280, 480),
) : FrameLayout(context) {
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val scale = size.scaleTo(width, height)
        getChildAt(0)?.apply {
            pivotX = 0f
            pivotY = 0f
            scaleX = scale
            scaleY = scale
            val x = ((r - l - size.width * scale) / 2).roundToInt()
            val y = ((b - t - size.height * scale) / 2).roundToInt()
            layout(x, y, x + size.width, y + size.height)
        }
    }
}

internal class PreviewDashboard @JvmOverloads constructor(
    context: Context,
    private val size: PreviewScreen = PreviewScreen(1280, 480),
    private val palette: ProjectedPalette = ProjectedPalette(context, false),
    initial: Float = VirtualLauncher.DASH_SPLIT_DEFAULT_FRACTION,
    private val update: (Float) -> Unit = {},
) : FrameLayout(context) {
    private var fraction = initial
    private val map = IllustrationMap(context, palette.day)
    private val panel = LayoutInflater.from(context).inflate(R.layout.view_dashboard, this, false)
    private val handle = FrameLayout(context)
    private var anchor = 0f
    private var origin = 0f
    private var moved = false

    init {
        for (card in listOf(map, panel)) {
            addView(card)
            card.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, CARD_MARGIN_PX * 1.4f)
                }
            }
            card.clipToOutline = true
        }
        // Real card resources, typography and glass. No media listener, app launch or transport.
        val music = panel.findViewById<View>(R.id.dashMediaCard)
        palette.media(music)
        MediaBackdrop(panel.findViewById(R.id.dashArtworkBackdrop)).bind(true, 0xff254a76.toInt(), 0xff5588cc.toInt(), palette)
        panel.findViewById<View>(R.id.dashScrim).visibility = GONE
        panel.findViewById<TextView>(R.id.dashMediaTitle).setText(R.string.preview_song)
        panel.findViewById<TextView>(R.id.dashMediaArtist).setText(R.string.preview_artist)
        panel.findViewById<TextView>(R.id.dashMediaTime).setText(R.string.preview_time)
        panel.findViewById<ProgressBar>(R.id.dashMediaProgress).apply { visibility = VISIBLE; progress = 390 }
        panel.findViewById<DashboardLyricsView>(R.id.dashMediaLyrics)
            .showExcerpt(context.getString(R.string.preview_lines), palette.mediaSecondary)
        panel.findViewById<ImageView>(R.id.dashCover).apply {
            visibility = VISIBLE
            setImageBitmap(previewCover())
        }
        panel.findViewById<ImageView>(R.id.dashPlayPause).setImageResource(R.drawable.ic_media_pause)
        panel.findViewById<View>(R.id.dashNavigationActions).visibility =
            if (DefaultMapPrefs.resolve(context)?.packageName == BaiduCruise.PACKAGE) VISIBLE else GONE
        disableActions(panel)
        handle.id = R.id.previewSplit
        handle.contentDescription = "拖动调整地图与音乐比例，点按均分"
        handle.isFocusable = true
        handle.addView(View(context).apply {
            background = GradientDrawable().apply { cornerRadius = 9f; setColor(palette.accent) }
        }, LayoutParams(7, (size.height * 0.18f).roundToInt(), Gravity.CENTER))
        handle.setOnClickListener { setRatio(0.5f) }
        addView(handle)
    }

    private fun disableActions(v: View) {
        v.isClickable = false
        v.isFocusable = false
        if (v is ViewGroup) for (i in 0 until v.childCount) disableActions(v.getChildAt(i))
    }

    fun setRatio(value: Float) {
        if (value == fraction) return
        fraction = value
        requestLayout()
        update(value)
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(size.width, size.height)
        val geom = VirtualLauncher.dashSplitGeom(size.width, fraction)
        fun exact(px: Int) = MeasureSpec.makeMeasureSpec(px.coerceAtLeast(1), MeasureSpec.EXACTLY)
        val height = exact(size.height - 2 * CARD_MARGIN_PX)
        map.measure(exact(geom.tileLen), height)
        panel.measure(exact(size.width - geom.otherStart.toInt() - CARD_MARGIN_PX), height)
        handle.measure(exact((size.height / 6).coerceIn(68, 188)), height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val geom = VirtualLauncher.dashSplitGeom(size.width, fraction)
        fun position(v: View, x: Int) = v.layout(x, CARD_MARGIN_PX, x + v.measuredWidth, size.height - CARD_MARGIN_PX)
        position(map, CARD_MARGIN_PX)
        position(panel, geom.otherStart.toInt())
        position(handle, geom.splitCenter.toInt() - handle.measuredWidth / 2)
    }

    // Parent coordinates stay fixed while the handle moves. Ignore the letterbox and adjacent cards.
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN || event.x < handle.left || event.x > handle.right) return false
        anchor = event.x
        origin = fraction
        moved = false
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return event.x >= handle.left && event.x <= handle.right
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val delta = event.x - anchor
                if (kotlin.math.abs(delta) > 6f) moved = true
                if (moved) {
                    val usable = size.width - 2 * CARD_MARGIN_PX - DASH_GAP_PX
                    setRatio(previewFraction(origin, delta, usable))
                } else if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
            MotionEvent.ACTION_CANCEL -> setRatio(origin)
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return handle.performClick()
    }
}

internal fun previewGrid(
    context: Context, size: PreviewScreen, palette: ProjectedPalette, apps: List<VirtualLauncher.AppEntry>, page: Int,
): GridLayout {
    val inflater = LayoutInflater.from(context)
    val grid = inflater.inflate(R.layout.item_grid_page, FrameLayout(context), false) as GridLayout
    grid.columnCount = 4
    grid.rowCount = 3
    val density = size.dpi / 160f
    val w = (size.width - (20 * density).toInt()) / 4
    val h = (size.height - (50 * density).toInt()) / 3
    val iconPx = minOf((h * 0.63f).toInt(), (w * 0.72f).toInt())
    for (i in page * 12 until minOf(page * 12 + 12, apps.size + 1)) {
        val cell = inflater.inflate(R.layout.item_app_cell, grid, false)
        val label = cell.findViewById<TextView>(R.id.cellLabel)
        val icon = cell.findViewById<ImageView>(R.id.cellIcon)
        icon.layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
        palette.appCell(cell, label)
        if (i == 0) {
            icon.setImageResource(R.drawable.ic_app_settings)
            label.setText(R.string.car_settings)
        } else {
            val entry = apps[i - 1]
            label.text = entry.label
            icon.setImageBitmap(AppIcons.rounded(entry.icon, iconPx))
        }
        cell.isClickable = false
        cell.isFocusable = false
        grid.addView(cell, GridLayout.LayoutParams().apply { width = w; height = h })
    }
    return grid
}
