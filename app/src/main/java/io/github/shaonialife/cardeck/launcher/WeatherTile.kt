package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal class WeatherTile(context: Context) : WidgetTile(context) {
    private var weather = WidgetWeatherState()
    private var setup = false
    private val ridge = Path()
    private val hour = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

    fun show(value: WidgetWeatherState) {
        weather = value
        setup = false
        contentDescription = if (value.city.isEmpty()) "请在手机偏好中选择天气城市" else
            listOfNotNull(value.city, value.temp?.let { "$it 摄氏度" }, weatherDescription(value.code), value.status,
                "点按刷新天气").filter(String::isNotEmpty).joinToString("，")
        invalidate()
    }

    fun explainSetup() {
        setup = true
        invalidate()
    }

    override fun drawFace(canvas: Canvas) {
        val code = weather.code
        val overcast = code != null && code >= 3
        drawSky(canvas, overcast)
        val margin = 28f
        val city = weather.city
        val temp = weather.temp
        label(canvas, city.ifEmpty { "天气" }, margin, h * .15f, 26f, Color.WHITE, medium, Paint.Align.LEFT, w * .6f)
        if (city.isEmpty()) {
            label(canvas, if (setup) "天气城市" else "选择城市", margin, h * .42f, 36f,
                Color.WHITE, medium, Paint.Align.LEFT)
            label(canvas, "手机偏好 → 首页小组件", margin, h * .58f, 19f, Color.WHITE, regular, Paint.Align.LEFT, w - margin * 2)
            return
        }
        if (temp == null) {
            label(canvas, weather.status.ifBlank { "待更新" }, margin, h * .43f, 36f, Color.WHITE, medium, Paint.Align.LEFT)
            label(canvas, "点按刷新天气", margin, h * .6f, 19f, Color.WHITE, regular, Paint.Align.LEFT)
        } else {
            label(canvas, "$temp°", margin - 4f, h * .374f, 94f, Color.WHITE, regular, Paint.Align.LEFT, w * .71f)
            label(canvas, weatherDescription(code), margin, h * .59f, 25f, Color.WHITE, medium, Paint.Align.LEFT)
            label(canvas, "最高 ${weather.high}°   最低 ${weather.low}°", margin, h * .706f,
                20f, Color.WHITE, medium, Paint.Align.LEFT, w - 2 * margin)
        }
        label(canvas, "Open-Meteo.com", margin, h * .905f, 13.8f, 0xe6ffffff.toInt(), regular, Paint.Align.LEFT)
        val time = if (weather.updatedAt > 0) hour.format(Instant.ofEpochMilli(weather.updatedAt).atZone(ZoneId.systemDefault())) else ""
        val status = listOf(weather.status, time).filter { it.isNotEmpty() }.joinToString(" ")
        label(canvas, status, w - margin, h * .905f, 15f, Color.WHITE, regular, Paint.Align.RIGHT, w * .39f)
    }

    private fun drawSky(canvas: Canvas, cloudy: Boolean) {
        val sky = when {
            !day -> intArrayOf(0xff0b1b3b.toInt(), 0xff204877.toInt(), 0xff8f97be.toInt())
            cloudy -> intArrayOf(0xff385575.toInt(), 0xff547797.toInt(), 0xffc0dae2.toInt())
            else -> intArrayOf(0xff0056a7.toInt(), 0xff2782c8.toInt(), 0xff9adde9.toInt())
        }
        paint.shader = LinearGradient(w * .2f, 0f, w * .7f, h * .91f, sky, null, Shader.TileMode.CLAMP)
        paint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        val x = w - 64f
        val y = h * .235f
        if (!day && !cloudy) {
            for (i in 1..25) {
                paint.color = if (i % 3 == 0) 0x99ffffff.toInt() else 0x59ffffff
                canvas.drawCircle((i * 137f % w), (i * 57f % (h * .55f)), if (i % 4 == 0) 1.5f else .8f, paint)
            }
        }
        if (!cloudy) {
            val glow = if (day) 0x88ffe9af.toInt() else 0x6071bcff
            paint.shader = RadialGradient(x, y, 91f, glow, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, 91f, paint)
            paint.shader = null
            paint.color = if (day) 0xffffdf84.toInt() else 0xffeef7ff.toInt()
            canvas.drawCircle(x, y, 26f, paint)
            if (!day) {
                paint.color = 0xff173961.toInt()
                canvas.drawCircle(x + 11, y - 8, 21f, paint)
            }
        }
        val code = weather.code ?: 0
        if (code > 0) {
            val cx = if (cloudy) x - 10 else x - 16
            val cy = if (cloudy) y else y + 20
            paint.color = 0xffecf6ff.toInt()
            canvas.drawCircle(cx - 20, cy + 2, 14f, paint)
            canvas.drawCircle(cx - 3, cy - 6, 21f, paint)
            canvas.drawCircle(cx + 19, cy, 16f, paint)
            canvas.drawRect(cx - 20, cy, cx + 19, cy + 16, paint)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 3f
            when (code) {
                45, 48 -> for (i in 0..1) canvas.drawLine(cx - 23, cy + 25 + i * 8, cx + 23, cy + 25 + i * 8, paint)
                in 71..77, 85, 86 -> for (i in -1..1) canvas.drawCircle(cx + 16 * i, cy + 28, 3f, paint)
                in 51..99 -> for (i in -1..1) canvas.drawLine(cx + 15 * i, cy + 25, cx + 15 * i - 4, cy + 35, paint)
            }
        }
        canvas.save()
        canvas.scale(w / 320f, h / 320f)
        mountain(canvas, 0x4053769c) {
            moveTo(0f, 235f)
            lineTo(64f, 213f)
            lineTo(103f, 230f)
            lineTo(217f, 181f)
            lineTo(240f, 189f)
            lineTo(287f, 147f)
            lineTo(320f, 154f)
        }
        mountain(canvas, 0x7040638e) {
            moveTo(0f, 223f)
            lineTo(65f, 243f)
            lineTo(127f, 236f)
            lineTo(166f, 251f)
            lineTo(279f, 190f)
            lineTo(320f, 203f)
        }
        mountain(canvas, 0x94173560.toInt()) {
            moveTo(0f, 246f)
            cubicTo(123f, 257f, 150f, 284f, 320f, 213f)
        }
        canvas.restore()
        paint.shader = LinearGradient(0f, h * .35f, 0f, h, 0x00162f52, 0x9d0a2445.toInt(), Shader.TileMode.CLAMP)
        paint.alpha = 255
        canvas.drawRect(0f, h * .35f, w, h, paint)
        paint.shader = null
    }

    private inline fun mountain(canvas: Canvas, tint: Int, points: Path.() -> Unit) {
        ridge.rewind()
        ridge.points()
        ridge.lineTo(320f, 320f)
        ridge.lineTo(0f, 320f)
        ridge.close()
        paint.color = tint
        canvas.drawPath(ridge, paint)
    }
}
