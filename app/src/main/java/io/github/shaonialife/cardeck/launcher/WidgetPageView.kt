package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.widget.FrameLayout
import io.github.shaonialife.cardeck.util.Bg
import java.time.LocalDateTime

internal class WidgetPageView @JvmOverloads constructor(
    context: Context,
    private val preview: PreviewWidgetStyle? = null,
) : FrameLayout(context) {
    private val clock = ClockTile(context)
    private val weather = WeatherTile(context)
    private val last = DatePhotoTile(context)
    private val cards = listOf(clock, weather, last)
    private val railListener: () -> Unit = { post { if (isAttachedToWindow) requestLayout() } }
    private var measuredCards = emptyList<WidgetBounds>()
    private val prefs = WidgetAlbum.preferences(context)
    private var requested = false
    private var active = false
    private var photoRevision = 0
    private var photoIndex = 0
    private var lastMinute = -1L
    private val albumListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            WidgetAlbum.DIGITAL -> updateClock()
            WidgetAlbum.FILES, WidgetAlbum.SHOW, null -> {
                photoIndex = 0
                showPhoto()
            }
        }
    }
    private val cityListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "city") updateWeather(false)
    }
    private val rotate = Runnable { nextPhoto() }
    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            val now = System.currentTimeMillis()
            clock.showTime(LocalDateTime.now())
            if (now / 60_000L != lastMinute) {
                lastMinute = now / 60_000L
                last.setToday(clock.time.toLocalDate())
                updateWeather(false)
            }
            val interval = if (clock.digital) 60_000L else 1_000L
            postDelayed(this, interval - now % interval + 15L)
        }
    }

    init {
        cards.forEach { addView(it) }
        clock.setOnClickListener {
            if (preview != null) {
                preview.onClock()
                return@setOnClickListener
            }
            prefs.edit().putBoolean(WidgetAlbum.DIGITAL, !clock.digital).apply()
        }
        if (preview == null) weather.setOnClickListener { updateWeather(true) }
        last.setOnClickListener {
            if (WidgetAlbum.showing(context) && WidgetAlbum.files(context).size > 1) nextPhoto()
            else if (WidgetAlbum.showing(context)) last.toggleFit()
            else last.toggleMonth()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        val open = preview == null && VirtualLauncher.widgetRailExpanded
        val bottom = preview == null && VirtualLauncher.dockAtBottom
        val leftInset = if (open && !bottom) (VirtualLauncher.dockWidthPx.toLong() * width /
            VirtualLauncher.streamWidthPx.coerceAtLeast(1)).toInt() else 0
        val bottomInset = if (open && bottom) (VirtualLauncher.dockHeightPx.toLong() * height /
            VirtualLauncher.streamHeightPx.coerceAtLeast(1)).toInt() else 0
        measuredCards = widgetBounds(width, height, (18 * resources.displayMetrics.density).toInt(), leftInset, bottomInset)
        measuredCards.forEachIndexed { index, b ->
            cards[index].measure(MeasureSpec.makeMeasureSpec(b.width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(b.height, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        measuredCards.forEachIndexed { index, b -> cards[index].layout(b.x, b.y, b.x + b.width, b.y + b.height) }
    }

    fun refreshAppearance() {
        val day = preview?.day ?: CarAppearance.isDay(context)
        cards.forEach { it.day = day }
    }

    fun setPageVisible(visible: Boolean) {
        requested = visible
        updateActivity()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (preview == null) VirtualLauncher.addWidgetRailListener(railListener)
        requestLayout()
        updateActivity()
    }

    override fun onDetachedFromWindow() {
        if (preview == null) VirtualLauncher.removeWidgetRailListener(railListener)
        stop()
        super.onDetachedFromWindow()
    }

    private fun updateActivity() {
        if (!requested) stop()
        else if (isAttachedToWindow && !active) {
            active = true
            refreshAppearance()
            prefs.registerOnSharedPreferenceChangeListener(albumListener)
            WidgetWeather.preferences(context).registerOnSharedPreferenceChangeListener(cityListener)
            lastMinute = -1L
            updateClock()
            showPhoto()
        }
    }

    private fun stop() {
        if (!active) return
        active = false
        prefs.unregisterOnSharedPreferenceChangeListener(albumListener)
        WidgetWeather.preferences(context).unregisterOnSharedPreferenceChangeListener(cityListener)
        removeCallbacks(tick)
        removeCallbacks(rotate)
        photoRevision++
        last.setImage(null)
    }

    private fun updateClock() {
        clock.digital = preview?.digital ?: prefs.getBoolean(WidgetAlbum.DIGITAL, false)
        removeCallbacks(tick)
        tick.run()
    }

    private fun updateWeather(force: Boolean) {
        if (!active) return
        val initial = WidgetWeather.cached(context)
        weather.show(initial)
        if (preview != null) return // Local cache only: never start a weather request from the phone preview.
        if (initial.city.isEmpty()) {
            if (force) weather.explainSetup()
            return
        }
        if (force) weather.show(initial.copy(status = "更新中"))
        WidgetWeather.refresh(context, force) { if (active) weather.show(it) }
    }

    private fun nextPhoto() {
        photoIndex++
        showPhoto()
    }

    private fun showPhoto() {
        removeCallbacks(rotate)
        val revision = ++photoRevision
        val files = WidgetAlbum.files(context)
        if (!active || files.isEmpty() || !WidgetAlbum.showing(context)) {
            last.setImage(null)
            return
        }
        photoIndex %= files.size
        val name = files[photoIndex]
        val app = context.applicationContext
        Bg.run("widget-image") {
            val bitmap = WidgetAlbum.load(app, name)
            post {
                if (revision == photoRevision && active) {
                    last.setImage(bitmap)
                    if (files.size > 1) postDelayed(rotate, 30_000L)
                }
            }
        }
    }
}

/** Draw in a square design space, extending the background rather than stretching the dial. */
internal abstract class WidgetTile(context: Context) : View(context) {
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    protected val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    protected val regular = Typeface.create("sans-serif", Typeface.NORMAL)
    protected val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    protected val ink get() = if (day) 0xff12243a.toInt() else 0xfff6f9ff.toInt()
    protected val muted get() = if (day) 0xff526984.toInt() else 0xffadbed3.toInt()
    protected val blue get() = if (day) 0xff0064ce.toInt() else 0xff69bbff.toInt()
    var day = CarAppearance.isDay(context)
        set(value) {
            field = value
            invalidate()
        }
    private val area = RectF()
    private val clip = android.graphics.Path()
    private var scale = 1f
    protected val w get() = area.width()
    protected val h get() = area.height()

    override fun onSizeChanged(width: Int, height: Int, oldw: Int, oldh: Int) {
        scale = minOf(width, height).coerceAtLeast(1) / 320f
        area.set(0f, 0f, width / scale, height / scale)
        clip.reset()
        clip.addRoundRect(area, 38f, 38f, android.graphics.Path.Direction.CW)
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    final override fun onDraw(canvas: Canvas) {
        val save = canvas.save()
        canvas.scale(scale, scale)
        canvas.clipPath(clip)
        drawFace(canvas)
        if (isPressed) canvas.drawColor(0x26ffffff)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = if (isActivated || isFocused) 11f else 2f
        paint.color = when {
            isActivated || isFocused -> if (day) 0xff0069e8.toInt() else 0xff9bd6ff.toInt()
            day -> 0x6fffffff
            else -> 0x32ffffff
        }
        canvas.drawRoundRect(area, 38f, 38f, paint)
        paint.style = Paint.Style.FILL
        canvas.restoreToCount(save)
    }

    protected abstract fun drawFace(canvas: Canvas)

    protected fun surface(canvas: Canvas) {
        val start = if (day) 0xfffcfdff else 0xff26364c
        val end = if (day) 0xffe4eef9 else 0xff0b1220
        paint.shader = LinearGradient(0f, 0f, w * 0.6f, h, start.toInt(), end.toInt(), Shader.TileMode.CLAMP)
        paint.alpha = 248
        canvas.drawRect(area, paint)
        paint.shader = null
        paint.alpha = 255
    }

    protected fun label(canvas: Canvas, value: String, x: Float, y: Float, size: Float,
                        color: Int, font: Typeface = regular, align: Paint.Align = Paint.Align.CENTER, maxWidth: Float = w) {
        paint.typeface = font
        paint.color = color
        paint.textAlign = align
        paint.textSize = size
        val measured = paint.measureText(value)
        if (measured > maxWidth) paint.textSize = size * maxWidth / measured
        canvas.drawText(value, x, y - (paint.ascent() + paint.descent()) * 0.5f, paint)
    }
}
