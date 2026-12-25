package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal class ClockTile(context: Context) : WidgetTile(context) {
    private val formatter = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
    private val date = DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA)
    var digital = false
    var time: LocalDateTime = LocalDateTime.now()
        private set
    private var digits = formatter.format(time)
    private var detail = date.format(time)

    fun showTime(now: LocalDateTime) {
        if (time.toLocalDate() != now.toLocalDate()) detail = date.format(now)
        time = now
        digits = formatter.format(now)
        contentDescription = "$digits，点按切换表盘"
        invalidate()
    }

    override fun drawFace(canvas: Canvas) {
        surface(canvas)
        val cx = w / 2
        val cy = h / 2
        if (digital) {
            label(canvas, digits, cx, cy - 18f, 112f, ink, light, maxWidth = w - 42f)
            label(canvas, detail, cx, cy + 59f, 22f, blue, medium)
            return
        }
        canvas.save()
        canvas.translate(cx, cy)
        paint.color = if (day) 0xfaffffff.toInt() else 0xff091321.toInt()
        canvas.drawCircle(0f, 0f, 144f, paint)
        paint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 60) {
            val major = i % 5 == 0
            paint.color = if (major) ink else muted
            paint.strokeWidth = if (major) 3.6f else 1.6f
            canvas.drawLine(0f, -135f, 0f, if (major) -123f else -130f, paint)
            canvas.rotate(6f)
        }
        for (number in 1..12) {
            val angle = Math.toRadians(number * 30.0)
            val x = (Math.sin(angle) * 101).toFloat()
            val y = (-Math.cos(angle) * 101).toFloat()
            label(canvas, number.toString(), x, y, 26f, ink, medium)
        }
        val seconds = time.second.toFloat()
        val minutes = time.minute + seconds / 60f
        hand(canvas, (time.hour % 12) * 30f + minutes / 2f, 65f, 10f, ink)
        hand(canvas, minutes * 6f, 106f, 7f, ink)
        hand(canvas, seconds * 6f, 119f, 2.8f, blue, 25f)
        canvas.drawCircle(0f, 0f, 6.4f, paint)
        paint.color = if (day) 0xffffffff.toInt() else 0xff071322.toInt()
        canvas.drawCircle(0f, 0f, 2.5f, paint)
        canvas.restore()
    }

    private fun hand(canvas: Canvas, degrees: Float, length: Float, stroke: Float, tint: Int, tail: Float = 6f) {
        canvas.save()
        canvas.rotate(degrees)
        paint.color = tint
        paint.strokeWidth = stroke
        canvas.drawLine(0f, tail, 0f, -length, paint)
        canvas.restore()
    }
}

internal class DatePhotoTile(context: Context) : WidgetTile(context) {
    private var today = LocalDate.now()
    private var cells = monthCells(today)
    private var month = true
    private var photo: Bitmap? = null
    private var fit = false
    private val destination = RectF()
    private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.CHINA)
    private val coral get() = if (day) 0xffcf353b.toInt() else 0xffff827b.toInt()

    fun setToday(date: LocalDate) {
        if (date != today) {
            today = date
            cells = monthCells(today)
        }
        refreshLabel()
    }

    fun toggleMonth() {
        month = !month
        refreshLabel()
    }

    fun toggleFit() {
        fit = !fit
        invalidate()
    }

    fun setImage(bitmap: Bitmap?) {
        photo = bitmap
        refreshLabel()
    }

    private fun refreshLabel() {
        contentDescription = if (photo != null) "相册" else
            "${today.monthValue}月${today.dayOfMonth}日 ${weekday.format(today)}，点按切换日历视图"
        invalidate()
    }

    override fun drawFace(canvas: Canvas) {
        val image = photo
        if (image != null) {
            val sx = w / image.width
            val sy = h / image.height
            val scale = if (fit) minOf(sx, sy) else maxOf(sx, sy)
            val dx = (w - image.width * scale) * 0.5f
            val dy = (h - image.height * scale) * 0.5f
            destination.set(dx, dy, w - dx, h - dy)
            canvas.drawColor(0xff101b2a.toInt())
            paint.alpha = 255
            canvas.drawBitmap(image, null, destination, paint)
            return
        }
        surface(canvas)
        if (!month) {
            label(canvas, "${today.year}年${today.monthValue}月", w / 2, h * .18f, 24f, muted, medium)
            label(canvas, today.dayOfMonth.toString(), w / 2, h * .50f, 156f, ink, light)
            label(canvas, weekday.format(today), w / 2, h * .816f, 32f, coral, medium)
            return
        }
        label(canvas, "${today.monthValue}月", 26f, h * .135f, 31f, coral, medium, Paint.Align.LEFT)
        label(canvas, today.year.toString(), w - 26f, h * .139f, 23f, muted, medium, Paint.Align.RIGHT)
        val pitch = (w - 42f) / 7
        fun x(column: Int) = 21f + pitch * (column + .5f)
        for (i in 0..6) {
            label(canvas, "一二三四五六日"[i].toString(), x(i), h * .268f, 17.5f, muted, medium)
        }
        val rows = (cells.size / 7).coerceAtLeast(5)
        val step = h * .605f / rows
        cells.forEachIndexed { index, number ->
            if (number == null) return@forEachIndexed
            val cx = x(index % 7)
            val cy = h * .335f + (index / 7 + .5f) * step
            val selected = number == today.dayOfMonth
            if (selected) {
                paint.color = 0xffe5434c.toInt()
                canvas.drawCircle(cx, cy, minOf(pitch, step) * .49f, paint)
            }
            val tint = when {
                selected -> 0xffffffff.toInt()
                index % 7 >= 5 -> muted
                else -> ink
            }
            label(canvas, number.toString(), cx, cy, minOf(22f, step * .64f), tint, medium)
        }
    }
}
