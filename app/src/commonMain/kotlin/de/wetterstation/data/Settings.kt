package de.wetterstation.data

import de.phoenixsdr.platform.Platform
import de.phoenixsdr.sdr.GainMode
import de.phoenixsdr.sdr.GainSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Receiver choice in Settings > Receiver. */
enum class DeviceType(val label: String) { AUTO("Auto"), RTLSDR("RTL-SDR"), AIRSPY_R2("Airspy R2"), AIRSPY_MINI("Airspy Mini") }

/** Unit systems of the dashboard. */
enum class TempUnit(val label: String) { C("°C"), F("°F") }
enum class WindUnit(val label: String) { KMH("km/h"), MS("m/s"), MPH("mph"), KN("kn") }
enum class PressureUnit(val label: String) { HPA("hPa"), INHG("inHg"), MMHG("mmHg") }
enum class RainUnit(val label: String) { MM("mm"), IN("in") }

/** Room / place labels offered for a sensor (Settings > Sensors); the name field takes any other label. */
val ROOMS = listOf("Outside", "Garden", "Living room", "Bedroom", "Kitchen", "Bathroom", "Office", "Children's room",
    "Basement", "Attic", "Garage", "Greenhouse", "Fridge / freezer", "Pool")

/**
 * One sensor's user settings: a name (own label), hidden, its room / place, and its dashboard
 * priority (1 = the dashboard's main sensor, 2 / 3 = fallbacks while it is lost, 0 = automatic).
 */
/** Location filter value: the current location of Settings > Location. */
const val PLACE_CURRENT = "@current"

/** The location id a filter value stands for; null = all sensors (also when there is no current location). */
fun placeFilter(sel: String, s: WxSettings): String? = when {
    sel == PLACE_CURRENT -> s.locationId.takeIf { id -> s.locations.any { it.id == id } }
    sel.isEmpty() -> null
    else -> sel.takeIf { id -> s.locations.any { it.id == id } }
}

/** A stored location (Settings > Location); [id] stays when the name changes. */
data class SavedLocation(val id: String, val name: String, val lat: Double, val lon: Double)

/** [places]: ids of the [SavedLocation]s where the sensor was received. */
data class SensorPrefs(val name: String = "", val hidden: Boolean = false, val room: String = "", val priority: Int = 0, val places: Set<String> = emptySet()) {
    /** The user marked this sensor as one of their own. */
    val mine: Boolean get() = name.isNotBlank() || room.isNotBlank() || priority > 0
}

data class WxSettings(
    /** light | dark | system */
    val theme: String = "system",
    val deviceType: DeviceType = DeviceType.AUTO,
    /** 0 = the receiver's lowest rate (enough for the ISM channel, least CPU). */
    val sampleRate: Int = 0,
    val gain: GainSettings = GainSettings(mode = GainMode.MANUAL, lna = 12, mixer = 10, vga = 10),
    val rtlAgc: Boolean = false,
    val biasTee: Boolean = false,
    /** Frequency correction of the receiver (RTL-SDR crystals), ppm. */
    val ppm: Int = 0,
    // --- bands ---
    val band433: Boolean = true,
    val freq433: Long = 433_920_000L,
    val band868: Boolean = true,
    val freq868: Long = 868_300_000L,
    /** Seconds on one band before the receiver switches to the other one (both bands on). */
    val dwellSec: Int = 45,
    // --- decoder plugins: sensor groups shown (rtl_433 decodes all, the app keeps these) ---
    val groups: Set<String> = setOf("weather", "thermo", "rain", "wind", "lightning", "soil", "pool", "other"),
    // --- sensors ---
    val sensors: Map<String, SensorPrefs> = emptyMap(),
    /** Old (0.1/0.2) main sensor; read once into SensorPrefs.priority = 1. */
    val mainSensor: String = "",
    /** Dashboard shows only the user's own sensors (with a name, room or priority). */
    val onlyMine: Boolean = false,
    /** Signal bars and the RSSI / SNR strip on the dashboard's sensor tiles. */
    val showSignal: Boolean = true,
    /** Manufacturers (first part of the rtl_433 model) whose sensors are hidden everywhere but in Decoder. */
    val hiddenMakers: Set<String> = emptySet(),
    /** Seconds without a message until a sensor counts as lost. */
    val lostAfterSec: Int = 600,
    // --- units ---
    val tempUnit: TempUnit = TempUnit.C,
    val windUnit: WindUnit = WindUnit.KMH,
    val pressureUnit: PressureUnit = PressureUnit.HPA,
    val rainUnit: RainUnit = RainUnit.MM,
    // --- sweep ---
    val sweepPreset: String = "433",
    val sweepStartHz: Long = 432_500_000L,
    val sweepStopHz: Long = 435_500_000L,
    val sweepThresholdDb: Int = 8,
    /** Synthetic sensors (no receiver needed) to try the dashboard. */
    val demo: Boolean = false,
    val autoStart: Boolean = true,
    // --- Web WX: Open-Meteo as a backup when no sensor is in range (settings as in OpenWXStation) ---
    val webEnabled: Boolean = true,
    /** Show the Web WX weather on the dashboard while no sensor is received. */
    val webBackup: Boolean = true,
    val webLocation: String = "Hannover",
    val webLat: Double = 52.3759,
    val webLon: Double = 9.7320,
    val webApiUrl: String = "https://api.open-meteo.com/v1/forecast",
    /** true: pressure at sea level (msl), false: at the station (surface). */
    val webPressureMsl: Boolean = true,
    val webUpdateSec: Int = 300,
    val webRetrySec: Int = 30,
    /** Hours of history in the Web WX charts, 6..48. */
    val webHistoryHours: Int = 24,
    // --- location ---
    val locations: List<SavedLocation> = emptyList(),
    /** Id of the current location ("" = none yet). */
    val locationId: String = "",
    /** Find the location automatically (device position, else the internet address). */
    val locationAuto: Boolean = true,
    /** Web WX uses the current location. */
    val webFollowsLocation: Boolean = true,
    /** Dashboard shows only the sensors of this location: [PLACE_CURRENT], "" = all, else a location id. */
    val dashPlace: String = PLACE_CURRENT,
)

/** The settings as JSON in the platform's key/value store, as a StateFlow. */
class SettingsStore(platform: Platform) {
    private val kv = platform.store("wetterstation")
    private val _state = MutableStateFlow(load())
    val state: StateFlow<WxSettings> = _state.asStateFlow()
    val value: WxSettings get() = _state.value

    @Synchronized
    fun update(change: (WxSettings) -> WxSettings) {
        val n = change(_state.value)
        if (n == _state.value) return
        _state.value = n
        // written in the background, the latest state only: typing a name must not wait for the JSON of hundreds of sensors
        if (!saveQueued) { saveQueued = true; saver.schedule({ saveQueued = false; runCatching { kv.putString("settings", toJson(_state.value).toString()) } }, 300, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /** Writes the settings at once (app end), instead of waiting for the background save. */
    fun saveNow() { runCatching { kv.putString("settings", toJson(_state.value).toString()) } }

    @Volatile private var saveQueued = false
    private val saver = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "wx-settings").apply { isDaemon = true } }

    private fun load(): WxSettings = runCatching { kv.getString("settings")?.let { fromJson(JSONObject(it)) } }.getOrNull() ?: WxSettings()

    private fun toJson(s: WxSettings) = JSONObject().apply {
        put("theme", s.theme); put("deviceType", s.deviceType.name); put("sampleRate", s.sampleRate)
        put("gainMode", s.gain.mode.name); put("preset", s.gain.preset); put("lna", s.gain.lna); put("mixer", s.gain.mixer); put("vga", s.gain.vga)
        put("lnaAgc", s.gain.lnaAgc); put("mixerAgc", s.gain.mixerAgc)
        put("rtlAgc", s.rtlAgc); put("biasTee", s.biasTee); put("ppm", s.ppm)
        put("band433", s.band433); put("freq433", s.freq433); put("band868", s.band868); put("freq868", s.freq868); put("dwellSec", s.dwellSec)
        put("groups", JSONArray(s.groups.toList()))
        put("sensors", JSONObject().apply { s.sensors.forEach { (k, p) -> put(k, JSONObject().put("name", p.name).put("hidden", p.hidden).put("room", p.room).put("priority", p.priority).put("places", JSONArray(p.places.toList()))) } })
        put("mainSensor", s.mainSensor); put("onlyMine", s.onlyMine); put("showSignal", s.showSignal); put("lostAfterSec", s.lostAfterSec)
        put("hiddenMakers", JSONArray(s.hiddenMakers.toList()))
        put("tempUnit", s.tempUnit.name); put("windUnit", s.windUnit.name); put("pressureUnit", s.pressureUnit.name); put("rainUnit", s.rainUnit.name)
        put("sweepPreset", s.sweepPreset); put("sweepStartHz", s.sweepStartHz); put("sweepStopHz", s.sweepStopHz); put("sweepThresholdDb", s.sweepThresholdDb)
        put("demo", s.demo); put("autoStart", s.autoStart)
        put("webEnabled", s.webEnabled); put("webBackup", s.webBackup); put("webLocation", s.webLocation)
        put("webLat", s.webLat); put("webLon", s.webLon); put("webApiUrl", s.webApiUrl); put("webPressureMsl", s.webPressureMsl)
        put("webUpdateSec", s.webUpdateSec); put("webRetrySec", s.webRetrySec); put("webHistoryHours", s.webHistoryHours)
        put("locations", JSONArray().apply { s.locations.forEach { l -> put(JSONObject().put("id", l.id).put("name", l.name).put("lat", l.lat).put("lon", l.lon)) } })
        put("locationId", s.locationId); put("locationAuto", s.locationAuto); put("webFollowsLocation", s.webFollowsLocation); put("dashFilter", s.dashPlace)
    }

    private fun fromJson(o: JSONObject): WxSettings {
        val d = WxSettings()
        fun <E : Enum<E>> en(key: String, def: E, values: Array<E>): E = values.firstOrNull { it.name == o.optString(key) } ?: def
        val groups = o.optJSONArray("groups")?.let { a -> List(a.length()) { a.getString(it) }.toSet() } ?: d.groups
        var sensors = o.optJSONObject("sensors")?.let { so ->
            so.keys().asSequence().associateWith { k ->
                so.getJSONObject(k).let { SensorPrefs(it.optString("name"), it.optBoolean("hidden"), it.optString("room"), it.optInt("priority").coerceIn(0, 3),
                    it.optJSONArray("places")?.let { a -> List(a.length()) { i -> a.getString(i) }.toSet() } ?: emptySet()) }
            }
        } ?: emptyMap()
        // 0.1 / 0.2: the "Main" sensor becomes dashboard priority 1
        val oldMain = o.optString("mainSensor")
        if (oldMain.isNotBlank() && sensors.values.none { it.priority > 0 }) sensors = sensors + (oldMain to (sensors[oldMain] ?: SensorPrefs()).copy(priority = 1))
        return WxSettings(
            theme = o.optString("theme", d.theme),
            deviceType = en("deviceType", d.deviceType, DeviceType.values()),
            sampleRate = o.optInt("sampleRate", d.sampleRate),
            gain = GainSettings(
                mode = en("gainMode", d.gain.mode, GainMode.values()), preset = o.optInt("preset", d.gain.preset),
                lna = o.optInt("lna", d.gain.lna), mixer = o.optInt("mixer", d.gain.mixer), vga = o.optInt("vga", d.gain.vga),
                lnaAgc = o.optBoolean("lnaAgc"), mixerAgc = o.optBoolean("mixerAgc"),
            ),
            rtlAgc = o.optBoolean("rtlAgc", d.rtlAgc), biasTee = o.optBoolean("biasTee", d.biasTee), ppm = o.optInt("ppm", d.ppm),
            band433 = o.optBoolean("band433", d.band433), freq433 = o.optLong("freq433", d.freq433),
            band868 = o.optBoolean("band868", d.band868), freq868 = o.optLong("freq868", d.freq868),
            dwellSec = o.optInt("dwellSec", d.dwellSec), groups = groups, sensors = sensors,
            mainSensor = "", onlyMine = o.optBoolean("onlyMine", d.onlyMine), showSignal = o.optBoolean("showSignal", d.showSignal),
            hiddenMakers = o.optJSONArray("hiddenMakers")?.let { a -> List(a.length()) { a.getString(it) }.toSet() } ?: d.hiddenMakers, lostAfterSec = o.optInt("lostAfterSec", d.lostAfterSec),
            tempUnit = en("tempUnit", d.tempUnit, TempUnit.values()), windUnit = en("windUnit", d.windUnit, WindUnit.values()),
            pressureUnit = en("pressureUnit", d.pressureUnit, PressureUnit.values()), rainUnit = en("rainUnit", d.rainUnit, RainUnit.values()),
            sweepPreset = o.optString("sweepPreset", d.sweepPreset), sweepStartHz = o.optLong("sweepStartHz", d.sweepStartHz),
            sweepStopHz = o.optLong("sweepStopHz", d.sweepStopHz), sweepThresholdDb = o.optInt("sweepThresholdDb", d.sweepThresholdDb),
            demo = o.optBoolean("demo", d.demo), autoStart = o.optBoolean("autoStart", d.autoStart),
            webEnabled = o.optBoolean("webEnabled", d.webEnabled), webBackup = o.optBoolean("webBackup", d.webBackup),
            webLocation = o.optString("webLocation", d.webLocation), webLat = o.optDouble("webLat", d.webLat), webLon = o.optDouble("webLon", d.webLon),
            webApiUrl = o.optString("webApiUrl", d.webApiUrl), webPressureMsl = o.optBoolean("webPressureMsl", d.webPressureMsl),
            webUpdateSec = o.optInt("webUpdateSec", d.webUpdateSec).coerceIn(60, 86_400), webRetrySec = o.optInt("webRetrySec", d.webRetrySec).coerceIn(10, 3600),
            webHistoryHours = o.optInt("webHistoryHours", d.webHistoryHours).coerceIn(6, 48),
            locations = o.optJSONArray("locations")?.let { a ->
                List(a.length()) { i -> a.getJSONObject(i).let { l -> SavedLocation(l.optString("id"), l.optString("name"), l.optDouble("lat"), l.optDouble("lon")) } }
                    .filter { it.id.isNotBlank() && !it.lat.isNaN() && !it.lon.isNaN() }
            } ?: d.locations,
            locationId = o.optString("locationId", d.locationId), locationAuto = o.optBoolean("locationAuto", d.locationAuto),
            webFollowsLocation = o.optBoolean("webFollowsLocation", d.webFollowsLocation), dashPlace = o.optString("dashFilter", d.dashPlace),
        )
    }
}
