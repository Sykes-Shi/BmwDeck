package io.github.shaonialife.cardeck.launcher

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.shaonialife.cardeck.net.ProjectionInternet
import io.github.shaonialife.cardeck.util.Bg
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

internal data class WidgetWeatherState(
    val city: String = "",
    val temp: Int? = null,
    val low: Int? = null,
    val high: Int? = null,
    val code: Int? = null,
    val updatedAt: Long = 0,
    val status: String = "",
)

internal data class WeatherCity(val name: String, val point: String, val label: String = name)

private const val MINUTE = 60_000L

internal fun WidgetWeatherState.forDisplay(now: Long, zone: ZoneId): WidgetWeatherState {
    if (city.isEmpty()) return WidgetWeatherState(status = "请在手机选城市")
    if (temp == null || updatedAt == 0L) return WidgetWeatherState(city, status = "待更新")
    val age = now - updatedAt
    if (age !in -5 * MINUTE..180 * MINUTE) return WidgetWeatherState(city, status = "待更新")
    fun date(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    if (date(now) != date(updatedAt)) return WidgetWeatherState(city, status = "待更新")
    return if (age >= 30 * MINUTE) copy(status = "缓存") else this
}

// GeoNames lists “南通” as the inhabited place. “南通市” alone can return no results.
internal fun weatherSearchTerm(input: String): String {
    val name = input.trim()
    return if (name.length >= 3 && name.last() in "市县区") name.dropLast(1) else name
}

internal object WidgetWeather {
    private val main = Handler(Looper.getMainLooper())
    private val pending = mutableMapOf<WeatherCity, MutableList<(WidgetWeatherState) -> Unit>>()
    private var lastAttempt: WeatherCity? = null
    private var lastAttemptAt = 0L

    fun preferences(context: Context): SharedPreferences = context.getSharedPreferences("deck_weather", Context.MODE_PRIVATE)

    private fun city(prefs: SharedPreferences): WeatherCity? {
        val name = prefs.getString("city", null) ?: return null
        val point = prefs.getString("point", null) ?: return null
        return WeatherCity(name, point)
    }

    fun cached(context: Context): WidgetWeatherState {
        val prefs = preferences(context)
        val name = prefs.getString("city", "").orEmpty()
        val time = prefs.getLong("time", 0L)
        val zone = ZoneId.of(prefs.getString("zone", "UTC") ?: "UTC")
        val saved = if (time == 0L) WidgetWeatherState(name) else WidgetWeatherState(
            name, prefs.getInt("temp", 0), prefs.getInt("low", 0), prefs.getInt("high", 0), prefs.getInt("code", 0), time,
        )
        return saved.forDisplay(System.currentTimeMillis(), zone)
    }

    fun refresh(context: Context, force: Boolean, callback: (WidgetWeatherState) -> Unit) {
        val app = context.applicationContext
        main.post {
            val prefs = preferences(app)
            val target = city(prefs)
            val saved = cached(app)
            if (target == null) {
                callback(saved)
                return@post
            }
            pending[target]?.let {
                it.add(callback)
                return@post
            }
            val now = SystemClock.elapsedRealtime()
            val fresh = saved.temp != null && System.currentTimeMillis() - saved.updatedAt < 15 * MINUTE
            val retryDelay = if (force) 2_000L else MINUTE
            if ((!force && fresh) || (target == lastAttempt && now - lastAttemptAt < retryDelay)) {
                callback(saved)
                return@post
            }
            lastAttempt = target
            lastAttemptAt = now
            pending[target] = mutableListOf(callback)
            Bg.run("widget-weather") {
                val result = runCatching { forecast(app, target) }.getOrNull()
                main.post {
                    val listeners = pending.remove(target).orEmpty()
                    val current = target == city(prefs)
                    if (current && result != null) {
                        val (weather, zone) = result
                        prefs.edit().putLong("time", weather.updatedAt).putString("zone", zone.id)
                            .putInt("temp", weather.temp!!).putInt("low", weather.low!!)
                            .putInt("high", weather.high!!).putInt("code", weather.code!!).apply()
                    }
                    val state = cached(app)
                    val display = if (current && result == null) {
                        state.copy(status = if (state.temp != null) "缓存" else "更新失败")
                    } else state
                    listeners.forEach { it(display) }
                }
            }
        }
    }

    fun chooseCity(activity: Activity, onChanged: () -> Unit) {
        WeatherCityDialog(activity, cached(activity).city) { selected ->
            val edit = preferences(activity).edit().clear()
            if (selected != null) edit.putString("city", selected.name).putString("point", selected.point)
            edit.apply()
            lastAttempt = null
            onChanged()
            if (selected != null) refresh(activity, true) {}
        }.show()
    }

    internal fun search(context: Context, term: String): List<WeatherCity> {
        val encoded = URLEncoder.encode(term, "UTF-8")
        val data = read(context, "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=10&language=zh&format=json")
        val rows = data.optJSONArray("results") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            val name = row.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val lat = row.optDouble("latitude")
            val lon = row.optDouble("longitude")
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
            val label = listOf(name, row.optString("admin2"), row.optString("admin1"), row.optString("country"))
                .filter { it.isNotBlank() }.distinctBy { weatherSearchTerm(it) }.joinToString(" · ")
            WeatherCity(name, "latitude=$lat&longitude=$lon", label)
        }.distinctBy { it.label }
    }

    private fun forecast(context: Context, city: WeatherCity): Pair<WidgetWeatherState, ZoneId> {
        val data = read(
            context,
            "https://api.open-meteo.com/v1/forecast?${city.point}&current=temperature_2m,weather_code" +
                "&daily=temperature_2m_max,temperature_2m_min&timezone=auto&timeformat=unixtime&forecast_days=1",
        )
        val current = data.getJSONObject("current")
        val daily = data.getJSONObject("daily")
        val zone = ZoneId.of(data.getString("timezone"))
        val temp = current.getDouble("temperature_2m")
        val low = daily.getJSONArray("temperature_2m_min").getDouble(0)
        val high = daily.getJSONArray("temperature_2m_max").getDouble(0)
        val code = current.getInt("weather_code")
        require(temp in -100.0..70.0 && low in -100.0..high && high <= 70.0 && code in 0..99)
        val result = WidgetWeatherState(
            city.name, temp.roundToInt(), low.roundToInt(), high.roundToInt(), code, current.getLong("time") * 1000L,
        )
        require(result.forDisplay(System.currentTimeMillis(), zone).temp != null)
        return result to zone
    }

    private fun read(context: Context, address: String): JSONObject {
        val cm = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
        val route = checkNotNull(ProjectionInternet.select(cm))
        val connection = route.openConnection(URL(address)) as HttpsURLConnection
        try {
            connection.connectTimeout = 4_000
            connection.readTimeout = 6_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Cookie", "")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "BmwDeck weather")
            check(ProjectionInternet.isCurrent(cm, route) && connection.responseCode == 200)
            val body = StringBuilder()
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    check(body.length + count <= 64 * 1024)
                    body.append(buffer, 0, count)
                }
            }
            return JSONObject(body.toString())
        } finally {
            connection.disconnect()
        }
    }
}
