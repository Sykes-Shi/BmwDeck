package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View

/** An invented, unlabeled route. Does not launch a navigation app, read location, or fetch tiles. */
internal class IllustrationMap @JvmOverloads constructor(
    context: Context, private val day: Boolean = false,
) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val route = Path()
    private val river = Path()
    private val arrow = Path()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val u = minOf(w, h) / 440f
        canvas.drawColor(if (day) 0xffe6ecf2.toInt() else 0xff162539.toInt())
        canvas.save()
        canvas.rotate(-18f, w * .5f, h * .5f)
        p.style = Paint.Style.FILL
        p.color = if (day) 0xffbedec9.toInt() else 0xff1c4445.toInt()
        canvas.drawRoundRect(.58f * w, h * .14f, w * .84f, h * .48f, 15 * u, 15 * u, p)
        canvas.drawRoundRect(.04f * w, h * .51f, w * .28f, h * .89f, 15 * u, 15 * u, p)
        p.color = if (day) 0xffc9d8e2.toInt() else 0xff293c51.toInt()
        for (i in -10..22) {
            val x = w * i / 11f
            val y = h * i / 9f
            p.strokeWidth = (if (i % 3 == 0) 9f else 4f) * u
            canvas.drawLine(x, -w, x, h + w, p)
            canvas.drawLine(-h, y, w + h, y, p)
        }
        canvas.restore()
        p.style = Paint.Style.STROKE
        p.color = if (day) 0xffaad5f2.toInt() else 0xff174571.toInt()
        p.strokeWidth = 42f * u
        river.reset()
        river.moveTo(-20f, h * .34f)
        river.cubicTo(w * .32f, h * .24f, w * .52f, h * 1.11f, w + 40f, h * .69f)
        canvas.drawPath(river, p)
        route.reset()
        route.moveTo(w * .5f, h + 10f)
        route.lineTo(w * .5f, h * .46f)
        route.quadTo(w * .5f, h * .39f, w * .56f, h * .37f)
        route.lineTo(w * .78f, h * .29f)
        route.lineTo(w * .78f, h * .16f)
        p.strokeWidth = u * 23f
        p.color = if (day) 0xffffffff.toInt() else 0xff0b1933.toInt()
        canvas.drawPath(route, p)
        p.strokeWidth = u * 14f
        p.color = if (day) 0xff1565dd.toInt() else 0xff54adff.toInt()
        canvas.drawPath(route, p)
        p.style = Paint.Style.FILL
        p.color = 0xfffafcff.toInt()
        canvas.drawCircle(w * .78f, h * .16f, 14 * u, p)
        p.color = 0xffec575a.toInt()
        canvas.drawCircle(w * .78f, h * .16f, 10 * u, p)
        canvas.save()
        canvas.translate(w * .5f, h * .68f)
        canvas.scale(u, u)
        arrow.reset()
        arrow.moveTo(0f, -30f)
        arrow.lineTo(24f, 20f)
        arrow.lineTo(0f, 10f)
        arrow.lineTo(-24f, 20f)
        arrow.close()
        p.style = Paint.Style.FILL_AND_STROKE
        p.strokeWidth = 8f
        p.color = 0xffffffff.toInt()
        canvas.drawPath(arrow, p)
        p.style = Paint.Style.FILL
        p.color = 0xff0d63dc.toInt()
        canvas.drawPath(arrow, p)
        canvas.restore()
        p.color = if (day) 0xeeffffff.toInt() else 0xf4091426.toInt()
        val s = (minOf(w, h) / 440f).coerceAtLeast(.64f)
        canvas.drawRoundRect(16*s, 16*s, 157*s, 64*s, 20*s, 20*s, p)
        p.color = if (day) 0xff126347.toInt() else 0xff77efc7.toInt()
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = 23f*s
        canvas.drawText("示意地图", 39*s, 48*s, p)
    }
}

internal fun previewCover(): Bitmap {
    val image = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader = LinearGradient(0f,0f,0f,190f, intArrayOf(0xff234685.toInt(),0xff7dbdf4.toInt(),0xffffc8a0.toInt()),null,Shader.TileMode.CLAMP)
    canvas.drawRect(0f,0f,200f,200f,p)
    p.shader = null
    p.color = 0xffffedd1.toInt()
    canvas.drawCircle(129f,85f,33f,p)
    val ridge = Path()
    for (i in 0..2) {
        p.color = intArrayOf(0xff6183b1.toInt(),0xff315787.toInt(),0xff102c51.toInt())[i]
        val offset = 24f * i
        ridge.reset()
        ridge.moveTo(-5f,93f + offset)
        ridge.cubicTo(60f,54f + offset*2,100f,171f - offset,205f,85f + offset * 1.7f)
        ridge.lineTo(205f,205f)
        ridge.lineTo(-5f,205f)
        ridge.close()
        canvas.drawPath(ridge,p)
    }
    return image
}
