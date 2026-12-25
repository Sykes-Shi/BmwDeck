package io.github.shaonialife.cardeck.render

import io.github.shaonialife.cardeck.projectionHistoryKey
import kotlin.math.abs

/** Keep screen modes distinct, even on a receiver switching from half to full width. */
internal data class PictureScreen(val car: String, val width: Int, val height: Int) {
    val dimensions get() = "${width}×$height"
    val key get() = "$car/$dimensions"

    companion object {
        fun of(observed: String?, selected: String?, width: Int, height: Int): PictureScreen? {
            if (width !in 1..32768 || height !in 1..32768) return null
            val peer = projectionHistoryKey(observed) ?: return null
            if (selected != null && projectionHistoryKey(selected) != peer) return null
            return PictureScreen(peer, width, height)
        }
    }
}

internal data class PicturePoint(val x: Double, val y: Double)

/** Raw receiver coordinates -> declared display coordinates. Apply before safe-area clipping. */
internal data class TouchFit(val ax: Double, val bx: Double, val ay: Double, val by: Double) {
    fun sane() = ax in .8..1.25 && ay in .8..1.25 && abs(bx) <= .15 && abs(by) <= .15
    fun corrected(p: PicturePoint) = PicturePoint(p.x * ax + bx, p.y * ay + by)

    companion object {
        val points = listOf(
            PicturePoint(.12, .14), PicturePoint(.88, .14),
            PicturePoint(.88, .86), PicturePoint(.12, .86), PicturePoint(.5, .5),
        )

        fun targets(screen: PictureScreen, area: ProjectionArea?): List<PicturePoint> {
            if (area == null) return points
            return points.map {
                PicturePoint((area.left + it.x * area.width) / screen.width, (area.top + it.y * area.height) / screen.height)
            }
        }

        // The first four samples establish the transform. The fifth independently checks the center.
        fun estimate(raw: List<PicturePoint>, targets: List<PicturePoint>): TouchFit? {
            if (raw.size != points.size || targets.size != points.size) return null
            if (raw.any { it.x !in 0.0..1.0 || it.y !in 0.0..1.0 }) return null
            fun axis(value: (PicturePoint) -> Double): Pair<Double, Double> {
                val x = raw.take(4).map(value)
                val y = targets.take(4).map(value)
                val mx = x.average()
                val my = y.average()
                val a = x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / x.sumOf { (it - mx) * (it - mx) }
                return a to (my - a * mx)
            }
            val (ax, bx) = axis { it.x }
            val (ay, by) = axis { it.y }
            val fit = TouchFit(ax, bx, ay, by)
            if (!fit.sane()) return null
            return fit.takeIf { raw.indices.all { i ->
                val p = fit.corrected(raw[i])
                abs(p.x - targets[i].x) <= .024 && abs(p.y - targets[i].y) <= .036
            } }
        }
    }
}

internal data class CarPicture(
    val scale: Int, val fps: Int,
    // null follows the car's existing adaptation, including GT5 and universal area settings.
    val area: ProjectionAreaMode? = null,
    val fit: TouchFit? = null,
    val fitArea: String = "",
) {
    fun changeArea(next: ProjectionAreaMode?) = if (area == next) this else copy(area = next, fit = null, fitArea = "")
    fun atGeometry(signature: String) = if (fit == null || fitArea == signature) this else copy(fit = null, fitArea = "")

    /** Recovery keeps the effective area even if the adaptation profile changes later. */
    fun confirmed(fallback: ProjectionAreaMode) = copy(area = area ?: fallback)
    fun geometryMatches(next: CarPicture) = scale == next.scale && fps == next.fps && area == next.area

    fun encode() = listOf(scale, fps, area?.name ?: "AUTO", fitArea.ifBlank { "-" },
        fit?.let { "${it.ax},${it.bx},${it.ay},${it.by}" } ?: "-").joinToString("|")

    companion object {
        fun decode(raw: String?): CarPicture? {
            val fields = raw?.split('|')?.takeIf { it.size == 5 } ?: return null
            val scale = fields[0].toIntOrNull()?.takeIf { it in 30..160 } ?: return null
            val fps = fields[1].toIntOrNull()?.takeIf { it == 30 || it == 60 } ?: return null
            val area = if (fields[2] == "AUTO") null else {
                ProjectionAreaMode.entries.find { it.name == fields[2] } ?: return null
            }
            val fit = if (fields[4] == "-") null else {
                val parts = fields[4].split(',').takeIf { it.size == 4 }?.map { it.toDoubleOrNull() ?: return null } ?: return null
                TouchFit(parts[0], parts[1], parts[2], parts[3]).takeIf { it.sane() } ?: return null
            }
            return CarPicture(scale, fps, area, fit, if (fit == null) "" else fields[3])
        }
    }
}

internal data class PictureGeometry(val screen: PictureScreen, val reported: ProjectionArea?, val fallback: ProjectionAreaMode) {
    fun mode(picture: CarPicture) = picture.area ?: fallback
    fun area(picture: CarPicture) = mode(picture).streamArea(reported, screen.width, screen.height, screen.width, screen.height)
    fun signature(picture: CarPicture) = area(picture)?.run { "$left,$top,$width,$height" } ?: "full"
}

/** Match the immutable session token, not just the screen. Reconnects invalidate old dialogs. */
internal fun samePictureOwner(
    oldScreen: PictureScreen, oldSession: Any?,
    screen: PictureScreen, session: Any?,
) = oldScreen == screen && oldSession === session

internal class TargetSequence(private val targets: List<PicturePoint>) {
    private val samples = mutableListOf<PicturePoint>()
    private var down: Pair<Int, PicturePoint>? = null
    var fit: TouchFit? = null
        private set
    val index get() = samples.size
    val done get() = index == TouchFit.points.size

    fun touch(slot: Int, point: PicturePoint, pressed: Boolean) {
        if (done) return
        if (pressed) {
            if (down == null) down = slot to point
            return
        }
        val press = down?.takeIf { it.first == slot } ?: return
        down = null
        samples += press.second
        if (done) fit = TouchFit.estimate(samples, targets)
    }
}
