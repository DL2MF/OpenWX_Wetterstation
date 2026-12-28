package de.wetterstation.engine

import de.phoenixsdr.platform.Log
import de.wetterstation.data.SettingsStore
import de.wetterstation.data.WxSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/**
 * Web WX: current weather and the last hours from Open-Meteo for one location, the backup when no
 * sensor is in radio range. Request and fields follow OpenWXStation (getData / buildUrl). The app
 * always asks for metric values (wind in m/s) and converts them with its own units.
 */
class WebWx(
    val location: String,
    val timeMs: Long,
    val temp: Double?,
    val humidity: Double?,
    val pressure: Double?,
    val wind: Double?,
    val gust: Double?,
    val windDir: Double?,
    val feels: Double?,
    val precip: Double?,
    val cloud: Double?,
    val code: Int,
    val isDay: Boolean?,
    val elevation: Double?,
    /** Hourly history, unix ms and values (NaN = none). */
    val hours: LongArray,
    val hTemp: FloatArray,
    val hHum: FloatArray,
    val hPressure: FloatArray,
    val hWind: FloatArray,
    val hGust: FloatArray,
    val hPrecip: FloatArray,
) {
    val condition: String get() = weatherText(code)
}

data class WebWxState(
    val data: WebWx? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** Wall clock of the last try (ms), 0 = none yet. */
    val lastTryMs: Long = 0,
)

/** A place from the Open-Meteo geocoding search. */
data class Place(val name: String, val region: String, val lat: Double, val lon: Double)

/** WMO weather code as text (the same table as OpenWXStation). */
fun weatherText(code: Int): String = when (code) {
    0 -> "Clear sky"
    1 -> "Mainly clear"
    2 -> "Partly cloudy"
    3 -> "Overcast"
    45, 48 -> "Fog"
    51, 53, 55 -> "Drizzle"
    56, 57 -> "Freezing drizzle"
    61 -> "Light rain"
    63 -> "Rain"
    65 -> "Heavy rain"
    66, 67 -> "Freezing rain"
    71 -> "Light snow"
    73 -> "Snow"
    75 -> "Heavy snow"
    77 -> "Snow grains"
    80, 81, 82 -> "Rain showers"
    85, 86 -> "Snow showers"
    95 -> "Thunderstorm"
    96, 99 -> "Thunderstorm, hail"
    else -> "–"
}

class WebWeather(private val settings: SettingsStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(WebWxState())
    val state: StateFlow<WebWxState> = _state.asStateFlow()
    private val kick = Channel<Unit>(Channel.CONFLATED)

    /** Fetch now (Refresh button, changed location). */
    fun refresh() { kick.trySend(Unit) }

    init {
        scope.launch {
            while (true) {
                val s = settings.value
                val ok = if (s.webEnabled) fetchNow(s) else true
                val wait = if (ok) s.webUpdateSec else s.webRetrySec
                withTimeoutOrNull(wait * 1000L) { kick.receive() }
            }
        }
        // a new location / request fetches at once
        scope.launch {
            settings.state.map { listOf(it.webEnabled, it.webLat, it.webLon, it.webApiUrl, it.webPressureMsl, it.webHistoryHours) }
                .distinctUntilChanged().drop(1).collect { refresh() }
        }
    }

    private fun fetchNow(s: WxSettings): Boolean {
        _state.update { it.copy(loading = true) }
        return try {
            val o = JSONObject(httpGet(buildUrl(s)))
            o.optString("reason").takeIf { o.optBoolean("error") }?.let { throw IllegalStateException(it) }
            val data = parse(o, s)
            _state.value = WebWxState(data = data, lastTryMs = System.currentTimeMillis())
            true
        } catch (e: Exception) {
            Log.w(TAG, "Open-Meteo: ${e.message}")
            _state.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName, lastTryMs = System.currentTimeMillis()) }
            false
        }
    }

    private fun pressureVar(s: WxSettings) = if (s.webPressureMsl) "pressure_msl" else "surface_pressure"

    fun buildUrl(s: WxSettings): String {
        val p = pressureVar(s)
        return buildString {
            append(s.webApiUrl.trim())
            append(if ('?' in s.webApiUrl) "&" else "?")
            append("latitude=${fmt(s.webLat, 4)}&longitude=${fmt(s.webLon, 4)}")
            append("&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code,is_day,")
            append("apparent_temperature,precipitation,cloud_cover,wind_direction_10m,wind_gusts_10m,$p")
            append("&hourly=temperature_2m,relative_humidity_2m,wind_speed_10m,wind_gusts_10m,precipitation,$p")
            append("&past_hours=${s.webHistoryHours}&forecast_hours=1&wind_speed_unit=ms&timeformat=unixtime")
        }
    }

    private fun parse(o: JSONObject, s: WxSettings): WebWx {
        val cur = o.getJSONObject("current")
        fun d(j: JSONObject, k: String): Double? = if (j.has(k) && !j.isNull(k)) j.optDouble(k).takeIf { !it.isNaN() } else null
        val p = pressureVar(s)
        val h = o.optJSONObject("hourly") ?: JSONObject()
        val times = h.optJSONArray("time") ?: JSONArray()
        val now = System.currentTimeMillis()
        // history only (Open-Meteo hours start on the full hour; the forecast hour is dropped)
        val idx = (0 until times.length()).filter { times.getLong(it) * 1000 <= now }
        fun arr(k: String): FloatArray {
            val a = h.optJSONArray(k)
            return FloatArray(idx.size) { i -> if (a == null || a.isNull(idx[i])) Float.NaN else a.getDouble(idx[i]).toFloat() }
        }
        return WebWx(
            location = s.webLocation.ifBlank { "${fmt(s.webLat, 2)}, ${fmt(s.webLon, 2)}" },
            timeMs = cur.optLong("time", now / 1000) * 1000,
            temp = d(cur, "temperature_2m"), humidity = d(cur, "relative_humidity_2m"), pressure = d(cur, p),
            wind = d(cur, "wind_speed_10m"), gust = d(cur, "wind_gusts_10m"), windDir = d(cur, "wind_direction_10m"),
            feels = d(cur, "apparent_temperature"), precip = d(cur, "precipitation"), cloud = d(cur, "cloud_cover"),
            code = cur.optInt("weather_code", -1), isDay = if (cur.has("is_day")) cur.optInt("is_day") == 1 else null,
            elevation = d(o, "elevation"),
            hours = LongArray(idx.size) { times.getLong(idx[it]) * 1000 },
            hTemp = arr("temperature_2m"), hHum = arr("relative_humidity_2m"), hPressure = arr(p),
            hWind = arr("wind_speed_10m"), hGust = arr("wind_gusts_10m"), hPrecip = arr("precipitation"),
        )
    }

    /** Places for a name, from the Open-Meteo geocoding API (Settings > Web WX > Find). */
    suspend fun search(name: String): Result<List<Place>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = URLEncoder.encode(name.trim(), "UTF-8")
            val o = JSONObject(httpGet("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=8&language=en&format=json"))
            val a = o.optJSONArray("results") ?: JSONArray()
            List(a.length()) { i ->
                val r = a.getJSONObject(i)
                Place(
                    r.optString("name"), listOf(r.optString("admin1"), r.optString("country")).filter { it.isNotBlank() }.joinToString(", "),
                    r.getDouble("latitude"), r.getDouble("longitude"),
                )
            }
        }
    }

    private fun httpGet(url: String): String {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000
            c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", "Wetterstation")
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val reason = runCatching { JSONObject(body).optString("reason") }.getOrNull()
                throw IllegalStateException("HTTP $code" + (reason?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""))
            }
            return body
        } finally {
            c.disconnect()
        }
    }

    companion object {
        private const val TAG = "WebWeather"
    }
}
