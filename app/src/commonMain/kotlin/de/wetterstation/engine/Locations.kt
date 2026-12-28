package de.wetterstation.engine

import de.wetterstation.data.SavedLocation
import de.wetterstation.data.SettingsStore
import de.wetterstation.data.SensorPrefs
import de.wetterstation.sensors.SensorRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** A position fix; [name] when the source knows the place (city). */
data class GeoFix(val lat: Double, val lon: Double, val name: String?, val source: String, val accuracyM: Float = 0f)

/** The device's own position (Android: network / GPS); throws with the reason (no permission, location off, no fix). Null on a PC. */
object DeviceLocator {
    @Volatile var locate: (suspend () -> GeoFix)? = null
}

/**
 * [suggestion]: a position from the internet address. It is only offered, never used on its own: it is the place of
 * the provider's node (often the next town, 10+ km off) and would tag sensors with a wrong location.
 */
data class LocationState(val busy: Boolean = false, val status: String = "", val lastFix: GeoFix? = null, val suggestion: GeoFix? = null)

/**
 * Settings > Location: the stored locations, the current one (picked by hand or found automatically) and
 * the tags of the sensors: every sensor received while a location is current is tagged with it.
 */
class Locations(private val settings: SettingsStore, private val registry: SensorRegistry) {
    private val scope = CoroutineScope(Dispatchers.Default)
    private val _state = MutableStateFlow(LocationState())
    val state: StateFlow<LocationState> = _state.asStateFlow()

    /** Wall clock since the current location is current (this run): only packets from then on are tagged. */
    @Volatile private var currentSince = System.currentTimeMillis()
    private val detecting = java.util.concurrent.atomic.AtomicBoolean(false)
    private var autoJob: Job? = null

    init {
        // tag sensors received at the current location
        scope.launch {
            combine(registry.sensors, settings.state.map { it.locationId }.distinctUntilChanged()) { list, id -> list to id }.collect { (list, id) ->
                if (id.isBlank()) return@collect
                val since = currentSince
                val s = settings.value
                val untagged = list.filter { it.lastSeenMs >= since && id !in (s.sensors[it.key]?.places ?: emptySet()) }.map { it.key }
                if (untagged.isNotEmpty()) settings.update { st ->
                    st.copy(sensors = st.sensors + untagged.associateWith { k -> (st.sensors[k] ?: SensorPrefs()).let { p -> p.copy(places = p.places + id) } })
                }
            }
        }
        // automatic: at start and every 30 min (a tablet may travel)
        scope.launch {
            settings.state.map { it.locationAuto }.distinctUntilChanged().collect { auto ->
                autoJob?.cancel()
                if (auto) autoJob = scope.launch { while (true) { detect(); delay(30 * 60_000L) } }
            }
        }
    }

    /** Makes [id] the current location (and the Web WX location, if it follows). */
    fun select(id: String) {
        val l = settings.value.locations.firstOrNull { it.id == id } ?: return
        if (settings.value.locationId != id) currentSince = System.currentTimeMillis()
        settings.update { st ->
            if (st.webFollowsLocation) st.copy(locationId = id, webLocation = l.name, webLat = l.lat, webLon = l.lon) else st.copy(locationId = id)
        }
    }

    /** Stores a location (from the search or typed coordinates); returns its id. */
    fun add(name: String, lat: Double, lon: Double): String {
        val id = "loc" + System.currentTimeMillis().toString(36)
        settings.update { it.copy(locations = it.locations + SavedLocation(id, name.ifBlank { "%.3f, %.3f".format(java.util.Locale.US, lat, lon) }, lat, lon)) }
        return id
    }

    fun rename(id: String, name: String) = settings.update { st ->
        val list = st.locations.map { if (it.id == id) it.copy(name = name) else it }
        val cur = list.firstOrNull { it.id == st.locationId }
        if (st.locationId == id && st.webFollowsLocation && cur != null) st.copy(locations = list, webLocation = cur.name) else st.copy(locations = list)
    }

    /** Removes a stored location and its tags on the sensors. */
    fun remove(id: String) = settings.update { st ->
        st.copy(
            locations = st.locations.filter { it.id != id },
            locationId = if (st.locationId == id) "" else st.locationId,
            sensors = st.sensors.mapValues { (_, p) -> if (id in p.places) p.copy(places = p.places - id) else p },
        )
    }

    /**
     * Finds the device position and makes the nearest stored location (within 3 km) or a new one current.
     * Without a device position (PC, no permission, location off) the internet address is only offered as a suggestion.
     */
    fun detect() {
        // one search at a time (the 30 min loop, "Detect now" and the permission answer can call together)
        if (!detecting.compareAndSet(false, true)) return
        scope.launch {
          try {
            _state.value = _state.value.copy(busy = true, status = "Finding the device position ...", suggestion = null)
            val dev = DeviceLocator.locate
            val device = if (dev == null) Result.failure(IllegalStateException("No device position on this computer"))
                else runCatching { withTimeoutOrNull(75_000) { dev() } ?: error("No position within 75 s") }
            val fix = device.getOrNull()
            if (fix == null) {
                val why = device.exceptionOrNull()?.message ?: "No device position"
                _state.value = _state.value.copy(status = "$why. Looking up the internet address ...")
                val ip = runCatching { ipFix() }.getOrNull()
                _state.value = LocationState(false,
                    if (ip != null) "$why. The internet address points to ${ip.name ?: "an unknown place"} (approximate, often 10+ km off): add it only if that is right."
                    else "$why, and the internet address gave no position.", _state.value.lastFix, ip)
                return@launch
            }
            val named = if (fix.name != null) fix else fix.copy(name = runCatching { reverseName(fix.lat, fix.lon) }.getOrNull())
            // the same place again: within 3 km (or twice the fix accuracy: "approximate" Android positions are snapped
            // to a ~2 km grid), or the same place name within 10 km
            val reach = maxOf(3.0, 2.0 * named.accuracyM / 1000.0 + 0.5)
            val near = settings.value.locations.map { it to km(it.lat, it.lon, named.lat, named.lon) }
                .filter { (l, d) -> d <= reach || (d <= 10.0 && named.name != null && l.name.equals(named.name, ignoreCase = true)) }
                .minByOrNull { it.second }?.first
            val id = near?.id ?: add(named.name ?: "", named.lat, named.lon)
            select(id)
            val name = settings.value.locations.firstOrNull { it.id == id }?.name ?: ""
            _state.value = LocationState(false, "$name · ${named.source}, ${if (near == null) "new location" else "stored one, %.1f km".format(java.util.Locale.US, km(near.lat, near.lon, named.lat, named.lon))}", named)
          } finally { detecting.set(false) }
        }
    }

    /** Stores the internet-address suggestion as a location and makes it current. */
    fun acceptSuggestion() {
        val g = _state.value.suggestion ?: return
        select(add(g.name ?: "", g.lat, g.lon))
        _state.value = _state.value.copy(suggestion = null, status = "Added ${g.name ?: "the location"} (from the internet address)")
    }

    /** Place name of a position (OpenStreetMap Nominatim): town, village or suburb. */
    private suspend fun reverseName(lat: Double, lon: Double): String? = withContext(Dispatchers.IO) {
        val c = java.net.URI("https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=14&lat=$lat&lon=$lon").toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "OpenWX-Wetterstation/1.0")
        try {
            val a = JSONObject(c.inputStream.bufferedReader().readText()).optJSONObject("address") ?: return@withContext null
            listOf("village", "town", "city", "suburb", "hamlet", "municipality").firstNotNullOfOrNull { k -> a.optString(k).ifBlank { null } }
        } finally { c.disconnect() }
    }

    /** City and position from the internet address (ipwho.is): good to a few km, the place of the provider's node. */
    private suspend fun ipFix(): GeoFix? = withContext(Dispatchers.IO) {
        val c = java.net.URI("https://ipwho.is/?fields=success,city,latitude,longitude").toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "OpenWX-Wetterstation")
        try {
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            if (!o.optBoolean("success")) null else GeoFix(o.getDouble("latitude"), o.getDouble("longitude"), o.optString("city").ifBlank { null }, "internet address")
        } finally { c.disconnect() }
    }

    companion object {
        /** Great-circle distance, km. */
        fun km(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = Math.PI / 180
            val a = sin((lat2 - lat1) * r / 2).pow(2) + cos(lat1 * r) * cos(lat2 * r) * sin((lon2 - lon1) * r / 2).pow(2)
            return 2 * 6371.0 * asin(sqrt(a))
        }
    }
}
