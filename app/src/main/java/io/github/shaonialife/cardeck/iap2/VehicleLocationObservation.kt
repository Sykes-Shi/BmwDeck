package io.github.shaonialife.cardeck.iap2

import java.time.DateTimeException
import java.time.LocalDate
import kotlin.math.abs

/**
 * One passive observation per car Wi-Fi control connection. Only counters, fix timestamps
 * and intervals survive a callback. Neither Android's location provider nor the map is touched.
 */
internal class VehicleLocationObservation(
    private val elapsed: () -> Long,
    private val utc: () -> Long,
) {
    private val started = elapsed()
    private var declared: Boolean? = null
    private var endedSummary: String? = null
    private var samples = 0L
    private var state = "等待车机上报"
    private var firstDelay: Long? = null
    private var lastReceived: Long? = null
    private var lastFix: Long? = null
    private var interval: Long? = null

    @Synchronized
    fun observe(frame: Iap2Csm.Frame) {
        if (endedSummary != null) return
        when (frame.messageId) {
            Iap2MessageIds.IDENTIFICATION_INFORMATION -> {
                // Parameter 6 is the accessory's declared list of messages it can send.
                val param = Iap2Csm.parseParams(frame.body).firstOrNull { it.id == 6 } ?: return
                if (param.value.size % 2 == 0) declared = LOCATION_REPORT in param.asU16List()
            }
            LOCATION_REPORT -> {
                samples++
                val now = elapsed()
                val wall = utc()
                var newest: Long? = null
                var noFix = false
                for (param in Iap2Csm.parseParams(frame.body)) {
                    if (param.value.size !in 1..2048) continue
                    for (line in param.value.toString(Charsets.US_ASCII).split('\r', '\n', '\u0000')) {
                        val fix = timestamp(line, wall) ?: continue
                        if (fix == NO_FIX) noFix = true else if (newest == null || fix > newest) newest = fix
                    }
                }
                val fix = newest
                when {
                    fix == null && noFix -> state = "车机报告暂无有效定位"
                    // MGU interleaves private telemetry with GGA/RMC. A non-position report
                    // neither invalidates a reported fix nor refreshes its age.
                    fix == null -> if (lastReceived == null && state == "等待车机上报") {
                        state = "收到车机报文，格式或有效性未确认"
                    } else Unit
                    wall - fix !in -FUTURE_TOLERANCE_MS..FRESH_MS -> state = "车机定位时间过期或与手机时钟不符"
                    lastFix == null || fix > lastFix!! -> {
                        if (firstDelay == null) firstDelay = now - started
                        interval = lastReceived?.let { now - it }
                        lastReceived = now
                        lastFix = fix
                        state = FRESH
                    }
                    fix == lastFix -> Unit // A repeated fix cannot refresh the timer.
                    else -> state = "收到较早的车机定位"
                }
            }
        }
    }

    @Synchronized
    fun summary(): String {
        endedSummary?.let { return it }
        val now = elapsed()
        val age = lastReceived?.let { (now - it).coerceAtLeast(0) }
        val status = when {
            samples == 0L && declared == false -> "车机未声明可发送定位，本次尚无上报"
            samples == 0L && declared == true -> "车机已声明定位能力，等待上报"
            state == FRESH && age != null && (age > FRESH_MS || lastFix?.let { utc() - it > FRESH_MS } == true) ->
                "车机定位未更新，数据已过期"
            else -> state
        }
        return buildString {
            append(status)
            if (samples > 0 || lastReceived != null) append(" · 收到 ${samples} 条")
            firstDelay?.let { append("\n首个有效定位 ${duration(it)}") }
            interval?.let { append(" · 更新间隔 ${duration(it)}") }
            age?.let { append(" · 距更新 ${duration(it)}") }
        }
    }

    @Synchronized
    fun finish(): String {
        endedSummary?.let { return it }
        return ("观察已结束 · " + summary().replace('\n', ' ')).also { endedSummary = it }
    }

    companion object {
        const val LOCATION_REPORT = 0xfffb
        const val DISCONNECTED = "连接车机后开始观察"
        private const val FRESH = "车机有新鲜定位"
        private const val FRESH_MS = 10_000L
        private const val FUTURE_TOLERANCE_MS = 3_000L
        private const val DAY = 86_400_000L
        private const val NO_FIX = -1L
        private val timePattern = Regex("[0-9]{6}(\\.[0-9]{1,9})?")
        private val tag = Regex("[A-Z]{2}(RMC|GGA)")

        private fun duration(ms: Long): String =
            if (ms < 1000) "${ms}ms" else "${ms / 1000}.${ms % 1000 / 100}s"

        // Standard NMEA RMC and GGA only. Proprietary messages remain "received, unconfirmed".
        private fun timestamp(line: String, wall: Long): Long? {
            val end = line.lastIndexOf('*')
            if (!line.startsWith('$') || end !in 7..128 || end + 3 != line.length) return null
            val expected = line.substring(end + 1).toIntOrNull(16) ?: return null
            var checksum = 0
            for (i in 1 until end) checksum = checksum xor line[i].code
            if (checksum != expected) return null
            val fields = line.substring(1, end).split(',')
            if (!tag.matches(fields[0])) return null
            val rmc = fields[0].endsWith("RMC")
            if (fields.size < (if (rmc) 10 else 7)) return null
            val fixOk = if (rmc) {
                fields[2] == "A" && fields.getOrNull(12) !in setOf("S", "N", "M")
            } else {
                fields[6].toIntOrNull()?.let { it in 1..6 } == true
            }
            if (!fixOk) return NO_FIX
            val lat = if (rmc) 3 else 2
            if (!coordinate(fields[lat], 2, 90) || fields[lat + 1] !in setOf("N", "S") ||
                !coordinate(fields[lat + 2], 3, 180) || fields[lat + 3] !in setOf("E", "W")) return null
            val t = fields[1]
            if (!timePattern.matches(t)) return null
            val h = t.take(2).toInt()
            val m = t.substring(2, 4).toInt()
            val s = t.substring(4, 6).toInt()
            if (h >= 24 || m >= 60 || s >= 60) return null
            val fraction = t.substringAfter('.', "").take(3).padEnd(3, '0').toInt()
            val daytime = (h * 3600L + m * 60 + s) * 1000 + fraction
            if (!rmc) {
                val candidate = (wall / DAY) * DAY + daytime
                return listOf(candidate - DAY, candidate, candidate + DAY).minBy { abs(it - wall) }
            }
            val d = fields[9]
            if (d.length != 6 || !d.all { it in '0'..'9' }) return null
            val yy = d.takeLast(2).toInt()
            return try {
                LocalDate.of((if (yy >= 80) 1900 else 2000) + yy, d.substring(2, 4).toInt(), d.take(2).toInt()).toEpochDay() * DAY + daytime
            } catch (_: DateTimeException) { null }
        }

        private fun coordinate(value: String, digits: Int, max: Int): Boolean {
            val whole = value.substringBefore('.')
            if (whole.length != digits + 2 || !whole.all { it in '0'..'9' }) return false
            if (!value.substringAfter('.', "").all { it in '0'..'9' }) return false
            val deg = whole.take(digits).toInt()
            val minutes = value.substring(digits).toDoubleOrNull() ?: return false
            return minutes < 60 && (deg < max || deg == max && minutes == 0.0)
        }
    }
}
