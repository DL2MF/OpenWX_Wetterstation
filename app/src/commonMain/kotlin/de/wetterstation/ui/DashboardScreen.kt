package de.wetterstation.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.wetterstation.data.WxSettings
import de.wetterstation.data.placeFilter
import de.wetterstation.engine.RxMode
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.sensors.Derived
import de.wetterstation.sensors.Metric
import de.wetterstation.sensors.Plausible
import de.wetterstation.sensors.Sensor
import de.wetterstation.sensors.SensorGroup
import de.wetterstation.sensors.SensorRegistry
import de.wetterstation.ui.theme.LocalWx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The sensors the dashboard shows: received now (within "lost after"), current values plausible, their group
 * switched on, not hidden, at the chosen location (only the user's own with "only my sensors"). A lost sensor
 * or one with impossible values (128 °C, 110 %) is not shown: the dashboard shows no obsolete or invalid data.
 * Order: dashboard priority, then own (labelled) ones, then the rest.
 */
fun visibleSensors(list: List<Sensor>, s: WxSettings, now: Long = System.currentTimeMillis()): List<Sensor> = list.filter { x ->
    val p = s.sensors[x.key]
    isLive(x, s, now) && Plausible.current(x.values) &&
    x.group.key in s.groups && p?.hidden != true && x.hasWeather && x.maker !in s.hiddenMakers &&
        placeFilter(s.dashPlace, s).let { id -> id == null || id in (p?.places ?: emptySet()) } &&
        x.group != SensorGroup.OTHER && x.group != SensorGroup.TPMS && (!s.onlyMine || p?.mine == true)
}.sortedWith(compareBy(
    { s.sensors[it.key]?.priority?.takeIf { p -> p > 0 } ?: 9 },
    { if (s.sensors[it.key]?.mine == true) 0 else 1 },
    { it.group.ordinal }, { it.firstSeenMs },
))

/** Wind for the tiles and charts: the main sensor's, else the first live sensor with wind (a weather station nearby). */
fun windSource(main: Sensor, list: List<Sensor>): Sensor? = if (hasWind(main)) main else list.firstOrNull { hasWind(it) }

/** Rain for the tiles and charts: the main sensor's, else the first live sensor with a rain counter. */
fun rainSource(main: Sensor, list: List<Sensor>): Sensor? = if (Metric.RAIN in main.values) main else list.firstOrNull { Metric.RAIN in it.values }

/** Received within "lost after". */
fun isLive(x: Sensor, s: WxSettings, now: Long = System.currentTimeMillis()) = now - x.lastSeenMs <= s.lostAfterSec * 1000L

/** The sensor's label: own name, else its room, else model and channel. */
fun sensorName(x: Sensor, s: WxSettings): String {
    val p = s.sensors[x.key]
    return p?.name?.takeIf { it.isNotBlank() } ?: p?.room?.takeIf { it.isNotBlank() } ?: x.defaultName
}

/** The room / place of a sensor when it has its own name besides (shown as a tag). */
fun sensorRoom(x: Sensor, s: WxSettings): String? = s.sensors[x.key]?.takeIf { it.name.isNotBlank() }?.room?.takeIf { it.isNotBlank() }

/**
 * The hero sensor, from the live sensors of [visibleSensors] only. With dashboard priorities: priority 1, else the
 * next one (2, 3) that is received; if none of them is, the automatic choice. Automatic: a weather station, else
 * the first thermometer.
 */
fun mainSensor(list: List<Sensor>, s: WxSettings, now: Long = System.currentTimeMillis()): Sensor? {
    val live = list.filter { isLive(it, s, now) }
    live.filter { (s.sensors[it.key]?.priority ?: 0) > 0 }.minByOrNull { s.sensors[it.key]!!.priority }?.let { return it }
    return live.firstOrNull { it.group == SensorGroup.WEATHER }
        ?: live.firstOrNull { Metric.TEMP in it.values && Metric.HUM in it.values } ?: live.firstOrNull { Metric.TEMP in it.values }
}

@Composable
private fun clock(): Long {
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(5_000); value = System.currentTimeMillis() } }
    return now
}

/** Chart maximised when the dashboard opens (screenshot tool); null = the four charts. */
var initialMaxChart: String? = null

@Composable
fun DashboardScreen(engine: WeatherEngine, openWeb: () -> Unit = {}) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val st by engine.state.collectAsStateWithLifecycle()
    val all by engine.sensorsUi.collectAsStateWithLifecycle()
    val ws by engine.web.state.collectAsStateWithLifecycle()
    val bannerClosedUntil by engine.backupBannerClosedUntil.collectAsStateWithLifecycle()
    val now = clock()
    var maxChart by rememberSaveable { mutableStateOf(initialMaxChart) }
    val sensors = remember(all, s, now / 15_000) { visibleSensors(all, s, now) }
    val main = mainSensor(sensors, s, now)
    val u = Units(s)
    val charts = rememberCharts(engine, sensors, main, s)

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Dashboard", headerSub(st.band?.name, sensors.size, st.running)) {
            if (s.locations.isNotEmpty()) PlacePicker(s.dashPlace, s, true) { id -> engine.settings.update { it.copy(dashPlace = id) } }
            if (st.running && st.mode == RxMode.RECEIVE) BigButton("Stop", c.bad, WxIcons.stop) { engine.setRunning(false) }
            else BigButton("Start", c.ok, WxIcons.play) { engine.setRunning(true, RxMode.RECEIVE) }
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(c.bg)) {
            val w = maxWidth
            val viewH = maxHeight
            val cols = when {
                w >= 760.dp -> 4
                else -> 1
            }
            // Lazy: hundreds of received sensors must not all be composed (only the visible rows are)
            val perRow = when { w >= 1180.dp -> 4; w >= 760.dp -> 3; w >= 560.dp -> 2; else -> 1 }
            val live = sensors.any { now - it.lastSeenMs <= s.lostAfterSec * 1000L }
            val web = ws.data
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // Web WX backup: no sensor heard within "lost after" -> the web weather of the location first
                if (!live && s.webEnabled && s.webBackup && web != null) item(key = "web") {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        // closed by the user: back after 4 h or at the next start of the app
                        if (now >= bannerClosedUntil) BackupBanner(engine, main != null, openWeb)
                        WebWxTiles(web, s, w, charts = main == null)
                        if (main != null) Text("Last received sensors", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (main == null) {
                    if (web == null || !s.webEnabled || !s.webBackup) item(key = "empty") { EmptyState(engine, st.deviceReady, st.status) }
                    return@LazyColumn
                }
                // row 1: hero + wind + humidity / rain
                item(key = "tiles") {
                    val tiles: List<@Composable (Modifier) -> Unit> = listOfNotNull(
                        { m -> HeroTile(main, s, u, now, m) },
                        windSource(main, sensors)?.let { wx -> { m: Modifier -> WindTile(engine, wx, u, if (wx === main) null else sensorName(wx, s), m) } },
                        // humidity of the hero sensor, else of the first live sensor that has one (named in the tile)
                        { m -> HumidityTile(if (Metric.HUM in main.values) main else sensors.firstOrNull { Metric.HUM in it.values } ?: main,
                            if (Metric.HUM in main.values) null else sensors.firstOrNull { Metric.HUM in it.values }?.let { sensorName(it, s) }, m) },
                        rainSource(main, sensors)?.let { rx -> { m: Modifier -> RainTile(rx, u, if (rx === main) null else sensorName(rx, s), m) } } ?: { m -> ClimateTile(main, sensors.firstOrNull { Metric.HUM in it.values }, u, m) },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { Grid(tiles, minOf(cols, tiles.size), height = 230.dp) }
                }
                // row 2: charts (built in the background; values checked for plausibility; one chart can fill the chart area)
                item(key = "charts") { Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { ChartArea(charts, main, sensors, s, u, cols, viewH, maxChart) { maxChart = it } } }
                item(key = "sensorsTitle") { Text("Sensors (${sensors.size})", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp)) }
                // row 3: every sensor, a row at a time
                items(sensors.chunked(perRow), key = { row -> "row:" + row.first().key }) { row ->
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Grid(row.map { x -> @Composable { m: Modifier -> SensorCard(x, s, u, now, m) } }, perRow, height = 176.dp)
                    }
                }
            }
        }
    }
}

/** Chart lines of the dashboard, built off the UI thread; [done] / [total] while they are being built. */
private class ChartSet(val temp: List<ChartLine>, val hum: List<ChartLine>, val wind: List<ChartLine>, val rain: Pair<LongArray, FloatArray>?)
private data class ChartState(val data: ChartSet? = null, val done: Int = 0, val total: Int = 0)

private const val DAY = 24 * 3_600_000L

/** Time range per dashboard chart (temp, hum, wind, rain); kept while the app runs. */
private val chartSpans = mutableStateMapOf<String, Long>()
private val SPANS = listOf("24 h" to DAY, "3 d" to 3 * DAY, "7 d" to 7 * DAY)
private fun span(k: String) = chartSpans[k] ?: DAY
private fun spanLabel(ms: Long) = SPANS.firstOrNull { it.second == ms }?.first ?: "24 h"

/** Long ranges: averages into at most [n] points so a 7-day line stays light to draw. */
private fun thin(t: LongArray, v: FloatArray, n: Int = 700): Pair<LongArray, FloatArray> {
    if (t.size <= n) return t to v
    val per = (t.size + n - 1) / n
    val m = (t.size + per - 1) / per
    val tt = LongArray(m); val vv = FloatArray(m)
    for (i in 0 until m) {
        val a = i * per; val b = minOf(t.size, a + per)
        var s = 0f; for (j in a until b) s += v[j]
        tt[i] = t[(a + b - 1) / 2]; vv[i] = s / (b - a)
    }
    return tt to vv
}

/** 24 h / 3 d / 7 d pills in a chart tile's title row. */
@Composable
private fun SpanPicker(k: String) {
    val c = LocalWx.current
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        SPANS.forEach { (label, ms) ->
            val on = span(k) == ms
            Text(label, color = if (on) c.text else c.muted, fontSize = 11.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (on) c.line else Color.Transparent)
                    .clickable { chartSpans[k] = ms }.padding(horizontal = 7.dp, vertical = 3.dp))
        }
    }
}

/**
 * Builds the chart lines in the background: every 20 s and when the visible sensors or the main sensor change.
 * Stops at 4 plausible lines per chart instead of reading the history of every sensor.
 */
@Composable
private fun rememberCharts(engine: WeatherEngine, sensors: List<Sensor>, main: Sensor?, s: WxSettings): ChartState {
    val c = LocalWx.current
    val latest = androidx.compose.runtime.rememberUpdatedState(Triple(sensors, main, s))
    val keys = remember(sensors) { sensors.map { it.key } }
    val units = Triple(s.tempUnit, s.windUnit, s.rainUnit)
    val spans = listOf("temp", "hum", "wind", "rain").map { span(it) }
    val state by produceState(ChartState(), keys, main?.key, units, c, spans) {
        while (true) {
            val (list, m, st) = latest.value
            if (m != null) {
                val u = Units(st)
                val reg = engine.registry
                val built = withContext(Dispatchers.Default) {
                    val now = System.currentTimeMillis()
                    fun plausible(key: String, mt: Metric, sp: Long) = reg.series(key, mt, now - sp).let { (t, v) -> Plausible.clean(t, v, mt) }
                        .let { (t, v) -> if (sp > DAY) thin(t, v) else t to v }
                    val temps = list.filter { Metric.TEMP in it.values }
                    val hums = list.filter { Metric.HUM in it.values }
                    val total = temps.size + hums.size
                    var done = 0
                    // sensors without plausible outdoor values (sauna, BBQ probe) leave their place to the next one
                    fun lines(cands: List<Sensor>, mt: Metric, sp: Long, conv: (Float) -> Float, color: (Int) -> Color): List<ChartLine> {
                        val out = ArrayList<ChartLine>()
                        for (x in cands) {
                            if (out.size >= 4) break
                            val (t, v) = plausible(x.key, mt, sp)
                            done++
                            if (done % 5 == 0) value = value.copy(done = done, total = total)
                            if (t.isNotEmpty()) out += ChartLine(t, FloatArray(v.size) { conv(v[it]) }, color(out.size), sensorName(x, st))
                        }
                        return out
                    }
                    val temp = lines(temps, Metric.TEMP, spans[0], { u.temp(it.toDouble()).toFloat() }) { chartColor(it, c) }
                        .sortedByDescending { it.label == sensorName(m, st) }
                    done = temps.size
                    val hum = lines(hums, Metric.HUM, spans[1], { it }) { chartColor(it, c, humidity = true) }
                    val wx = windSource(m, list)
                    val wind = if (wx != null) listOf(Metric.WIND to c.wind, Metric.GUST to c.wind.copy(alpha = 0.45f)).map { (mt, col) ->
                        val (t, v) = plausible(wx.key, mt, spans[2])
                        ChartLine(t, FloatArray(v.size) { u.wind(v[it].toDouble()).toFloat() }, col, mt.label)
                    } else emptyList()
                    val rain = rainSource(m, list)?.let { rx -> hourlyRain(reg, rx.key, now, u, spans[3]) }
                    ChartSet(temp, hum, wind, rain)
                }
                value = ChartState(built)
            }
            delay(20_000)
        }
    }
    return state
}

/** The 24 h charts, or a progress ring while they are built the first time. */
@Composable
private fun ChartArea(cs: ChartState, main: Sensor, sensors: List<Sensor>, s: WxSettings, u: Units, cols: Int, viewH: Dp, maxChart: String?, setMax: (String?) -> Unit) {
    val c = LocalWx.current
    val d = cs.data
    if (d == null) {
        Row(
            Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(14.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(14.dp)),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(Modifier.size(28.dp), color = c.accent, strokeWidth = 3.dp)
            Spacer(Modifier.width(14.dp))
            Text(if (cs.total > 0) "Loading charts · ${cs.done} / ${cs.total} sensors" else "Loading charts ...", color = c.muted, fontSize = 14.sp)
        }
        return
    }
    fun toggle(k: String) = setMax(if (maxChart == k) null else k)
    val chartTiles: List<Pair<String, @Composable (Modifier) -> Unit>> = buildList {
        add("temp" to { m ->
            Tile("Temperature · ${spanLabel(span("temp"))}", m, WxIcons.thermometer, c.temp, sub = sensorName(main, s), actions = { SpanPicker("temp") }, onMax = { toggle("temp") }, isMax = maxChart == "temp") {
                TimeChart(d.temp, span("temp"), Modifier.fillMaxWidth().weight(1f).padding(10.dp))
                Legend(d.temp)
            }
        })
        add("hum" to { m ->
            Tile("Humidity · ${spanLabel(span("hum"))}", m, WxIcons.droplet, c.humidity, actions = { SpanPicker("hum") }, onMax = { toggle("hum") }, isMax = maxChart == "hum") {
                TimeChart(d.hum, span("hum"), Modifier.fillMaxWidth().weight(1f).padding(10.dp), decimals = 0, minRange = 10f, ceiling = 100f)
                Legend(d.hum)
            }
        })
        val wx = windSource(main, sensors)
        val rx = rainSource(main, sensors)
        if (wx != null && d.wind.isNotEmpty()) add("wind" to { m ->
            Tile("Wind · ${spanLabel(span("wind"))}", m, WxIcons.wind, c.wind, sub = "average and gust, ${u.windUnit}" + if (wx !== main) " · ${sensorName(wx, s)}" else "", actions = { SpanPicker("wind") }, onMax = { toggle("wind") }, isMax = maxChart == "wind") {
                TimeChart(d.wind, span("wind"), Modifier.fillMaxWidth().weight(1f).padding(10.dp), minRange = 5f)
                Legend(d.wind)
            }
        })
        if (rx != null && d.rain != null) add("rain" to { m ->
            Tile("Rain · ${spanLabel(span("rain"))}", m, WxIcons.rain, c.rain, sub = "${rainPer(span("rain"))}, ${u.rainUnit}" + if (rx !== main) " · ${sensorName(rx, s)}" else "", actions = { SpanPicker("rain") }, onMax = { toggle("rain") }, isMax = maxChart == "rain") {
                TimeChart(listOf(ChartLine(d.rain.first, d.rain.second, c.rain)), span("rain"), Modifier.fillMaxWidth().weight(1f).padding(10.dp), minRange = 1f, bars = true, barMs = rainBucket(span("rain")))
            }
        })
    }
    val big = chartTiles.firstOrNull { it.first == maxChart }
    // maximised: the chart takes the whole chart area, the four tiles above stay
    if (big != null) big.second(Modifier.fillMaxWidth().height((viewH - 230.dp - 42.dp).coerceAtLeast(320.dp)))
    else Grid(chartTiles.map { it.second }, if (cols >= 4) 2 else cols, height = 250.dp)
}

private fun headerSub(band: String?, n: Int, running: Boolean): String = buildString {
    append("Wireless weather sensors · 433 / 868 MHz")
    if (running && band != null) append(" · listening on $band")
    append(" · $n sensor"); if (n != 1) append("s")
}

private fun hasWind(x: Sensor) = Metric.WIND in x.values || Metric.GUST in x.values || Metric.WIND_DIR in x.values

private fun chartColor(i: Int, c: de.wetterstation.ui.theme.WxColors, humidity: Boolean = false): Color =
    (if (humidity) listOf(c.humidity, c.rain, c.wind, c.pressure) else listOf(c.temp, c.cold, c.wind, c.pressure))[i % 4]

/** Rain bars: per hour (24 h), per 6 h (3 d), per day (7 d). */
private fun rainBucket(sp: Long) = when { sp <= DAY -> 3_600_000L; sp <= 3 * DAY -> 6 * 3_600_000L; else -> DAY }
private fun rainPer(sp: Long) = when { sp <= DAY -> "per hour"; sp <= 3 * DAY -> "per 6 h"; else -> "per day" }

/** Rain per bucket from the counter, for the bar chart. */
private fun hourlyRain(reg: SensorRegistry, key: String, now: Long, u: Units, sp: Long = DAY): Pair<LongArray, FloatArray> {
    val b = rainBucket(sp)
    val (t, v) = reg.series(key, Metric.RAIN, now - sp - b)
    if (t.isEmpty()) return LongArray(0) to FloatArray(0)
    val n = (sp / b).toInt()
    // local bucket borders (days start at midnight)
    val off = java.time.ZoneId.systemDefault().rules.getOffset(java.time.Instant.ofEpochMilli(now)).totalSeconds * 1000L
    val start = ((now + off) / b - n + 1) * b - off
    val out = FloatArray(n)
    for (i in 1 until t.size) {
        val d = v[i] - v[i - 1]
        if (d <= 0f || t[i] < start) continue
        val h = ((t[i] - start) / b).toInt().coerceIn(0, n - 1)
        out[h] += u.rain(d.toDouble()).toFloat()
    }
    return LongArray(n) { start + it * b + b / 2 } to out
}

/** Tiles in rows of [cols], all of one height. */
@Composable
internal fun Grid(tiles: List<@Composable (Modifier) -> Unit>, cols: Int, heroSpan: Int = 1, height: Dp) {
    tiles.chunked(cols.coerceAtLeast(1)).forEach { row ->
        Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            row.forEach { t -> t(Modifier.weight(1f).fillMaxSize()) }
            repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
internal fun Legend(lines: List<ChartLine>) {
    val c = LocalWx.current
    if (lines.size < 2) return
    Row(Modifier.padding(start = 14.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        lines.forEach { l ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(9.dp).clip(RoundedCornerShape(5.dp)).background(l.color))
                Text(l.label, color = c.muted, fontSize = 11.sp, maxLines = 1)
            }
        }
    }
}

/** Big temperature card with gradient (the main / outdoor sensor). */
@Composable
private fun HeroTile(x: Sensor, s: WxSettings, u: Units, now: Long, m: Modifier) {
    val c = LocalWx.current
    val t = x.values[Metric.TEMP]
    val rh = x.values[Metric.HUM]
    val lost = now - x.lastSeenMs > s.lostAfterSec * 1000L
    BoxWithConstraints(m.clip(RoundedCornerShape(16.dp)).background(Brush.linearGradient(listOf(c.heroTop, c.heroBottom)))) {
    val narrow = maxWidth < 280.dp
    Column(
        Modifier.fillMaxSize().padding(if (narrow) 14.dp else 18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(sensorName(x, s) + (sensorRoom(x, s)?.let { " · $it" } ?: ""), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            // priority 2 / 3 on the hero: the sensors before it are lost
            if ((s.sensors[x.key]?.priority ?: 0) > 1) Tag("Fallback", Color.White, Color.White.copy(alpha = 0.22f))
            Led(if (lost) "bad" else "ok", 9.dp)
            Text(ago(x.lastSeenMs, now), color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(t?.let { num(u.temp(it), 1) } ?: "–", color = Color.White, fontSize = if (narrow) 46.sp else 58.sp, fontWeight = FontWeight.Light,
                lineHeight = if (narrow) 48.sp else 60.sp, maxLines = 1)
            Text(u.tempUnit, color = Color.White.copy(alpha = 0.85f), fontSize = if (narrow) 18.sp else 22.sp, modifier = Modifier.padding(bottom = if (narrow) 8.dp else 10.dp, start = 2.dp))
        }
        if (t != null) {
            val feels = Derived.feelsLike(t, rh, x.values[Metric.WIND])
            Text(
                buildString {
                    append("Feels like ${num(u.temp(feels), 1)}${u.tempUnit}")
                    if (rh != null) append(" · Dew point ${num(u.temp(Derived.dewPoint(t, rh)), 1)}${u.tempUnit}")
                },
                color = Color.White.copy(alpha = 0.9f), fontSize = if (narrow) 12.sp else 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(if (narrow) 10.dp else 16.dp)) {
            rh?.let { HeroValue("Humidity", "${num(it, 0)} %") }
            x.values[Metric.PRESSURE]?.let { HeroValue("Pressure", "${u.show(Metric.PRESSURE, it)} ${u.pressureUnit}") }
            x.values[Metric.UV]?.let { HeroValue("UV", num(it, 1)) }
            x.batteryOk?.let { HeroValue("Battery", if (it) "OK" else "LOW") }
        }
    }
    }
}

@Composable
internal fun HeroValue(label: String, value: String) {
    Column {
        Text(label.uppercase(), color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
        Text(value, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun WindTile(engine: WeatherEngine, x: Sensor, u: Units, from: String?, m: Modifier) {
    val c = LocalWx.current
    val changes by engine.registry.changes.collectAsStateWithLifecycle()
    val recent = remember(changes) { engine.registry.series(x.key, Metric.WIND_DIR, System.currentTimeMillis() - 3_600_000L).second }
    val dir = x.values[Metric.WIND_DIR]
    val avg = x.values[Metric.WIND]
    val gust = x.values[Metric.GUST]
    Tile("Wind", m, WxIcons.wind, c.wind, sub = from ?: dir?.let { "from ${Derived.compass(it)} (${num(it, 0)}°)" } ?: "") {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // narrow tile (4 tiles on a smaller tablet): smaller values beside the compass
            val narrow = maxWidth < 280.dp
            Row(Modifier.fillMaxSize().padding(if (narrow) 8.dp else 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (narrow) 6.dp else 12.dp)) {
                WindCompass(dir, recent, Modifier.weight(1f).fillMaxSize())
                Column(verticalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else 8.dp)) {
                    BigValue("Average", avg?.let { num(u.wind(it), 1) } ?: "–", u.windUnit, narrow)
                    BigValue("Gust", gust?.let { num(u.wind(it), 1) } ?: "–", u.windUnit, narrow)
                    (avg ?: gust)?.let { Text("Beaufort ${Derived.beaufort(it)}", color = c.muted, fontSize = if (narrow) 11.sp else 12.sp) }
                    if (narrow && from != null) dir?.let { Text("from ${Derived.compass(it)}", color = c.muted, fontSize = 11.sp) }
                }
            }
        }
    }
}

@Composable
private fun HumidityTile(x: Sensor, from: String?, m: Modifier) {
    val c = LocalWx.current
    val rh = x.values[Metric.HUM]
    val t = x.values[Metric.TEMP]
    Tile("Humidity", m, WxIcons.droplet, c.humidity, sub = from ?: "") {
        Box(Modifier.fillMaxSize().padding(14.dp), contentAlignment = Alignment.Center) {
            RingGauge(((rh ?: 0.0) / 100).toFloat(), c.humidity, Modifier.fillMaxSize())
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(rh?.let { num(it, 0) } ?: "–", color = c.text, fontSize = 38.sp, fontWeight = FontWeight.Light)
                    Text("%", color = c.muted, fontSize = 16.sp, modifier = Modifier.padding(bottom = 7.dp))
                }
                Text(comfort(rh), color = c.muted, fontSize = 12.sp)
                if (rh != null && t != null) Text("${num(Derived.absHumidity(t, rh), 1)} g/m³", color = c.faint, fontSize = 11.sp)
            }
        }
    }
}

internal fun comfort(rh: Double?): String = when {
    rh == null -> "no humidity sensor"
    rh < 30 -> "Dry"
    rh < 60 -> "Comfortable"
    rh < 75 -> "Humid"
    else -> "Very humid"
}

@Composable
private fun RainTile(x: Sensor, u: Units, from: String?, m: Modifier) {
    val c = LocalWx.current
    Tile("Rain", m, WxIcons.rain, c.rain, sub = from ?: "") {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.SpaceEvenly) {
            BigValue("Today", x.rainTodayMm?.let { num(u.rain(it), if (u.rainUnit == "in") 2 else 1) } ?: "–", u.rainUnit)
            BigValue("Last 24 h", x.rain24hMm?.let { num(u.rain(it), if (u.rainUnit == "in") 2 else 1) } ?: "–", u.rainUnit)
            x.values[Metric.RAIN_RATE]?.let { BigValue("Rate", u.show(Metric.RAIN_RATE, it), u.unit(Metric.RAIN_RATE)) }
            Text("Counter ${u.show(Metric.RAIN, x.values[Metric.RAIN]!!)} ${u.rainUnit}", color = c.faint, fontSize = 11.sp)
        }
    }
}

/** Fourth tile without a rain gauge: the derived climate values. */
@Composable
private fun ClimateTile(x: Sensor, humFrom: Sensor?, u: Units, m: Modifier) {
    val c = LocalWx.current
    val t = x.values[Metric.TEMP]
    // main sensor without humidity: dew point / feels like with the humidity of a live sensor nearby
    val rh = x.values[Metric.HUM] ?: humFrom?.values?.get(Metric.HUM)
    Tile("Climate", m, WxIcons.gauge, c.pressure) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.SpaceEvenly) {
            if (t != null && rh != null) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BigValue("Dew point", num(u.temp(Derived.dewPoint(t, rh)), 1), u.tempUnit)
                BigValue("Feels like", num(u.temp(Derived.feelsLike(t, rh, x.values[Metric.WIND])), 1), u.tempUnit)
            }
            x.values[Metric.PRESSURE]?.let { BigValue("Pressure", u.show(Metric.PRESSURE, it), u.pressureUnit) }
                ?: Text("Air pressure: most 433 / 868 MHz sensors have none (the indoor base station measures it).", color = c.faint, fontSize = 11.sp)
        }
    }
}

@Composable
internal fun BigValue(label: String, value: String, unit: String, small: Boolean = false) {
    val c = LocalWx.current
    Column {
        Text(label.uppercase(), color = c.muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, color = c.text, fontSize = if (small) 19.sp else 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(" $unit", color = c.muted, fontSize = if (small) 11.sp else 12.sp, maxLines = 1, modifier = Modifier.padding(bottom = if (small) 3.dp else 4.dp))
        }
    }
}

private fun groupIcon(g: SensorGroup): ImageVector = when (g) {
    SensorGroup.WEATHER -> WxIcons.wind
    SensorGroup.THERMO -> WxIcons.thermometer
    SensorGroup.RAIN -> WxIcons.rain
    SensorGroup.WIND -> WxIcons.wind
    SensorGroup.LIGHTNING -> WxIcons.bolt
    SensorGroup.SOIL -> WxIcons.plant
    SensorGroup.POOL -> WxIcons.droplet
    else -> WxIcons.sensor
}

/** Small coloured tag (room, dashboard priority). */
@Composable
internal fun Tag(text: String, fg: Color, bg: Color) {
    Text(text, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 7.dp, vertical = 2.dp))
}

/** Small card of one sensor: name, model, values, battery, last seen. */
@Composable
private fun SensorCard(x: Sensor, s: WxSettings, u: Units, now: Long, m: Modifier) {
    val c = LocalWx.current
    val lost = now - x.lastSeenMs > s.lostAfterSec * 1000L
    var signal by remember { mutableStateOf(false) }
    if (signal) SignalDialog(sensorName(x, s), x.signal) { signal = false }
    Column(
        m.clip(RoundedCornerShape(14.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(14.dp))
            .clickable { signal = true }.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(c.accentBg), contentAlignment = Alignment.Center) {
                WxIcon(groupIcon(x.group), null, c.accent, 17.dp)
            }
            Column(Modifier.weight(1f)) {
                Text(sensorName(x, s), color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${x.model} · ID ${x.id}" + if (x.channel != "-") " · ch ${x.channel}" else "", color = c.faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            sensorRoom(x, s)?.let { Tag(it, c.accent, c.accentBg) }
            s.sensors[x.key]?.priority?.takeIf { it > 0 }?.let { Tag("#$it", Color.White, c.accent) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Bottom) {
            x.values[Metric.TEMP]?.let {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(num(u.temp(it), 1), color = c.text, fontSize = 26.sp, fontWeight = FontWeight.Medium)
                    Text(u.tempUnit, color = c.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
                }
            }
            x.values[Metric.HUM]?.let { Text("${num(it, 0)} %", color = c.humidity, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 3.dp)) }
            val others = x.values.filterKeys { it != Metric.TEMP && it != Metric.HUM }.entries.take(2)
            others.forEach { (mt, v) -> Text("${u.show(mt, v)} ${u.unit(mt)}", color = c.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp)) }
        }
        Spacer(Modifier.weight(1f))
        // signal of the last transmissions (tap the card for the RSSI / SNR timeline)
        if (s.showSignal && x.signal.isNotEmpty()) SignalStrip(x.signal, Modifier.fillMaxWidth().height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Led(if (lost) "bad" else "ok", 8.dp)
            Text(ago(x.lastSeenMs, now), color = c.muted, fontSize = 11.sp)
            Spacer(Modifier.weight(1f))
            if (x.freqHz > 0) Text(if (x.freqHz < 600_000_000L) "433 MHz" else "868 MHz", color = c.faint, fontSize = 11.sp)
            x.batteryOk?.let { ok ->
                WxIcon(WxIcons.battery, null, if (ok) c.ok else c.bad, 15.dp)
                Text(if (ok) "OK" else "Low", color = if (ok) c.muted else c.bad, fontSize = 11.sp)
            }
            x.signal.lastOrNull()?.takeIf { s.showSignal }?.let { last ->
                SignalBars(last.snrDb, 15.dp)
                Text("${num(last.snrDb.toDouble(), 0)} dB", color = c.muted, fontSize = 11.sp)
            }
        }
    }
}

/** Strip above the Web WX backup: why the web weather shows, and the ways to real sensors. */
@Composable
private fun BackupBanner(engine: WeatherEngine, hadSensors: Boolean, openWeb: () -> Unit) {
    val c = LocalWx.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.accentBg).border(1.dp, c.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WxIcon(WxIcons.globe, null, c.accent, 22.dp)
        Column(Modifier.weight(1f)) {
            Text(if (hadSensors) "No sensor received recently: Web WX backup" else "No sensor in range: Web WX backup",
                color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text("Weather of your location from the Open-Meteo web service until a sensor is received again.",
                color = c.muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        SmallButton("Web WX", on = true, onClick = openWeb)
        if (!hadSensors) SmallButton("Look for a receiver") { engine.refreshDevices() }
        Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable { engine.closeBackupBanner() }.padding(6.dp)) {
            WxIcon(WxIcons.close, "Close (shows again in 4 h or at the next start)", c.muted, 18.dp)
        }
    }
}

@Composable
private fun EmptyState(engine: WeatherEngine, ready: Boolean, status: String) {
    val c = LocalWx.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(16.dp)).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WxIcon(WxIcons.receiver, null, c.accent, 44.dp)
        Text("Waiting for sensors", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(status, color = c.muted, fontSize = 13.sp)
        Text(
            if (ready) "Most sensors send every 30 to 60 seconds. The receiver switches between 433 and 868 MHz; " +
                "the Decoder page shows every packet as it comes in, the Sweep page shows whether anything transmits nearby."
            else "Plug in an RTL-SDR or an Airspy R2 / Mini. On Windows the receiver needs the WinUSB driver (Zadig).",
            color = c.muted, fontSize = 13.sp, modifier = Modifier.widthIn(max = 560.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton("Try demo sensors", on = true) { engine.settings.update { it.copy(demo = true) }; engine.setRunning(true, RxMode.RECEIVE) }
            SmallButton("Look for a receiver") { engine.refreshDevices() }
        }
    }
}
