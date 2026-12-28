package de.wetterstation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.wetterstation.data.SensorPrefs
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import de.wetterstation.data.PLACE_CURRENT
import de.wetterstation.data.placeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import de.wetterstation.data.WxSettings
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.sensors.Metric
import de.wetterstation.sensors.Sensor
import de.wetterstation.ui.theme.LocalWx

/** Sort keys of the Sensors list; [descFirst] is the direction of the first tap. */
enum class SensorSort(val label: String, val descFirst: Boolean) {
    MAKER("Manufacturer", false), TEMP("Temp", true), TIME("Time", true), SIGNAL("Signal", true)
}

/** For the screenshot tool: the search text the Sensors screen starts with. */
var initialSensorQuery: String = ""

/** For the screenshot tool: the location the Sensors screen starts with ("" = All). */
var initialSensorPlace: String = PLACE_CURRENT

/**
 * Sensors: every received sensor (except hidden manufacturers) with room, name, dashboard priority and
 * shown / hidden; sort by manufacturer, temperature, last packet or signal; search by manufacturer or temperature.
 */
@Composable
fun SensorsScreen(engine: WeatherEngine, openSettings: () -> Unit) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val all by engine.sensorsUi.collectAsStateWithLifecycle()
    var sort by rememberSaveable { mutableStateOf(SensorSort.MAKER) }
    var desc by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf(initialSensorQuery) }
    var place by rememberSaveable { mutableStateOf(initialSensorPlace) }
    var resort by remember { mutableStateOf(0) }
    val u = Units(s)
    val placeId = placeFilter(place, s)
    val keySet = remember(all) { all.mapTo(HashSet()) { it.key } }
    val latest = rememberUpdatedState(all to s)
    // Filter and order are built off the UI thread (hundreds of sensors), with progress; they are taken when the sort, the
    // search, the location or the set of sensors changes, not on every packet: the list must not jump while you edit a sensor.
    val list by produceState(SensorList(), sort, desc, query, placeId, resort, keySet, s.hiddenMakers) {
        value = value.copy(loading = true, done = 0, total = latest.value.first.size)
        val (sensors, st) = latest.value
        val uu = Units(st)
        val built = withContext(Dispatchers.Default) {
            val shown = sensors.filter { it.maker !in st.hiddenMakers }
            val matches = ArrayList<Sensor>()
            shown.forEachIndexed { i, x ->
                if ((placeId == null || placeId in (st.sensors[x.key]?.places ?: emptySet())) && sensorMatches(x, st, uu, query)) matches += x
                if (i % 50 == 0) value = value.copy(done = i, total = shown.size)
            }
            SensorList(sortSensors(matches, sort, desc).map { it.key }, listOf(sort, desc, query, placeId, resort), shown.size, sensors.size - shown.size, false)
        }
        value = built
    }
    val byKey = remember(all) { all.associateBy { it.key } }
    val pick: (SensorSort) -> Unit = { k -> if (k == sort) desc = !desc else { sort = k; desc = k.descFirst } }
    var signalOf by remember { mutableStateOf<String?>(null) }
    val placeName = placeId?.let { id -> s.locations.firstOrNull { it.id == id }?.name }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 860.dp
        Column(Modifier.fillMaxSize()) {
            ScreenHeader("Sensors", if (list.order == null) "Loading ..." else "${list.order?.size} of ${list.shown} received sensors" +
                (placeName?.let { " at $it" } ?: "") + if (list.hiddenMakers > 0) " · ${list.hiddenMakers} of hidden manufacturers" else "") {
                if (wide) { PlacePicker(place, s, true) { place = it }; SortPills(sort, desc, true, pick) }
            }
            Column(Modifier.fillMaxSize().background(c.bg).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchField(query, Modifier.weight(1f).widthIn(max = 520.dp)) { query = it }
                    SmallButton("Re-sort") { resort++ }
                    SmallButton("Manufacturers") { openSettings() }
                }
                if (!wide) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { PlacePicker(place, s, false) { place = it }; SortPills(sort, desc, false, pick) }
                val order = list.order
                if (order == null || (list.loading && order.isEmpty())) {
                    LoadingRow("Loading sensors", list.done, list.total)
                    return@Column
                }
                if (list.loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = c.accent, trackColor = c.line)
                // a new sort, search, location or Re-sort starts at the top: else the grid keeps the previous first card in view
                // (lazy grids hold their position by key) and the top of the new order stays out of sight
                val grid = rememberLazyGridState()
                LaunchedEffect(list.request) { if (list.order != null) grid.scrollToItem(0) }
                LazyVerticalGrid(GridCells.Adaptive(420.dp), Modifier.fillMaxSize(), state = grid,
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (all.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Note("No sensor received yet.") }
                    else if (order.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Note(when {
                            query.isNotBlank() -> "No sensor matches \"$query\"" + (placeName?.let { " at $it" } ?: "") + "."
                            placeName != null -> "No sensor received at $placeName yet. Sensors are tagged with the current location when a packet comes in."
                            else -> "No sensor to show."
                        })
                    }
                    items(order.mapNotNull { byKey[it] }, key = { it.key }) { x -> SensorEditCard(engine, x, s, u) { signalOf = x.key } }
                }
            }
        }
    }
    signalOf?.let { k -> byKey[k]?.let { x -> SignalDialog(sensorName(x, s), x.signal) { signalOf = null } } }
}

/** The Sensors list as built in the background: [order] null until the first build is done. */
private data class SensorList(val order: List<String>? = null, val request: List<Any?> = emptyList(), val shown: Int = 0, val hiddenMakers: Int = 0, val loading: Boolean = true, val done: Int = 0, val total: Int = 0)

/** A progress ring with "what · done / total". */
@Composable
internal fun LoadingRow(what: String, done: Int, total: Int) {
    val c = LocalWx.current
    Row(Modifier.fillMaxWidth().padding(vertical = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(Modifier.size(28.dp), color = c.accent, strokeWidth = 3.dp)
        Spacer(Modifier.width(14.dp))
        Text(if (total > 0) "$what · $done / $total" else "$what ...", color = c.muted, fontSize = 14.sp)
    }
}

/** Location filter: the current location (default), All, or one of the stored locations (Settings > Location). */
@Composable
internal fun PlacePicker(place: String, s: WxSettings, onTop: Boolean, onPick: (String) -> Unit) {
    val c = LocalWx.current
    var open by remember { mutableStateOf(false) }
    val counts = remember(s.sensors, s.locations) { s.locations.associate { l -> l.id to s.sensors.values.count { l.id in it.places } } }
    val cur = s.locations.firstOrNull { it.id == s.locationId }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Location", color = if (onTop) c.topMuted else c.muted, fontSize = 12.sp)
        Box {
            val label = when {
                place == PLACE_CURRENT -> cur?.name?.let { "Here: $it" } ?: "All (no current location)"
                place.isEmpty() -> "All"
                else -> s.locations.firstOrNull { it.id == place }?.name ?: "All"
            }
            SmallButton("$label ▾", on = placeFilter(place, s) != null) { open = true }
            DropdownMenu(open, { open = false }) {
                @Composable fun opt(v: String, text: String) = DropdownMenuItem(
                    text = { Text(text, fontWeight = if (v == place) FontWeight.Bold else FontWeight.Normal) }, onClick = { onPick(v); open = false })
                opt(PLACE_CURRENT, "Current location" + (cur?.let { " (${it.name}, ${counts[it.id] ?: 0})" } ?: " (none yet)"))
                opt("", "All")
                s.locations.forEach { l -> opt(l.id, "${l.name} (${counts[l.id] ?: 0})") }
            }
        }
    }
}

@Composable
private fun SortPills(sort: SensorSort, desc: Boolean, onTop: Boolean, pick: (SensorSort) -> Unit) {
    val c = LocalWx.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Sort", color = if (onTop) c.topMuted else c.muted, fontSize = 12.sp)
        SensorSort.values().forEach { k ->
            SmallButton(k.label + if (k == sort) (if (desc) " ▼" else " ▲") else "", on = k == sort) { pick(k) }
        }
    }
}

@Composable
private fun SearchField(value: String, modifier: Modifier, onChange: (String) -> Unit) {
    val c = LocalWx.current
    Row(
        modifier.clip(RoundedCornerShape(8.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WxIcon(WxIcons.search, null, c.muted, 16.dp)
        Box(Modifier.weight(1f)) {
            BasicTextField(value, onChange, singleLine = true, textStyle = TextStyle(color = c.text, fontSize = 14.sp),
                cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
            if (value.isEmpty()) Text("Manufacturer or temperature: Bresser, 21, >20, 18..22", color = c.faint, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (value.isNotEmpty()) Box(Modifier.clip(RoundedCornerShape(6.dp)).clickable { onChange("") }.padding(2.dp)) {
            WxIcon(WxIcons.close, "Clear", c.muted, 16.dp)
        }
    }
}

private val NUM = "-?\\d+(?:[.,]\\d+)?"
private val RANGE = Regex("^($NUM)\\s*(?:\\.\\.|to)\\s*($NUM)$")
private val COMPARE = Regex("^([<>]=?)\\s*($NUM)$")
private val SINGLE = Regex("^($NUM)\\s*°?[cCfF]?$")

/**
 * Search: a number (21, 21.5), a comparison (>20, <=5) or a range (18..22) looks at the temperature in
 * the unit of the display; any other text at manufacturer, model, room and name.
 */
internal fun sensorMatches(x: Sensor, s: WxSettings, u: Units, query: String): Boolean {
    val q = query.trim()
    if (q.isEmpty()) return true
    fun d(t: String) = t.replace(',', '.').toDouble()
    val t = x.values[Metric.TEMP]?.let { u.temp(it) }
    RANGE.find(q)?.let { m -> val a = d(m.groupValues[1]); val b = d(m.groupValues[2]); return t != null && t >= minOf(a, b) && t <= maxOf(a, b) }
    COMPARE.find(q)?.let { m ->
        val v = d(m.groupValues[2])
        return t != null && when (m.groupValues[1]) { ">" -> t > v; ">=" -> t >= v; "<" -> t < v; else -> t <= v }
    }
    SINGLE.find(q)?.let { m ->
        val txt = m.groupValues[1]; val v = d(txt)
        // 21 finds 20.5 .. 21.4, 21.5 finds 21.45 .. 21.54
        return t != null && kotlin.math.abs(t - v) < if (txt.contains('.') || txt.contains(',')) 0.05 else 0.5
    }
    val p = s.sensors[x.key]
    return listOfNotNull(x.maker, x.model, x.id, p?.room, p?.name).any { it.contains(q, ignoreCase = true) }
}

internal fun sortSensors(list: List<Sensor>, sort: SensorSort, desc: Boolean): List<Sensor> {
    val cmp: Comparator<Sensor> = when (sort) {
        SensorSort.MAKER -> compareBy<Sensor, String>(String.CASE_INSENSITIVE_ORDER) { it.maker }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.model }
        SensorSort.TEMP -> compareBy { it.values[Metric.TEMP] ?: Double.NaN }
        SensorSort.TIME -> compareBy { it.lastSeenMs }
        SensorSort.SIGNAL -> compareBy { it.signal.lastOrNull()?.snrDb ?: Float.NaN }
    }
    // sensors without the value (no temperature, no signal) stay at the end in both directions
    fun missing(x: Sensor) = when (sort) {
        SensorSort.TEMP -> x.values[Metric.TEMP] == null
        SensorSort.SIGNAL -> x.signal.isEmpty()
        else -> false
    }
    val (with, without) = list.partition { !missing(it) }
    val sorted = with.sortedWith(if (desc) cmp.reversed().thenBy { it.firstSeenMs } else cmp.thenBy { it.firstSeenMs })
    return sorted + without.sortedBy { it.firstSeenMs }
}

/** One received sensor with its settings: shown / hidden, room, name, dashboard priority; tap the signal for its timeline. */
@Composable
private fun SensorEditCard(engine: WeatherEngine, x: Sensor, s: WxSettings, u: Units, onSignal: () -> Unit) {
    val c = LocalWx.current
    val p = s.sensors[x.key] ?: SensorPrefs()
    val live = System.currentTimeMillis() - x.lastSeenMs <= s.lostAfterSec * 1000L
    // always edit the current prefs (not the ones of the last composition)
    fun edit(f: (SensorPrefs) -> SensorPrefs) = engine.settings.update { it.copy(sensors = it.sensors + (x.key to f(it.sensors[x.key] ?: SensorPrefs()))) }
    fun setPriority(prio: Int) = engine.settings.update { st ->
        // one sensor per place: the one that had this priority before loses it
        val cleared = if (prio == 0) st.sensors else st.sensors.mapValues { (k, q) -> if (k != x.key && q.priority == prio) q.copy(priority = 0) else q }
        st.copy(sensors = cleared + (x.key to (cleared[x.key] ?: SensorPrefs()).copy(priority = prio)))
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.card)
            .border(1.dp, if (p.mine) c.accent.copy(alpha = 0.5f) else c.line, RoundedCornerShape(10.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Led(if (live) "ok" else "bad", 8.dp)
            Column(Modifier.weight(1f)) {
                Text(x.maker, color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text("${x.model} · ID ${x.id}" + if (x.channel != "-") " · ch ${x.channel}" else "", color = c.text, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            x.signal.lastOrNull()?.takeIf { s.showSignal }?.let { last ->
                Row(Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onSignal).padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SignalBars(last.snrDb, 14.dp)
                    Text("${num(last.snrDb.toDouble(), 0)} dB", color = signalColor(last.snrDb), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            // where the sensor was received (Settings > Location)
            val places = s.locations.filter { it.id in p.places }.map { it.name }
            if (places.isNotEmpty()) Text(places.first() + if (places.size > 1) " +${places.size - 1}" else "", color = c.muted, fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 120.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SmallButton("Show", on = !p.hidden) { edit { it.copy(hidden = false) } }
                SmallButton("Hide", on = p.hidden, onColor = c.muted) { edit { it.copy(hidden = true) } }
            }
        }
        // the live values tell which sensor is which (warm = indoors, the fridge, ...)
        val values = listOfNotNull(
            x.values[Metric.TEMP]?.let { "${num(u.temp(it), 1)} ${u.tempUnit}" },
            x.values[Metric.HUM]?.let { "${num(it, 0)} %" },
        ).joinToString(" · ")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (values.isNotEmpty()) Text(values, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(listOf("${x.count} packets", "last ${ago(x.lastSeenMs)}", if (x.freqHz > 0) (if (x.freqHz < 600_000_000L) "433 MHz" else "868 MHz") else "")
                .filter { it.isNotBlank() }.joinToString(" · "), color = c.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // the RSSI / SNR strip of the last transmissions, as on the dashboard tiles (Settings > Sensors > Signal)
        if (s.showSignal && x.signal.isNotEmpty()) SignalStrip(x.signal, Modifier.fillMaxWidth().height(22.dp).clip(RoundedCornerShape(4.dp)).clickable(onClick = onSignal))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RoomPicker(p.room) { r -> edit { it.copy(room = r) } }
            Box(Modifier.weight(1f)) { NameField(p.name, x.defaultName) { n -> edit { it.copy(name = n) } } }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Dashboard", color = c.muted, fontSize = 12.sp)
            Choice(listOf(0, 1, 2, 3), p.priority, { listOf("Auto", "Main", "Fallback 1", "Fallback 2")[it] }) { n -> setPriority(n) }
        }
    }
}
