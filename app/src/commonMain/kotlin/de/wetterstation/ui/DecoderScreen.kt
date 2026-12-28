package de.wetterstation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.wetterstation.engine.RxMode
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.sensors.Reading
import de.wetterstation.sensors.SensorGroup
import de.wetterstation.ui.theme.LocalWx
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())
private val SKIP = setOf("model", "id", "channel", "time", "mic", "mod", "freq", "rssi", "snr", "noise")

/**
 * Raw decoding as in PhoenixSDR's ISM decoder: every rtl_433 packet with the identified device
 * type, model, ID and channel, plus the decoder plugin groups the dashboard keeps.
 */
@Composable
fun DecoderScreen(engine: WeatherEngine) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val st by engine.state.collectAsStateWithLifecycle()
    val log by engine.registry.log.collectAsStateWithLifecycle()
    val sensors by engine.sensorsUi.collectAsStateWithLifecycle()
    val count by engine.registry.messageCount.collectAsStateWithLifecycle()
    val receiving = st.running && st.mode == RxMode.RECEIVE
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Decoder", "rtl_433 raw decoding with device type identification") {
            if (receiving) BigButton("Stop", c.bad, WxIcons.stop) { engine.setRunning(false) }
            else BigButton("Start", c.ok, WxIcons.play) { engine.setRunning(true, RxMode.RECEIVE) }
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(c.bg).padding(14.dp)) {
            val wide = maxWidth >= 900.dp
            val plugins = @Composable { m: Modifier ->
                Tile("Decoder plugins", m, WxIcons.decoders, sub = "${if (st.decoders > 0) st.decoders else "~240"} rtl_433 protocols") {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Note("rtl_433 decodes every protocol it knows; the groups ticked here go to the dashboard.", lines = 3)
                        SensorGroup.values().forEach { g ->
                            val n = sensors.count { it.group == g }
                            Check(g.label + if (n > 0) "  ($n)" else "", g.key in s.groups, g.help) { on ->
                                engine.settings.update { it.copy(groups = if (on) it.groups + g.key else it.groups - g.key) }
                            }
                        }
                        HorizontalDivider(color = c.line2, modifier = Modifier.padding(vertical = 8.dp))
                        Text("Now", color = c.text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Note(
                            when {
                                st.band != null -> "Listening on ${st.band!!.name}, ${mhz(st.band!!.freqHz)}"
                                st.running && st.mode == RxMode.SWEEP -> "Sweeping (no decoding)"
                                else -> st.status
                            },
                        )
                        Note("$count packets since start · ${sensors.size} devices")
                    }
                }
            }
            val table = @Composable { m: Modifier ->
                Tile("Packets", m, WxIcons.signal, sub = "newest first", actions = { SmallButton("Clear") { engine.registry.clearLog() } }) {
                    PacketHeader()
                    HorizontalDivider(color = c.line2)
                    if (log.isEmpty()) Note(
                        "No packet yet. Sensors send every 30-60 s; with both bands on the receiver changes band every ${s.dwellSec} s.",
                        modifier = Modifier.padding(14.dp),
                    )
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(log) { r -> PacketRow(r, r.group.key in s.groups) }
                    }
                }
            }
            if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                plugins(Modifier.width(330.dp).fillMaxSize())
                table(Modifier.weight(1f).fillMaxSize())
            } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                plugins(Modifier.fillMaxWidth().height(260.dp))
                table(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

private val COLS: List<Pair<String, Dp>> = listOf("Time" to 64.dp, "MHz" to 64.dp, "Type" to 130.dp, "Model" to 170.dp, "ID" to 70.dp, "Ch" to 34.dp)

@Composable
private fun PacketHeader() {
    val c = LocalWx.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        COLS.forEach { (t, w) -> Text(t.uppercase(), color = c.muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(w)) }
        Text("DATA", color = c.muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun PacketRow(r: Reading, kept: Boolean) {
    val c = LocalWx.current
    var open by remember { mutableStateOf(false) }
    val col = if (kept) c.text else c.faint
    Column(Modifier.fillMaxWidth().clickable { open = !open }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val cells = listOf(
                TIME.format(Instant.ofEpochMilli(r.timeMs)), if (r.freqHz > 0) num(r.freqHz / 1e6, 2) else "-",
                r.group.label, r.model, r.id, r.channel,
            )
            cells.forEachIndexed { i, t ->
                Text(t, color = if (i == 2) (if (kept) c.accent else c.faint) else col, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (i == 3) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.width(COLS[i].second))
            }
            Text(fields(r), color = if (kept) c.muted else c.faint, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        if (open) SelectionContainer {
            Text(r.json.toString(2), color = c.text, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().background(c.card2).padding(horizontal = 16.dp, vertical = 8.dp))
        }
        HorizontalDivider(color = c.line2)
    }
}

private fun fields(r: Reading): String = buildList {
    r.json.keys().forEach { k -> if (k !in SKIP) add("${label(k)} ${r.json.opt(k)}") }
}.joinToString(" · ")

private fun label(k: String) = k.replace("temperature_C", "temp °C").replace("_km_h", " km/h").replace("_m_s", " m/s").replace("_mm", " mm")
    .replace("_hPa", " hPa").replace("_deg", " °").replace('_', ' ')
