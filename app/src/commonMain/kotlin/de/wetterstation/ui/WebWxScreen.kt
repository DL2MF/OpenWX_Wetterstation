package de.wetterstation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.engine.WebWx
import de.wetterstation.engine.WebWxState
import de.wetterstation.sensors.Derived
import de.wetterstation.ui.theme.LocalWx

/** Web WX: Open-Meteo weather for the location of Settings > Web WX, the backup without sensors in range. */
@Composable
fun WebWxScreen(engine: WeatherEngine, openSettings: () -> Unit) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val ws by engine.web.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Web WX", webSub(s, ws)) {
            if (s.webEnabled) BigButton(if (ws.loading) "Loading" else "Refresh", c.accent, WxIcons.refresh, enabled = !ws.loading) { engine.web.refresh() }
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(c.bg)) {
            val w = maxWidth
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val data = ws.data
                when {
                    !s.webEnabled -> WebMessage("Web WX is off", "Switch it on in Settings > Web WX to get the weather of your location from Open-Meteo " +
                        "when no sensor is in radio range.", "Open Settings", openSettings)
                    data == null && ws.error != null -> WebMessage("No web weather", "Open-Meteo did not answer: ${ws.error}. " +
                        "The app tries again every ${s.webRetrySec} s; check the internet connection and the API URL in Settings > Web WX.", "Try again") { engine.web.refresh() }
                    data == null -> WebMessage("Loading the web weather", "Asking Open-Meteo for ${s.webLocation.ifBlank { "your location" }} ...", null) {}
                    else -> {
                        if (ws.error != null) Note("Last update failed (${ws.error}); showing the data of ${ago(data.timeMs)}.", c.warn)
                        WebWxTiles(data, s, w)
                        Text("Weather data by Open-Meteo.com (CC BY 4.0), model data for ${num(s.webLat, 4)}, ${num(s.webLon, 4)}" +
                            (data.elevation?.let { ", ${num(it, 0)} m" } ?: "") + ".", color = c.faint, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

private fun webSub(s: WxSettings, ws: WebWxState): String = buildString {
    append("Open-Meteo web service")
    if (s.webLocation.isNotBlank()) append(" · ${s.webLocation}")
    ws.data?.let { append(" · ${it.condition} · updated ${ago(ws.lastTryMs.takeIf { t -> t > 0 } ?: it.timeMs)}") }
}

@Composable
private fun WebMessage(title: String, text: String, button: String?, onClick: () -> Unit) {
    val c = LocalWx.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(16.dp)).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WxIcon(WxIcons.globe, null, c.accent, 44.dp)
        Text(title, color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(text, color = c.muted, fontSize = 13.sp, modifier = Modifier.widthIn(max = 560.dp))
        if (button != null) SmallButton(button, on = true, onClick = onClick)
    }
}

fun conditionIcon(code: Int, day: Boolean?): ImageVector = when (code) {
    0, 1 -> if (day == false) WxIcons.moon else WxIcons.sun
    2, 3, 45, 48 -> WxIcons.cloud
    in 51..67, in 80..82 -> WxIcons.rain
    95, 96, 99 -> WxIcons.bolt
    else -> WxIcons.cloud
}

/** The Web WX tiles: current weather (as the dashboard's first row) and the hourly charts. Also the dashboard's backup. */
@Composable
fun WebWxTiles(d: WebWx, s: WxSettings, w: Dp, charts: Boolean = true) {
    val c = LocalWx.current
    val u = Units(s)
    val cols = when {
        w >= 1180.dp -> 4
        w >= 760.dp -> 2
        else -> 1
    }
    val tiles: List<@Composable (Modifier) -> Unit> = listOf(
        { m -> WebHero(d, u, m) },
        { m ->
            Tile("Wind", m, WxIcons.wind, c.wind, sub = d.windDir?.let { "from ${Derived.compass(it)} (${num(it, 0)}°)" } ?: "") {
                Row(Modifier.fillMaxSize().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    WindCompass(d.windDir, FloatArray(0), Modifier.weight(1f).fillMaxSize())
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BigValue("Average", d.wind?.let { num(u.wind(it), 1) } ?: "–", u.windUnit)
                        BigValue("Gust", d.gust?.let { num(u.wind(it), 1) } ?: "–", u.windUnit)
                        d.wind?.let { Text("Beaufort ${Derived.beaufort(it)}", color = c.muted, fontSize = 12.sp) }
                    }
                }
            }
        },
        { m ->
            Tile("Humidity", m, WxIcons.droplet, c.humidity) {
                Box(Modifier.fillMaxSize().padding(14.dp), contentAlignment = Alignment.Center) {
                    RingGauge(((d.humidity ?: 0.0) / 100).toFloat(), c.humidity, Modifier.fillMaxSize())
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(d.humidity?.let { num(it, 0) } ?: "–", color = c.text, fontSize = 38.sp, fontWeight = FontWeight.Light)
                            Text("%", color = c.muted, fontSize = 16.sp, modifier = Modifier.padding(bottom = 7.dp))
                        }
                        Text(comfort(d.humidity), color = c.muted, fontSize = 12.sp)
                        if (d.temp != null && d.humidity != null) Text("${num(Derived.absHumidity(d.temp, d.humidity), 1)} g/m³", color = c.faint, fontSize = 11.sp)
                    }
                }
            }
        },
        { m ->
            Tile("Climate", m, WxIcons.gauge, c.pressure, sub = if (s.webPressureMsl) "pressure at sea level" else "pressure at the station") {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.SpaceEvenly) {
                    d.pressure?.let { BigValue("Pressure", num(u.pressure(it), if (u.pressureUnit == "inHg") 2 else 1), u.pressureUnit) }
                    // two values side by side: fits the tile also with large system fonts (tablets)
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (d.temp != null && d.humidity != null) BigValue("Dew point", num(u.temp(Derived.dewPoint(d.temp, d.humidity)), 1), u.tempUnit)
                        BigValue("Precip.", d.precip?.let { num(u.rain(it), if (u.rainUnit == "in") 2 else 1) } ?: "–", u.rainUnit)
                    }
                }
            }
        },
    )
    Grid(tiles, cols, height = 230.dp)
    if (!charts || d.hours.isEmpty()) return
    val span = s.webHistoryHours * 3_600_000L
    val label = "${s.webHistoryHours} h"
    val chartTiles: List<@Composable (Modifier) -> Unit> = listOf(
        { m ->
            Tile("Temperature · $label", m, WxIcons.thermometer, c.temp, sub = d.location) {
                val l = remember(d, s) { listOf(line(d.hours, d.hTemp, c.temp, "Temperature") { u.temp(it) }) }
                TimeChart(l, span, Modifier.fillMaxWidth().weight(1f).padding(10.dp))
            }
        },
        { m ->
            Tile("Humidity · $label", m, WxIcons.droplet, c.humidity) {
                val l = remember(d) { listOf(line(d.hours, d.hHum, c.humidity, "Humidity")) }
                TimeChart(l, span, Modifier.fillMaxWidth().weight(1f).padding(10.dp), decimals = 0, minRange = 10f, ceiling = 100f)
            }
        },
        { m ->
            Tile("Wind · $label", m, WxIcons.wind, c.wind, sub = "average and gust, ${u.windUnit}") {
                val l = remember(d, s) {
                    listOf(
                        line(d.hours, d.hWind, c.wind, "Average") { u.wind(it) },
                        line(d.hours, d.hGust, c.wind.copy(alpha = 0.45f), "Gust") { u.wind(it) },
                    ).filter { it.values.isNotEmpty() }
                }
                TimeChart(l, span, Modifier.fillMaxWidth().weight(1f).padding(10.dp), minRange = 5f)
                Legend(l)
            }
        },
        { m ->
            Tile("Pressure · $label", m, WxIcons.gauge, c.pressure, sub = u.pressureUnit) {
                val l = remember(d, s) { listOf(line(d.hours, d.hPressure, c.pressure, "Pressure") { u.pressure(it) }) }
                TimeChart(l, span, Modifier.fillMaxWidth().weight(1f).padding(10.dp), minRange = if (u.pressureUnit == "inHg") 0.2f else 6f)
            }
        },
        { m ->
            Tile("Precipitation · $label", m, WxIcons.rain, c.rain, sub = "per hour, ${u.rainUnit}") {
                val l = remember(d, s) { listOf(line(d.hours, d.hPrecip, c.rain) { u.rain(it) }) }
                TimeChart(l, span, Modifier.fillMaxWidth().weight(1f).padding(10.dp), minRange = 1f, bars = true)
            }
        },
    )
    Grid(chartTiles, if (cols >= 4) 2 else cols, height = 250.dp)
}

/** A chart line of the hourly values in display units; missing hours (NaN) are left out. */
private fun line(t: LongArray, v: FloatArray, color: Color, label: String = "", f: (Double) -> Double = { it }): ChartLine {
    val keep = v.indices.filter { !v[it].isNaN() }
    return ChartLine(LongArray(keep.size) { t[keep[it]] }, FloatArray(keep.size) { f(v[keep[it]].toDouble()).toFloat() }, color, label)
}

private fun hhmm(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
    .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))

@Composable
private fun WebHero(d: WebWx, u: Units, m: Modifier) {
    val c = LocalWx.current
    Column(
        m.clip(RoundedCornerShape(16.dp)).background(Brush.linearGradient(listOf(c.heroTop, c.heroBottom))).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WxIcon(WxIcons.globe, null, Color.White.copy(alpha = 0.85f), 16.dp)
            Text(d.location, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("Open-Meteo · ${hhmm(d.timeMs)}", color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(d.temp?.let { num(u.temp(it), 1) } ?: "–", color = Color.White, fontSize = 58.sp, fontWeight = FontWeight.Light, lineHeight = 60.sp)
                Text(u.tempUnit, color = Color.White.copy(alpha = 0.85f), fontSize = 22.sp, modifier = Modifier.padding(bottom = 10.dp, start = 2.dp))
            }
            Spacer(Modifier.weight(1f))
            WxIcon(conditionIcon(d.code, d.isDay), d.condition, Color.White, 46.dp, Modifier.padding(bottom = 8.dp))
        }
        Text(
            buildString {
                append(d.condition)
                d.feels?.let { append(" · Feels like ${num(u.temp(it), 1)}${u.tempUnit}") }
            },
            color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            d.humidity?.let { HeroValue("Humidity", "${num(it, 0)} %") }
            d.pressure?.let { HeroValue("Pressure", "${num(u.pressure(it), if (u.pressureUnit == "inHg") 2 else 1)} ${u.pressureUnit}") }
            d.cloud?.let { HeroValue("Clouds", "${num(it, 0)} %") }
        }
    }
}
