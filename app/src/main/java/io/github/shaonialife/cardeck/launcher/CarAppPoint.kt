package io.github.shaonialife.cardeck.launcher

import io.github.shaonialife.cardeck.input.CarControllerAction
import io.github.shaonialife.cardeck.render.VideoBarControls

/** Positions are in the projected app, excluding the dock and independent of supersampling. */
internal enum class PointerSurface(val label: String) { VIDEO("指针"), MAP("地图指针"), NETEASE("旋钮指针") }
internal enum class PointerAxis { HORIZONTAL, VERTICAL, STICK }

internal data class CarAppPoint(
    val target: VideoBarControls.Target, val x: Int, val y: Int,
    val surface: PointerSurface = PointerSurface.VIDEO, val width: Int = 0, val height: Int = 0,
    val axis: PointerAxis = PointerAxis.HORIZONTAL,
) {
    /** Two clicks let a turn-only wheel select any point. A four-way stick clicks immediately. */
    fun steer(action: CarControllerAction, steps: Int): CarAppPoint {
        val wheel = action == CarControllerAction.NEXT || action == CarControllerAction.PREVIOUS
        if (!wheel) return move(action, steps, width, height).copy(axis = PointerAxis.STICK)
        val forward = action == CarControllerAction.NEXT
        val direction = if (axis == PointerAxis.VERTICAL) {
            if (forward) CarControllerAction.DOWN else CarControllerAction.UP
        } else if (forward) CarControllerAction.RIGHT else CarControllerAction.LEFT
        return move(direction, steps, width, height).copy(axis =
            if (axis == PointerAxis.VERTICAL) PointerAxis.VERTICAL else PointerAxis.HORIZONTAL)
    }
    fun move(action: CarControllerAction, steps: Int, width: Int, height: Int): CarAppPoint {
        // The stick moves the pointer. Wheel turns scroll the list under it.
        val coarse = (minOf(width, height) / 42).coerceAtLeast(1)
        val count = steps.coerceIn(1, 8)
        val dx = when (action) {
            CarControllerAction.LEFT -> -coarse
            CarControllerAction.RIGHT -> coarse
            else -> 0
        }
        val dy = when (action) {
            CarControllerAction.UP -> -coarse
            CarControllerAction.DOWN -> coarse
            else -> 0
        }
        return copy(x = (x + dx * count).coerceIn(0, (width - 1).coerceAtLeast(0)),
            y = (y + dy * count).coerceIn(0, (height - 1).coerceAtLeast(0)))
    }
}
