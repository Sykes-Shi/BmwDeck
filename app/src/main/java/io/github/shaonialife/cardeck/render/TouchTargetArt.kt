package io.github.shaonialife.cardeck.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/** One small texture per step, composited over the active viewport in the existing EGL pass. */
internal object TouchTargetArt {
    fun create(width: Int, height: Int, step: Int): Bitmap {
        val ratio = minOf(1f, 1280f / maxOf(width, height))
        val w = (width * ratio).toInt().coerceAtLeast(1)
        val h = (height * ratio).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(12, 23, 41))
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            color = Color.WHITE
        }
        val unit = minOf(w, h).toFloat()
        val point = TouchFit.points.getOrNull(step)
        pen.textSize = unit * .055f
        val text = if (point != null) "请点按圆心  ·  ${step + 1} / 5" else "请在手机上查看校准结果"
        canvas.drawText(text, w / 2f, h * (if (step == 4) .33f else .52f), pen)
        if (point != null) {
            val x = (point.x * w).toFloat()
            val y = (point.y * h).toFloat()
            pen.style = Paint.Style.STROKE
            pen.strokeWidth = unit * .008f
            pen.color = Color.rgb(77, 202, 255)
            canvas.drawCircle(x, y, unit * .066f, pen)
            pen.style = Paint.Style.FILL
            pen.color = Color.WHITE
            canvas.drawCircle(x, y, unit * .016f, pen)
        }
        return bitmap
    }
}
