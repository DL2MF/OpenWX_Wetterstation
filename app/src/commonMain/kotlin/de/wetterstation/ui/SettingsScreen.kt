package de.wetterstation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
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
import de.phoenixsdr.sdr.GainMode
import de.wetterstation.data.DeviceType
import de.wetterstation.data.PressureUnit
import de.wetterstation.data.RainUnit
import de.wetterstation.data.ROOMS
import de.wetterstation.data.SensorPrefs
import de.wetterstation.data.TempUnit
import de.wetterstation.data.WindUnit
import de.wetterstation.data.WxSettings
import de.wetterstation.engine.Place
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.ui.theme.LocalWx
import kotlinx.coroutines.launch
import java.io.File

private val TABS = listOf("Receiver", "Bands", "Sensors", "Location", "Web WX", "Units", "Display", "Data")

/** Index of the Web WX card in [TABS]. */
const val WEB_TAB = 4

/** Index of the Location card in [TABS]. */
const val LOCATION_TAB = 3

/** Index of the Sensors card in [TABS]. */
const val SENSORS_TAB = 2

/** Settings: receiver and gain, bands and switching, sensors (names, main sensor), units, theme, data. */
@Composable
fun SettingsScreen(engine: WeatherEngine, tab: Int = 0, openSensors: () -> Unit = {}, onTab: (Int) -> Unit = {}) {
    val c = LocalWx.current
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", "Receiver, bands, sensors, web service and display")
        BoxWithConstraints(Modifier.fillMaxSize().background(c.bg).padding(14.dp)) {
            val wide = maxWidth >= 760.dp
            val content = @Composable { m: Modifier ->
                Column(
                    m.clip(RoundedCornerShape(14.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(14.dp))
                        .verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (tab) {
                        0 -> ReceiverSettings(engine)
                        1 -> BandSettings(engine)
                        2 -> SensorSettings(engine, openSensors)
                        3 -> LocationSettings(engine)
                        4 -> WebWxSettings(engine)
                        5 -> UnitSettings(engine)
                        6 -> DisplaySettings(engine)
                        else -> DataSettings(engine)
                    }
                }
            }
            if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.width(190.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TABS.forEachIndexed { i, t ->
                        Text(
                            t, color = if (i == tab) c.accent else c.text, fontSize = 14.sp, fontWeight = if (i == tab) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(if (i == tab) c.accentBg else c.bg)
                                .clickable { onTab(i) }.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
                content(Modifier.weight(1f).fillMaxSize())
            } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Choice(TABS.indices.toList(), tab, { TABS[it] }) { onTab(it) }
                content(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    val c = LocalWx.current
    Text(title, color = c.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun ReceiverSettings(engine: WeatherEngine) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val st by engine.state.collectAsStateWithLifecycle()
    Section("Receiver")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Led(if (st.deviceReady) "ok" else "off")
        Text(st.deviceName?.let { "$it · ${st.deviceDetails}" } ?: "No receiver connected", color = c.text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    SettingRow("Receiver type", "Auto takes an Airspy first, then an RTL-SDR.") {
        Choice(DeviceType.values().toList(), s.deviceType, { it.label }) { t -> engine.settings.update { it.copy(deviceType = t) } }
    }
    SmallButton("Look for a receiver again") { engine.refreshDevices() }
    HorizontalDivider(color = c.line2)
    val rtl = st.deviceName == "RTL-SDR" || s.deviceType == DeviceType.RTLSDR
    Section("Gain")
    if (rtl) {
        Check("Tuner AGC", s.rtlAgc, "Automatic gain of the RTL-SDR tuner") { v -> engine.settings.update { it.copy(rtlAgc = v) } }
        if (!s.rtlAgc) SettingRow("Tuner gain", "Too much gain overloads with strong sensors nearby; 8-12 is a good start.") {
            ValueSlider(s.gain.lna, 0..14, { "$it / 14" }) { v -> engine.settings.update { it.copy(gain = it.gain.copy(lna = v)) } }
        }
    } else {
        Choice(listOf(GainMode.MANUAL, GainMode.SENSITIVITY, GainMode.LINEARITY), s.gain.mode, { it.name.lowercase().replaceFirstChar(Char::uppercase) }) { m ->
            engine.settings.update { it.copy(gain = it.gain.copy(mode = m)) }
        }
        if (s.gain.mode == GainMode.MANUAL) {
            SettingRow("LNA") { ValueSlider(s.gain.lna, 0..14) { v -> engine.settings.update { it.copy(gain = it.gain.copy(lna = v)) } } }
            SettingRow("Mixer") { ValueSlider(s.gain.mixer, 0..15) { v -> engine.settings.update { it.copy(gain = it.gain.copy(mixer = v)) } } }
            SettingRow("VGA") { ValueSlider(s.gain.vga, 0..15) { v -> engine.settings.update { it.copy(gain = it.gain.copy(vga = v)) } } }
        } else SettingRow("Preset") { ValueSlider(s.gain.preset, 0..21) { v -> engine.settings.update { it.copy(gain = it.gain.copy(preset = v)) } } }
    }
    Check("Bias-tee (antenna power)", s.biasTee, "Only for an active antenna or LNA that needs it") { v -> engine.settings.update { it.copy(biasTee = v) } }
    if (st.deviceReady) Note("Sample rate ${num(st.sampleRate / 1e6, 3)} MS/s (the lowest of the receiver: enough for rtl_433, least CPU).")
}

@Composable
private fun BandSettings(engine: WeatherEngine) {
    val s by engine.settings.state.collectAsStateWithLifecycle()
    Section("Bands")
    Note("One receiver hears about 1-2 MHz at a time, so 433 and 868 MHz cannot be received at once. With both bands on, " +
        "the receiver switches between them; sensors repeat every 30-60 s, so each band still catches nearly every sensor.", lines = 5)
    Check("433 MHz band", s.band433, "Most thermo / hygrometers and older weather stations") { v -> engine.settings.update { it.copy(band433 = v) } }
    if (s.band433) Choice(listOf(433_920_000L, 433_420_000L, 434_000_000L), s.freq433, { mhz(it, 2) }) { f -> engine.settings.update { it.copy(freq433 = f) } }
    Check("868 MHz band", s.band868, "Newer stations: Bresser 5/6/7-in-1, Fine Offset / Ecowitt EU, LaCrosse IT+, TFA KlimaLogg") { v -> engine.settings.update { it.copy(band868 = v) } }
    if (s.band868) Choice(listOf(868_300_000L, 868_950_000L, 868_100_000L), s.freq868, { mhz(it, 2) }) { f -> engine.settings.update { it.copy(freq868 = f) } }
    if (s.band433 && s.band868) SettingRow("Time per band", "How long the receiver stays on one band before it switches") {
        ValueSlider(s.dwellSec, 15..300, { "$it s" }) { v -> engine.settings.update { it.copy(dwellSec = v) } }
    }
    Check("Start receiving when the app starts", s.autoStart) { v -> engine.settings.update { it.copy(autoStart = v) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SensorSettings(engine: WeatherEngine, openSensors: () -> Unit) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val all by engine.sensorsUi.collectAsStateWithLifecycle()
    val u = Units(s)
    // always edit the current prefs (not the ones of the last composition)
    fun edit(key: String, f: (SensorPrefs) -> SensorPrefs) = engine.settings.update { it.copy(sensors = it.sensors + (key to f(it.sensors[key] ?: SensorPrefs()))) }
    fun setPriority(key: String, prio: Int) = engine.settings.update { st ->
        // one sensor per place: the one that had this priority before loses it
        val cleared = if (prio == 0) st.sensors else st.sensors.mapValues { (k, p) -> if (k != key && p.priority == prio) p.copy(priority = 0) else p }
        st.copy(sensors = cleared + (key to (cleared[key] ?: SensorPrefs()).copy(priority = prio)))
    }

    Section("Sensors")
    Note("Label your own sensors in the Sensors list (menu) with a room / place and a name, hide the neighbours' ones and give the dashboard its sensor: " +
        "priority 1 is the main sensor of the dashboard, 2 and 3 step in only while the ones before are lost. " +
        "Many sensors get a new ID after a battery change: label the new one then.", lines = 5)
    Section("Dashboard")
    val byPrio = (1..3).associateWith { n -> all.firstOrNull { s.sensors[it.key]?.priority == n } }
    (1..3).forEach { n ->
        val x = byPrio[n]
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(listOf("", "Main sensor", "Fallback 1", "Fallback 2")[n], color = c.muted, fontSize = 13.sp, modifier = Modifier.width(110.dp))
            Text(x?.let { sensorName(it, s) + (sensorRoom(it, s)?.let { r -> " · $r" } ?: "") } ?: if (n == 1) "automatic (weather station, else the first thermometer)" else "–",
                color = if (x != null) c.text else c.faint, fontSize = 13.sp, fontWeight = if (x != null) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (x != null) Led(if (System.currentTimeMillis() - x.lastSeenMs <= s.lostAfterSec * 1000L) "ok" else "bad", 8.dp)
        }
    }
    Check("Only my sensors on the dashboard", s.onlyMine, "Shows only sensors with a room, name or priority: the neighbours' ones stay in Decoder") { v ->
        engine.settings.update { it.copy(onlyMine = v) }
    }
    Check("Signal on the sensor tiles", s.showSignal, "Signal bars (SNR of the last packet) and the RSSI / SNR strip of the last 20 transmissions") { v ->
        engine.settings.update { it.copy(showSignal = v) }
    }
    SettingRow("Lost after", "A sensor counts as lost (red) after this time without a packet") {
        ValueSlider(s.lostAfterSec / 60, 2..60, { "$it min" }) { v -> engine.settings.update { it.copy(lostAfterSec = v * 60) } }
    }
    HorizontalDivider(color = c.line2)
    Section("Manufacturers")
    Note("Show or hide all sensors of a manufacturer (from the received sensors). Hidden ones stay out of the dashboard and the " +
        "Sensors list; Decoder still shows every packet.", lines = 3)
    val makers = all.groupBy { it.maker }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
    if (makers.isEmpty()) Note("No sensor received yet.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        makers.forEach { (m, list) ->
            val shown = m !in s.hiddenMakers
            SmallButton("${if (shown) "✓" else "✕"} $m (${list.size})", on = shown) {
                engine.settings.update { it.copy(hiddenMakers = if (shown) it.hiddenMakers + m else it.hiddenMakers - m) }
            }
        }
    }
    if (makers.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Show all") { engine.settings.update { it.copy(hiddenMakers = emptySet()) } }
        SmallButton("Hide all") { engine.settings.update { it.copy(hiddenMakers = makers.keys.toSet()) } }
    }
    HorizontalDivider(color = c.line2)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Note("Room, name, dashboard priority and shown / hidden of each sensor: in the Sensors list (${all.size} received).", modifier = Modifier.weight(1f), lines = 2)
        SmallButton("Open Sensors", on = true) { openSensors() }
    }
}

/** Room / place of a sensor from [ROOMS], as a drop-down button. */
@Composable
internal fun RoomPicker(room: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SmallButton(if (room.isBlank()) "Room ▾" else "$room ▾", on = room.isNotBlank()) { open = true }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text("No room") }, onClick = { onPick(""); open = false })
            ROOMS.forEach { r -> DropdownMenuItem(text = { Text(r, fontWeight = if (r == room) FontWeight.Bold else FontWeight.Normal) }, onClick = { onPick(r); open = false }) }
        }
    }
}

@Composable
internal fun NameField(value: String, hint: String, onChange: (String) -> Unit) {
    val c = LocalWx.current
    var text by remember(value) { mutableStateOf(value) }
    BasicTextField(
        text, { text = it; onChange(it) }, singleLine = true,
        textStyle = TextStyle(color = c.text, fontSize = 14.sp), cursorBrush = SolidColor(c.accent),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        decorationBox = { inner ->
            if (text.isEmpty()) Text("Own label, e.g. Terrace north ($hint)", color = c.faint, fontSize = 14.sp)
            inner()
        },
    )
}

@Composable
private fun WebWxSettings(engine: WeatherEngine) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val ws by engine.web.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var places by remember { mutableStateOf<List<Place>>(emptyList()) }
    var searchMsg by remember { mutableStateOf("") }
    fun set(change: (WxSettings) -> WxSettings) = engine.settings.update(change)

    Section("Web WX")
    Note("Backup when no sensor is in radio range: current weather and the last hours for your location from the Open-Meteo " +
        "web service (free, no API key), as in OpenWXStation. Needs an internet connection.", lines = 4)
    Check("Use the web service", s.webEnabled, "Shows the Web WX page and asks Open-Meteo at the interval below") { v -> set { it.copy(webEnabled = v) } }
    Check("Backup on the dashboard", s.webBackup, "Show the web weather on the dashboard while no sensor is received") { v -> set { it.copy(webBackup = v) } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Led(if (!s.webEnabled) "off" else if (ws.error != null) "bad" else if (ws.data != null) "ok" else "off")
        Text(
            when {
                !s.webEnabled -> "Off"
                ws.loading -> "Loading ..."
                ws.error != null -> "Error: ${ws.error}"
                else -> ws.data?.let { d -> "${d.location}: ${d.temp?.let { num(it, 1) + " °C" } ?: "–"}, ${d.condition} · updated ${ago(ws.lastTryMs)}" } ?: "No data yet"
            },
            color = c.text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        SmallButton("Refresh", enabled = s.webEnabled && !ws.loading) { engine.web.refresh() }
    }
    HorizontalDivider(color = c.line2)

    Section("Location")
    if (s.webFollowsLocation) Note("Follows the current location of Settings > Location (switch that off there to set an own Web WX place here).")
    SettingRow("Find a place", "Search by name (Open-Meteo geocoding), then pick it from the list") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { TextBox(query, "Town or city, e.g. Hannover") { query = it } }
            SmallButton("Find", on = true, enabled = query.isNotBlank()) {
                searchMsg = "Searching ..."
                scope.launch {
                    engine.web.search(query).onSuccess { places = it; searchMsg = if (it.isEmpty()) "No place found." else "" }
                        .onFailure { places = emptyList(); searchMsg = "Search failed: ${it.message}" }
                }
            }
        }
    }
    if (searchMsg.isNotEmpty()) Note(searchMsg)
    places.forEach { p ->
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(c.card2).border(1.dp, c.line2, RoundedCornerShape(9.dp))
                .clickable { set { it.copy(webLocation = p.name, webLat = p.lat, webLon = p.lon) }; places = emptyList(); query = "" }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WxIcon(WxIcons.globe, null, c.accent, 16.dp)
            Text(p.name, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(p.region, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("${num(p.lat, 3)}, ${num(p.lon, 3)}", color = c.faint, fontSize = 11.sp)
        }
    }
    SettingRow("Name", "Shown on the Web WX page and the dashboard") {
        TextBox(s.webLocation, "Location name") { n -> set { it.copy(webLocation = n) } }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) {
            SettingRow("Latitude", "-90 .. 90, north positive") {
                NumberBox(s.webLat, -90.0..90.0) { v -> set { it.copy(webLat = v) } }
            }
        }
        Box(Modifier.weight(1f)) {
            SettingRow("Longitude", "-180 .. 180, east positive") {
                NumberBox(s.webLon, -180.0..180.0) { v -> set { it.copy(webLon = v) } }
            }
        }
    }
    HorizontalDivider(color = c.line2)

    Section("Request")
    SettingRow("API URL", "Open-Meteo forecast endpoint (or a compatible / self-hosted one)") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { TextBox(s.webApiUrl, WxSettings().webApiUrl) { u -> set { it.copy(webApiUrl = u.trim()) } } }
            SmallButton("Default") { set { it.copy(webApiUrl = WxSettings().webApiUrl) } }
        }
    }
    SettingRow("Pressure", "Sea level (msl, as weather maps) or at the station (surface)") {
        Choice(listOf(true, false), s.webPressureMsl, { if (it) "Sea level (msl)" else "Station (surface)" }) { v -> set { it.copy(webPressureMsl = v) } }
    }
    SettingRow("Update interval", "Open-Meteo updates its model data every 15 minutes") {
        ValueSlider(s.webUpdateSec / 60, 1..60, { "$it min" }) { v -> set { it.copy(webUpdateSec = v * 60) } }
    }
    SettingRow("Retry after an error") {
        ValueSlider(s.webRetrySec, 10..300, { "$it s" }) { v -> set { it.copy(webRetrySec = v) } }
    }
    SettingRow("History", "Hours shown in the Web WX charts") {
        ValueSlider(s.webHistoryHours, 6..48, { "$it h" }) { v -> set { it.copy(webHistoryHours = v) } }
    }
    Note("Weather data by Open-Meteo.com, licensed CC BY 4.0; free for non-commercial use.")
}

/** One-line text input in the style of the settings cards. */
@Composable
private fun TextBox(value: String, hint: String, onChange: (String) -> Unit) {
    val c = LocalWx.current
    var text by remember(value) { mutableStateOf(value) }
    BasicTextField(
        text, { text = it; onChange(it) }, singleLine = true,
        textStyle = TextStyle(color = c.text, fontSize = 14.sp), cursorBrush = SolidColor(c.accent),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        decorationBox = { inner ->
            if (text.isEmpty()) Text(hint, color = c.faint, fontSize = 14.sp)
            inner()
        },
    )
}

/** Decimal input: takes the value once it parses and lies in [range]; red border while it does not. */
@Composable
private fun NumberBox(value: Double, range: ClosedFloatingPointRange<Double>, onChange: (Double) -> Unit) {
    val c = LocalWx.current
    var text by remember { mutableStateOf(num(value, 4)) }
    // a new value from outside (a found place) replaces the text; own typing keeps it as typed
    LaunchedEffect(value) { if (text.replace(',', '.').toDoubleOrNull() != value) text = num(value, 4) }
    val ok = text.replace(',', '.').toDoubleOrNull()?.let { it in range } == true
    BasicTextField(
        text, { t -> text = t; t.replace(',', '.').toDoubleOrNull()?.takeIf { it in range }?.let(onChange) }, singleLine = true,
        textStyle = TextStyle(color = c.text, fontSize = 14.sp), cursorBrush = SolidColor(c.accent),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.card)
            .border(1.dp, if (ok) c.line else c.bad, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

@Composable
private fun UnitSettings(engine: WeatherEngine) {
    val s by engine.settings.state.collectAsStateWithLifecycle()
    Section("Units")
    SettingRow("Temperature") { Choice(TempUnit.values().toList(), s.tempUnit, { it.label }) { u -> engine.settings.update { it.copy(tempUnit = u) } } }
    SettingRow("Wind") { Choice(WindUnit.values().toList(), s.windUnit, { it.label }) { u -> engine.settings.update { it.copy(windUnit = u) } } }
    SettingRow("Pressure") { Choice(PressureUnit.values().toList(), s.pressureUnit, { it.label }) { u -> engine.settings.update { it.copy(pressureUnit = u) } } }
    SettingRow("Rain") { Choice(RainUnit.values().toList(), s.rainUnit, { it.label }) { u -> engine.settings.update { it.copy(rainUnit = u) } } }
}

@Composable
private fun DisplaySettings(engine: WeatherEngine) {
    val s by engine.settings.state.collectAsStateWithLifecycle()
    Section("Display")
    SettingRow("Theme", "Day (light), Night (dark) or as the system") {
        Choice(listOf("light", "dark", "system"), s.theme, { mapOf("light" to "Day", "dark" to "Night", "system" to "System")[it]!! }) { t ->
            engine.settings.update { it.copy(theme = t) }
        }
    }
    SettingRow("Language") { Choice(listOf("English"), "English", { it }) {} }
}

@Composable
private fun DataSettings(engine: WeatherEngine) {
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val ui = LocalUiPlatform.current
    Section("Data")
    val dir = File(engine.platform.filesDir, "history")
    Note("History: one CSV file per month (time;sensor;metric;value) in ${dir.absolutePath}. The app never deletes it; " +
        "the dashboard shows the last 24 hours.", lines = 4)
    SmallButton("Open the history folder") { ui.openFolder(dir) }
    Check("Demo sensors", s.demo, "Synthetic sensors (models named Demo-...) to try the dashboard without a receiver; not saved") { v ->
        engine.settings.update { it.copy(demo = v) }
    }
}

@Composable
private fun LocationSettings(engine: WeatherEngine) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val ls by engine.locations.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var places by remember { mutableStateOf<List<Place>>(emptyList()) }
    var searchMsg by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var newLat by remember { mutableStateOf(s.webLat) }
    var newLon by remember { mutableStateOf(s.webLon) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    val cur = s.locations.firstOrNull { it.id == s.locationId }

    Section("Location")
    Note("Where the receiver is. Every sensor received here is tagged with the current location, so the dashboard and the Sensors " +
        "list can show the sensors of one place (home, holiday flat, ...). Automatic uses the device position (Android: Wi-Fi / cell / GPS, " +
        "with your permission) at the start and every 30 min; a stored location within 3 km is used again. Without a device position " +
        "(PC) the internet address is only offered as a suggestion, as it is often 10+ km off.", lines = 6)
    SettingRow("Mode") {
        Choice(listOf(true, false), s.locationAuto, { if (it) "Automatic" else "Manual" }) { v -> engine.settings.update { it.copy(locationAuto = v) } }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Led(if (cur != null) "ok" else "off")
        Column(Modifier.weight(1f)) {
            Text(cur?.let { "${it.name} · ${num(it.lat, 4)}, ${num(it.lon, 4)}" } ?: "No current location",
                color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (ls.status.isNotEmpty()) Text(ls.status, color = c.muted, fontSize = 12.sp, maxLines = 2)
        }
        SmallButton(if (ls.busy) "Finding ..." else "Detect now", on = true, enabled = !ls.busy) { engine.locations.detect() }
    }
    ls.suggestion?.let { g ->
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.card2).border(1.dp, c.warn.copy(alpha = 0.6f), RoundedCornerShape(10.dp)).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Suggestion: ${g.name ?: "unknown place"} (internet address)", color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("${num(g.lat, 4)}, ${num(g.lon, 4)} · approximate, check the name and position", color = c.muted, fontSize = 11.sp)
            }
            SmallButton("Add as location") { engine.locations.acceptSuggestion() }
        }
    }
    Check("Web WX uses this location", s.webFollowsLocation, "The web weather is for the current location") { v ->
        engine.settings.update { it.copy(webFollowsLocation = v) }
        if (v) cur?.let { engine.locations.select(it.id) }
    }
    HorizontalDivider(color = c.line2)

    Section("Stored locations (${s.locations.size})")
    if (s.locations.isEmpty()) Note("None yet: detect one or add one below.")
    s.locations.forEach { l ->
        val current = l.id == s.locationId
        val count = s.sensors.values.count { l.id in it.places }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.card2)
                .border(1.dp, if (current) c.accent.copy(alpha = 0.6f) else c.line2, RoundedCornerShape(10.dp)).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SmallButton(if (current) "Current" else "Use", on = current) { engine.locations.select(l.id) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextBox(l.name, "Name") { n -> engine.locations.rename(l.id, n) }
                Text("${num(l.lat, 4)}, ${num(l.lon, 4)} · $count sensors", color = c.muted, fontSize = 11.sp)
            }
            if (confirmDelete == l.id) {
                SmallButton("Delete", on = true, onColor = c.bad) { engine.locations.remove(l.id); confirmDelete = null }
                SmallButton("Keep") { confirmDelete = null }
            } else Box(Modifier.clip(RoundedCornerShape(6.dp)).clickable { confirmDelete = l.id }.padding(6.dp)) {
                WxIcon(WxIcons.trash, "Delete", c.muted, 18.dp)
            }
        }
    }
    HorizontalDivider(color = c.line2)

    Section("Add a location")
    SettingRow("Find a place", "Search by name (Open-Meteo geocoding), then pick it: it is stored and becomes current") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { TextBox(query, "Town or city, e.g. Hannover") { query = it } }
            SmallButton("Find", on = true, enabled = query.isNotBlank()) {
                searchMsg = "Searching ..."
                scope.launch {
                    engine.web.search(query).onSuccess { places = it; searchMsg = if (it.isEmpty()) "No place found." else "" }
                        .onFailure { places = emptyList(); searchMsg = "Search failed: ${it.message}" }
                }
            }
        }
    }
    if (searchMsg.isNotEmpty()) Note(searchMsg)
    places.forEach { p ->
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(c.card2).border(1.dp, c.line2, RoundedCornerShape(9.dp))
                .clickable { engine.locations.select(engine.locations.add(p.name, p.lat, p.lon)); places = emptyList(); query = "" }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WxIcon(WxIcons.globe, null, c.accent, 16.dp)
            Text(p.name, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(p.region, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("${num(p.lat, 3)}, ${num(p.lon, 3)}", color = c.faint, fontSize = 11.sp)
        }
    }
    SettingRow("Or by coordinates", "Name, latitude (north +) and longitude (east +)") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1.4f)) { TextBox(newName, "Name") { newName = it } }
            Box(Modifier.weight(1f)) { NumberBox(newLat, -90.0..90.0) { newLat = it } }
            Box(Modifier.weight(1f)) { NumberBox(newLon, -180.0..180.0) { newLon = it } }
            SmallButton("Add") { engine.locations.select(engine.locations.add(newName, newLat, newLon)); newName = "" }
        }
    }
}
