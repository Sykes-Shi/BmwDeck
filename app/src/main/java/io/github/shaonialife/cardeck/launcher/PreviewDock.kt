package io.github.shaonialife.cardeck.launcher

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.doOnLayout
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.ui.WallpaperSelection
import io.github.shaonialife.cardeck.ui.WallpaperStore
import io.github.shaonialife.cardeck.util.Bg

/** Mirror the receiver's density and width calculation without creating or resizing any display. */
internal class PreviewDockLayout(size: PreviewScreen, percent: Int) {
    private val base = (420f * minOf(size.width, size.height) / 540f).toInt().coerceIn(120, 1680)
    private val scale = percent.coerceIn(DockPrefs.WIDTH_MIN, DockPrefs.WIDTH_MAX) / 100f
    val dpi = (base * scale).toInt().coerceAtLeast(120)
    val width = (VirtualLauncher.DOCK_WIDTH_DP * (base / 160f) * scale).toInt().coerceAtLeast((80 * scale).toInt())
    val grid = size.copy(width = size.width - width)
}

/** One pending decode at most. A later screen, size, theme or wallpaper supersedes a previous request. */
internal class PreviewBackdrop {
    private class Request(val image: ImageView, val size: PreviewScreen, val key: WallpaperSelection, val dock: PreviewDock?)
    private val main = Handler(Looper.getMainLooper())
    private var latest: Request? = null
    private var loading = false

    fun show(scene: FrameLayout, size: PreviewScreen, day: Boolean, dock: PreviewDock?) {
        val image = ImageView(scene.context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        scene.addView(image, 0, FrameLayout.LayoutParams(size.width, size.height))
        scene.doOnLayout {
            if (!scene.isAttachedToWindow) return@doOnLayout
            fun refresh() {
                if (!scene.isAttachedToWindow) return
                latest = Request(image, size, WallpaperStore.selection(day), dock)
                load()
            }
            val listener: (Long) -> Unit = { main.post { refresh() } }
            WallpaperStore.addListener(listener)
            scene.doOnDetach {
                WallpaperStore.removeListener(listener)
                if (latest?.image === image) latest = null
            }
            refresh()
        }
    }

    private fun load() {
        if (loading) return
        val request = latest ?: return
        val app = request.image.context.applicationContext
        loading = true
        Bg.run("preview-wallpaper") {
            val bitmap = runCatching {
                WallpaperStore.aspectFillCanvas(app, request.size.width, request.size.height, request.key)
            }.getOrNull()
            main.post {
                loading = false
                if (latest !== request) {
                    load()
                } else if (request.image.isAttachedToWindow && request.key == WallpaperStore.selection(request.key.day)) {
                    // WallpaperStore retains this read-only bitmap. Never blur or recycle the shared canvas.
                    request.image.setImageBitmap(bitmap)
                    request.dock?.bind(bitmap)
                }
            }
        }
    }
}

/** Phone-only sample of the applications page. No DockActivity, session commands or app launches. */
internal class PreviewDock(scene: FrameLayout, size: PreviewScreen, private val day: Boolean) {
    val layout = PreviewDockLayout(size, DockPrefs.widthPercent(scene.context))
    private val context = ContextThemeWrapper(scene.context.createConfigurationContext(
        Configuration(scene.resources.configuration).apply { densityDpi = layout.dpi },
    ), R.style.Theme_CarPlaySender)
    private val palette = ProjectedPalette(context, day)
    private val rail = LayoutInflater.from(context).inflate(R.layout.activity_dock_sidebar, scene, false) as FrameLayout
    private val wallpaper = rail.findViewById<ImageView>(R.id.dockWallpaper)
    private val glass = rail.findViewById<DockGlassView>(R.id.dockScrim)
    private val density = layout.dpi / 160f

    init {
        // The receiver always places its portrait rail on the physical left of a landscape stream.
        scene.layoutDirection = View.LAYOUT_DIRECTION_LTR
        scene.addView(rail, FrameLayout.LayoutParams(layout.width, size.height, Gravity.START))
        // Match the entire scene exactly. The rail clips just the left slice, with no second crop.
        rail.setBackgroundColor(Color.TRANSPARENT)
        wallpaper.layoutParams = FrameLayout.LayoutParams(size.width, size.height, Gravity.START)
        rail.findViewById<View>(R.id.dockDivider).setBackgroundColor(if (day) 0x33192940 else 0x38FFFFFF)
        rail.findViewById<ImageView>(R.id.dockHome).apply {
            setImageResource(R.drawable.ic_dock_dashboard)
            setColorFilter(palette.text)
            palette.background(this, R.drawable.bg_dock_control)
            contentDescription = "分屏首页示例"
        }
        val clock = rail.findViewById<TextView>(R.id.dockClock)
        val battery = rail.findViewById<TextView>(R.id.dockBatteryText)
        val bar = rail.findViewById<View>(R.id.dockBatteryBar)
        val fill = rail.findViewById<View>(R.id.dockBatteryFill)
        val designScale = layout.dpi / 420f
        clock.setTextColor(palette.text)
        clock.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f * designScale)
        battery.setTextColor(palette.text)
        battery.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f * designScale)
        val manager = context.getSystemService(BatteryManager::class.java)
        val percent = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        if (percent in 0..100) {
            battery.text = context.getString(R.string.dock_battery_percent, if (manager?.isCharging == true) "⚡" else "", percent)
            fill.setBackgroundColor(if (percent <= 20) 0xFFFF6B6B.toInt() else 0xFF34C759.toInt())
            fill.layoutParams = FrameLayout.LayoutParams(
                (bar.layoutParams.width * percent / 100).coerceAtLeast((3 * density).toInt()),
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        } else {
            battery.visibility = View.GONE
            bar.visibility = View.GONE
        }
        val ticker = object : Runnable {
            override fun run() {
                val now = System.currentTimeMillis()
                clock.text = DateFormat.format("HH:mm", now)
                clock.postDelayed(this, 60_000L - now % 60_000L + 80L)
            }
        }
        clock.doOnAttach {
            ticker.run()
            clock.doOnDetach { clock.removeCallbacks(ticker) }
        }
    }

    fun showIcons(selected: List<VirtualLauncher.AppEntry>) {
        val apps = rail.findViewById<LinearLayout>(R.id.dockApps)
        val px = (30 * density).toInt()
        val pad = (6 * density).toInt()
        for (app in selected.take(3)) {
            val icon = ImageView(context).apply {
                palette.background(this, R.drawable.bg_dock_control)
                setImageBitmap(AppIcons.rounded(app.icon, px))
                setPadding(pad, pad, pad, pad)
                contentDescription = app.label
            }
            apps.addView(icon, px + 2 * pad, px + 2 * pad)
        }
    }

    fun bind(bitmap: Bitmap?) {
        wallpaper.setImageBitmap(bitmap)
        glass.bind(bitmap, day, DockPrefs.scrimOpacity(context), DockPrefs.blur(context), bottom = false)
    }
}
