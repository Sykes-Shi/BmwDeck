package io.github.shaonialife.cardeck.input

import io.github.shaonialife.cardeck.input.TouchReports.Contact
import io.github.shaonialife.cardeck.render.ProjectionArea

internal class SafeAreaTouchMapper(
    private val area: ProjectionArea,
    private val viewWidth: Int,
    private val viewHeight: Int,
    private val frameWidth: Int,
    private val frameHeight: Int,
) {
    // Null keeps a gesture that started outside the content blocked until release.
    private val contacts = mutableMapOf<Int, Pair<Int, Int>?>()

    @Synchronized
    fun map(contact: Contact): Pair<Int, Int>? {
        val last = contacts[contact.slot]
        if (!contact.down) {
            contacts.remove(contact.slot)
            if (last == null || (contact.xPixels == 0 && contact.yPixels == 0)) return last
        } else if (last == null && contact.slot in contacts) {
            return null
        }

        val x = (contact.xPixels.toLong() * frameWidth / viewWidth).toInt()
        val y = (contact.yPixels.toLong() * frameHeight / viewHeight).toInt()
        val inside = x in area.left until area.right && y in area.top until area.bottom
        val local = if (last != null || inside) {
            (x - area.left).coerceIn(0, area.width - 1) to (y - area.top).coerceIn(0, area.height - 1)
        } else {
            null
        }
        if (contact.down) contacts[contact.slot] = local
        return local
    }
}
