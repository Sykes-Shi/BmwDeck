package io.github.shaonialife.cardeck.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import io.github.shaonialife.cardeck.launcher.PointerAxis

/** Light ring with a dark outline stays legible over a film or a pale results list. */
internal object CarAppPointerArt {
    val bitmap: Bitmap by lazy { paint(null) }
    val horizontal: Bitmap by lazy { paint(PointerAxis.HORIZONTAL) }
    val vertical: Bitmap by lazy { paint(PointerAxis.VERTICAL) }

    private fun paint(axis: PointerAxis?): Bitmap =
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also { image ->
            val canvas = Canvas(image)
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            for ((color, line) in listOf(Color.BLACK to 9f, Color.WHITE to 4f)) {
                pen.color = color
                pen.strokeWidth = line
                canvas.drawCircle(32f, 32f, if (axis == null) 24f else 19f, pen)
                if (axis != null) {
                    canvas.save()
                    if (axis == PointerAxis.VERTICAL) canvas.rotate(90f, 32f, 32f)
                    canvas.drawLine(11f, 25f, 4f, 32f, pen)
                    canvas.drawLine(4f, 32f, 11f, 39f, pen)
                    canvas.drawLine(53f, 25f, 60f, 32f, pen)
                    canvas.drawLine(60f, 32f, 53f, 39f, pen)
                    canvas.restore()
                }
                canvas.drawLine(25f, 32f, 39f, 32f, pen)
                canvas.drawLine(32f, 25f, 32f, 39f, pen)
            }
        }
}
