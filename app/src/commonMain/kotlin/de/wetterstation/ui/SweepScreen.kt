package de.wetterstation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.wetterstation.engine.RxMode
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.ui.theme.LocalWx

/** Sweep ranges of the ISM bands the sensors use. */
private data class SweepPreset(val key: String, val label: String, val startHz: Long, val stopHz: Long)

private val presets = listOf(
    SweepPreset("433", "433 MHz ISM", 432_500_000L, 435_500_000L),
    SweepPreset("868", "868 MHz SRD", 866_500_000L, 870_000_000L),
    SweepPreset("915", "915 MHz (US)", 902_000_000L, 928_000_000L),
    SweepPreset("315", "315 MHz (US)", 313_500_000L, 316_500_000L),
)

/**
 * Sweep as in PhoenixSDR: the receiver hops across an ISM band; band power, a slowly falling
 * max hold (sensor bursts last only milliseconds) and the signals above the threshold. A signal
 * can be handed to the decoder.
 */
@Composable
fun SweepScreen(engine: WeatherEngine) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    val st by engine.state.collectAsStateWithLifecycle()
    val data by engine.sweep.collectAsStateWithLifecycle()
    val sweeping = st.running && st.mode == RxMode.SWEEP
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Sweep", "Spectrum sweep: are there sensors transmitting nearby?") {
            if (sweeping) BigButton("Stop", c.bad, WxIcons.stop) { engine.setRunning(false) }
            else BigButton("Sweep", c.accent, WxIcons.play, enabled = st.deviceReady) { engine.setRunning(true, RxMode.SWEEP) }
        }
        Column(Modifier.fillMaxSize().background(c.bg).padding(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Choice(presets, presets.firstOrNull { it.key == s.sweepPreset } ?: presets[0], { it.label }) { p ->
                    engine.settings.update { it.copy(sweepPreset = p.key, sweepStartHz = p.startHz, sweepStopHz = p.stopHz) }
                }
                Spacer(Modifier.weight(1f))
                SmallButton("Clear max hold") { engine.clearMaxHold() }
            }
            Tile(
                "Band ${mhz(s.sweepStartHz, 1)} – ${mhz(s.sweepStopHz, 1)}", Modifier.fillMaxWidth().weight(1f), WxIcons.sweep,
                sub = data?.let { "${it.sweeps} sweeps · noise ${num(it.noiseDb.toDouble(), 0)} dB · ${it.signals.size} signals" }
                    ?: if (st.deviceReady) "press Sweep" else "no receiver",
            ) {
                SweepPlot(
                    s.sweepStartHz, s.sweepStopHz, data?.power, data?.maxHold, data?.noiseDb ?: -90f, s.sweepThresholdDb.toFloat(),
                    data?.signals?.map { it.peakHz } ?: emptyList(), Modifier.fillMaxSize().padding(10.dp),
                )
            }
            Row(Modifier.fillMaxWidth().height(230.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Tile("Signals", Modifier.weight(2f).fillMaxSize(), WxIcons.signal, sub = "above noise + ${s.sweepThresholdDb} dB") {
                    val list = data?.signals.orEmpty().sortedByDescending { it.peakDb }
                    if (list.isEmpty()) Note(
                        "No signal above the threshold yet. Sensors send short bursts every 30-60 s: let the sweep run a minute, " +
                            "the orange max-hold line keeps the bursts.", modifier = Modifier.padding(14.dp),
                    )
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(list) { g ->
                            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(mhz(g.peakHz.toLong()), color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(110.dp))
                                Text("${num(g.peakDb.toDouble(), 1)} dB", color = c.muted, fontSize = 12.sp, modifier = Modifier.width(70.dp))
                                Text("SNR ${num(g.snrDb.toDouble(), 0)} dB", color = c.muted, fontSize = 12.sp, modifier = Modifier.width(80.dp))
                                Text("${num(g.bandwidthHz / 1e3, 0)} kHz", color = c.faint, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                SmallButton("Decode here") { engine.decodeAt(g.peakHz.toLong()) }
                            }
                            HorizontalDivider(color = c.line2)
                        }
                    }
                }
                Tile("Sweep settings", Modifier.weight(1f).fillMaxSize(), WxIcons.settings) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SettingRow("Threshold", "Signals this far above the noise floor are listed") {
                            ValueSlider(s.sweepThresholdDb, 3..30, { "$it dB" }) { v -> engine.settings.update { it.copy(sweepThresholdDb = v) } }
                        }
                        Note("Receiver: ${st.deviceName ?: "none"} · ${num(st.sampleRate / 1e6, 2)} MS/s per hop. " +
                            "Decoding stops while the sweep runs.")
                    }
                }
            }
        }
    }
}
