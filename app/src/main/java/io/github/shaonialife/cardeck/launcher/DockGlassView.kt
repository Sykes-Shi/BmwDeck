package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import kotlin.math.roundToInt

/** Drawn above the original stream wallpaper, below (and independent of) all dock controls. */
internal class DockGlassView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private var wallpaper: Bitmap? = null
    private var day = false
    private var scrim = DockPrefs.DEFAULT_SCRIM
    private var blur = DockPrefs.DEFAULT_BLUR
    private var bottom = false
    private val bounds = RectF()
    private val rim = RectF()
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var radius = 0f
    private var strip: RenderNode? = null

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (bounds.isEmpty) outline.setEmpty()
                else outline.setRoundRect(
                    bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt(), radius,
                )
            }
        }
        clipToOutline = true
    }

    fun bind(bitmap: Bitmap?, day: Boolean, scrim: Int, blur: Int, bottom: Boolean) {
        if (wallpaper === bitmap && this.day == day && this.scrim == scrim &&
            this.blur == blur && this.bottom == bottom
        ) return
        val sampleChanged = wallpaper !== bitmap || this.blur != blur || this.bottom != bottom
        wallpaper = bitmap
        this.day = day
        this.scrim = scrim
        this.blur = blur
        this.bottom = bottom
        updateGlass(sampleChanged)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateGlass(true)

    override fun onDetachedFromWindow() {
        strip = null
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (strip == null) updateGlass(true)
    }

    private fun updateGlass(sampleChanged: Boolean) {
        if (width <= 0 || height <= 0) return
        val glass = DockGlass.style(width, height, bottom, day, scrim, blur)
        val x = glass.insetX.roundToInt().toFloat()
        val y = glass.insetY.roundToInt().toFloat()
        bounds.set(x, y, width - x, height - y)
        radius = glass.radius
        rim.set(bounds)
        rim.inset(glass.stroke / 2f, glass.stroke / 2f)
        edge.strokeWidth = glass.stroke
        val tint = if (day) Color.rgb(250, 253, 255) else Color.rgb(8, 18, 36)
        fun tinted(alpha: Int) = (tint and 0xFFFFFF) or (alpha shl 24)
        val ends = tinted(glass.edgeAlpha)
        val center = tinted(glass.middleAlpha)
        wash.shader = LinearGradient(
            bounds.left, bounds.top, bounds.right, bounds.bottom,
            intArrayOf(ends, center, center, ends), floatArrayOf(0f, .32f, .68f, 1f), Shader.TileMode.CLAMP,
        )
        edge.shader = LinearGradient(
            bounds.left, bounds.top, bounds.right, bounds.bottom,
            if (day) 0xE6FFFFFF.toInt() else 0x80FFFFFF.toInt(),
            if (day) 0x50829AB1 else 0x398CB5DB, Shader.TileMode.CLAMP,
        )
        if (sampleChanged) strip = wallpaper?.let { blurredStrip(it, glass) }
        invalidateOutline()
        invalidate()
    }

    private fun blurredStrip(bitmap: Bitmap, glass: DockGlass): RenderNode? {
        val area = glass.sample(width, height, bitmap.width, bitmap.height, bottom) ?: return null
        val node = RenderNode("DockGlass")
        node.setPosition(0, area.dstY, area.width, area.dstY + area.height)
        node.setRenderEffect(RenderEffect.createBlurEffect(glass.blurPx, glass.blurPx, Shader.TileMode.CLAMP))
        val canvas = node.beginRecording(area.width, area.height)
        try {
            canvas.drawBitmap(
                bitmap, Rect(0, area.srcY, area.width, area.srcY + area.height),
                Rect(0, 0, area.width, area.height), null,
            )
        } finally {
            node.endRecording()
        }
        return node
    }

    override fun onDraw(canvas: Canvas) {
        // No offscreen bitmap allocation on clock/selection updates. Software keeps the translucent tint.
        if (canvas.isHardwareAccelerated) {
            strip?.let { if (it.hasDisplayList()) canvas.drawRenderNode(it) }
        }
        canvas.drawRoundRect(bounds, radius, radius, wash)
        val inner = (radius - edge.strokeWidth / 2f).coerceAtLeast(0f)
        canvas.drawRoundRect(rim, inner, inner, edge)
    }
}
