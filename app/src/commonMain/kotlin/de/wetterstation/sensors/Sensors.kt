package de.wetterstation.sensors

import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.ln

/** The measured quantities, in base units (°C, %, hPa, m/s, °, mm, mm/h, lux, km). */
enum class Metric(val label: String, val baseUnit: String) {
    TEMP("Temperature", "°C"), HUM("Humidity", "%"), PRESSURE("Pressure", "hPa"),
    WIND("Wind", "m/s"), GUST("Gust", "m/s"), WIND_DIR("Wind direction", "°"),
    RAIN("Rain total", "mm"), RAIN_RATE("Rain rate", "mm/h"), UV("UV index", ""), LUX("Light", "lx"),
    MOISTURE("Soil moisture", "%"), LIGHTNING_DIST("Storm distance", "km"), STRIKES("Lightning strikes", ""),
    TEMP2("Probe temperature", "°C"),
}

/**
 * The "decoder plugins" of Wetterstation: rtl_433 decodes every protocol it knows; each decoded
 * device falls into one of these groups, and the user picks which groups the app keeps.
 */
enum class SensorGroup(val key: String, val label: String, val help: String) {
    WEATHER("weather", "Weather stations", "Multi-sensors with wind and / or rain (Bresser 5-in-1 / 6-in-1 / 7-in-1, Fine Offset WH24 / WS80 / WH65, LaCrosse, Ventus, Alecto, Ecowitt ...)"),
    THERMO("thermo", "Thermo / hygrometers", "Temperature and humidity sensors (TFA, Nexus, Oregon, LaCrosse TX, Prologue, Ambient WH31E, Inkbird ...)"),
    RAIN("rain", "Rain gauges", "Stand-alone rain sensors"),
    WIND("wind", "Wind sensors", "Stand-alone anemometers"),
    LIGHTNING("lightning", "Lightning detectors", "Storm distance and strike counters (Ecowitt WH57, Acurite 6045M, Bresser lightning)"),
    SOIL("soil", "Soil / leaf sensors", "Soil moisture and leaf wetness"),
    POOL("pool", "Pool / BBQ thermometers", "Floating pool thermometers, meat and BBQ probes"),
    TPMS("tpms", "Tyre pressure (TPMS)", "Car tyre sensors passing by: usually not wanted on a weather dashboard"),
    OTHER("other", "Other ISM devices", "Doorbells, remotes, contacts, energy meters: shown in Decoder only"),
}

/** One decoded rtl_433 message, normalised. */
class Reading(
    val timeMs: Long,
    val freqHz: Long,
    val model: String,
    val id: String,
    val channel: String,
    val group: SensorGroup,
    val values: Map<Metric, Double>,
    val batteryOk: Boolean?,
    val json: JSONObject,
    /** Signal of the package (rtl_433 meta level), dB; null when not reported. */
    val rssiDb: Float? = null,
    val snrDb: Float? = null,
    val noiseDb: Float? = null,
) {
    val key: String get() = "$model|$id|$channel"

    companion object {
        /** Parses an rtl_433 JSON message; null when it is not one. */
        fun parse(text: String, timeMs: Long, freqHz: Long): Reading? {
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
            val model = o.optString("model").ifEmpty { return null }
            val id = o.opt("id")?.toString() ?: "-"
            val channel = o.opt("channel")?.toString() ?: "-"
            fun num(vararg keys: String): Double? = keys.firstNotNullOfOrNull { k -> o.optDouble(k).takeIf { !it.isNaN() && o.has(k) } }
            val v = LinkedHashMap<Metric, Double>()
            (num("temperature_C", "temperature_1_C") ?: num("temperature_F", "temperature_1_F")?.let { (it - 32) / 1.8 })?.let { v[Metric.TEMP] = it }
            (num("temperature_2_C") ?: num("temperature_2_F")?.let { (it - 32) / 1.8 })?.let { v[Metric.TEMP2] = it }
            num("humidity", "humidity_1")?.let { v[Metric.HUM] = it }
            (num("pressure_hPa") ?: num("pressure_kPa")?.let { it * 10 }?.takeIf { o.optString("type") != "TPMS" })?.let { v[Metric.PRESSURE] = it }
            (num("wind_avg_m_s", "wind_speed_m_s") ?: num("wind_avg_km_h", "wind_speed_km_h")?.let { it / 3.6 } ?: num("wind_avg_mi_h")?.let { it * 0.44704 })
                ?.let { v[Metric.WIND] = it }
            (num("wind_max_m_s", "gust_speed_m_s") ?: num("wind_max_km_h", "gust_speed_km_h")?.let { it / 3.6 } ?: num("wind_max_mi_h")?.let { it * 0.44704 })
                ?.let { v[Metric.GUST] = it }
            num("wind_dir_deg")?.let { v[Metric.WIND_DIR] = it }
            (num("rain_mm") ?: num("rain_in")?.let { it * 25.4 })?.let { v[Metric.RAIN] = it }
            (num("rain_rate_mm_h") ?: num("rain_rate_in_h")?.let { it * 25.4 })?.let { v[Metric.RAIN_RATE] = it }
            num("uv", "uvi")?.let { v[Metric.UV] = it }
            (num("light_lux", "lux") ?: num("light_klx")?.let { it * 1000 })?.let { v[Metric.LUX] = it }
            num("moisture")?.let { v[Metric.MOISTURE] = it }
            num("storm_dist_km", "storm_dist")?.let { v[Metric.LIGHTNING_DIST] = it }
            num("strike_count")?.let { v[Metric.STRIKES] = it }
            val battery = when {
                o.has("battery_ok") -> o.optDouble("battery_ok", 1.0) >= 0.5
                o.has("battery_low") -> o.optInt("battery_low") == 0
                else -> null
            }
            // "rssi": -12.3 (or "-12.3 dB" from a formatted printer)
            fun db(k: String): Float? = if (!o.has(k)) null else
                (o.optDouble(k).takeIf { !it.isNaN() } ?: o.optString(k).trim().substringBefore(' ').toDoubleOrNull())?.toFloat()
            return Reading(timeMs, freqHz, model, id, channel, classify(model, o, v), v, battery, o, db("rssi"), db("snr"), db("noise"))
        }

        private fun classify(model: String, o: JSONObject, v: Map<Metric, Double>): SensorGroup {
            val m = model.lowercase()
            val wind = Metric.WIND in v || Metric.GUST in v || Metric.WIND_DIR in v
            val rain = Metric.RAIN in v || Metric.RAIN_RATE in v
            val temp = Metric.TEMP in v
            return when {
                o.optString("type").equals("TPMS", true) || m.contains("tpms") -> SensorGroup.TPMS
                Metric.LIGHTNING_DIST in v || Metric.STRIKES in v || m.contains("lightning") -> SensorGroup.LIGHTNING
                wind && (rain || temp) -> SensorGroup.WEATHER
                wind -> SensorGroup.WIND
                rain && temp -> SensorGroup.WEATHER
                rain -> SensorGroup.RAIN
                Metric.MOISTURE in v || m.contains("soil") || m.contains("leaf") -> SensorGroup.SOIL
                m.contains("pool") || m.contains("bbq") || m.contains("meat") || m.contains("grill") || Metric.TEMP2 in v -> SensorGroup.POOL
                temp || Metric.HUM in v || Metric.PRESSURE in v -> SensorGroup.THERMO
                else -> SensorGroup.OTHER
            }
        }
    }
}

/** The latest state of one sensor. */
data class Sensor(
    val key: String,
    val model: String,
    val id: String,
    val channel: String,
    val group: SensorGroup,
    val freqHz: Long,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val count: Int,
    val values: Map<Metric, Double>,
    val batteryOk: Boolean?,
    /** Rain since local midnight (mm), from the rain counter. */
    val rainTodayMm: Double? = null,
    val rain24hMm: Double? = null,
    /** Signal of the last transmissions (oldest first, at most [SignalSample.KEEP]). */
    val signal: List<SignalSample> = emptyList(),
) {
    val hasWeather: Boolean get() = values.isNotEmpty()
    /** Manufacturer: the first part of the rtl_433 model ("Bresser-5in1" -> "Bresser"). */
    val maker: String get() = makerOf(model)
    /** Default name: the model with its channel. */
    val defaultName: String get() = model.replace('-', ' ') + if (channel != "-") " ch $channel" else ""
}

/** Manufacturer of an rtl_433 model name: the part before the first '-' (or '_'). */
fun makerOf(model: String): String = model.removePrefix("Demo-").split('-', '_').first().ifBlank { model }

/** Signal of one received transmission (the best of its repeats), dB. */
data class SignalSample(val timeMs: Long, val rssiDb: Float, val snrDb: Float, val noiseDb: Float?) {
    companion object {
        const val KEEP = 20

        /** Signal bars 0..4 from the SNR: under 8 dB barely decodable, from 24 dB strong. */
        fun bars(snrDb: Float): Int = when {
            snrDb < 8f -> 0
            snrDb < 12f -> 1
            snrDb < 18f -> 2
            snrDb < 24f -> 3
            else -> 4
        }
    }
}

/** Derived quantities of the dashboard. */
object Derived {
    /** Dew point (Magnus formula), °C. */
    fun dewPoint(tC: Double, rh: Double): Double {
        val a = 17.62; val b = 243.12
        val g = ln(rh.coerceIn(1.0, 100.0) / 100.0) + a * tC / (b + tC)
        return b * g / (a - g)
    }

    /** Feels-like temperature: wind chill below 10 °C with wind, heat index above 27 °C, else the air temperature. */
    fun feelsLike(tC: Double, rh: Double?, windMs: Double?): Double {
        val v = (windMs ?: 0.0) * 3.6
        if (tC <= 10 && v > 4.8) return 13.12 + 0.6215 * tC - 11.37 * Math.pow(v, 0.16) + 0.3965 * tC * Math.pow(v, 0.16)
        if (tC >= 27 && rh != null) {
            val t = tC * 9 / 5 + 32
            val hi = -42.379 + 2.04901523 * t + 10.14333127 * rh - 0.22475541 * t * rh - 6.83783e-3 * t * t -
                5.481717e-2 * rh * rh + 1.22874e-3 * t * t * rh + 8.5282e-4 * t * rh * rh - 1.99e-6 * t * t * rh * rh
            return (hi - 32) * 5 / 9
        }
        return tC
    }

    /** Absolute humidity, g/m³. */
    fun absHumidity(tC: Double, rh: Double): Double = 6.112 * exp(17.67 * tC / (tC + 243.5)) * rh * 2.1674 / (273.15 + tC)

    fun compass(deg: Double): String {
        val names = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
        return names[(((deg % 360 + 360) % 360) / 22.5 + 0.5).toInt() % 16]
    }

    /** Beaufort number of a wind speed in m/s. */
    fun beaufort(ms: Double): Int {
        val limits = doubleArrayOf(0.3, 1.6, 3.4, 5.5, 8.0, 10.8, 13.9, 17.2, 20.8, 24.5, 28.5, 32.7)
        return limits.indexOfFirst { ms < it }.let { if (it < 0) 12 else it }
    }
}
