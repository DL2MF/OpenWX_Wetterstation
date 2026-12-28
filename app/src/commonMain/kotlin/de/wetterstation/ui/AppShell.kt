package de.wetterstation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.wetterstation.AppInfo
import de.wetterstation.engine.RxMode
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.ui.theme.LocalWx
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** The screens of the menu (PhoenixSDR's rail): Dashboard, Web WX, Sensors, Sweep, Decoder, Settings; About opens a dialog. */
enum class Screen(val title: String) { DASHBOARD("Dashboard"), WEBWX("Web WX"), SENSORS("Sensors"), SWEEP("Sweep"), DECODER("Decoder"), SETTINGS("Settings") }

private fun Screen.icon(): ImageVector = when (this) {
    Screen.DASHBOARD -> WxIcons.dashboard
    Screen.WEBWX -> WxIcons.globe
    Screen.SENSORS -> WxIcons.sensors
    Screen.SWEEP -> WxIcons.sweep
    Screen.DECODER -> WxIcons.decoders
    Screen.SETTINGS -> WxIcons.settings
}

/**
 * App frame as in PhoenixSDR: a slim navy menu rail on the left (wide windows, tablets) with the
 * screens and About at its end, and the status bar at the bottom. Phones get the same entries in a
 * bottom bar.
 */
@Composable
fun AppShell(engine: WeatherEngine, initial: Screen = Screen.DASHBOARD, aboutOpen: Boolean = false, initialSettingsTab: Int = 0) {
    val c = LocalWx.current
    val s by engine.settings.state.collectAsStateWithLifecycle()
    var current by rememberSaveable { mutableStateOf(initial) }
    var about by remember { mutableStateOf(aboutOpen) }
    var settingsTab by rememberSaveable { mutableStateOf(initialSettingsTab) }
    val go: (Screen) -> Unit = { sc -> if (sc == Screen.SETTINGS && current != Screen.SETTINGS) settingsTab = 0; current = sc }
    LocalUiPlatform.current.BackHandler(enabled = current != Screen.DASHBOARD) { current = Screen.DASHBOARD }

    CompositionLocalProvider(LocalThemeChoice provides (s.theme to { k: String -> engine.settings.update { it.copy(theme = k) } })) {
        BoxWithConstraints(Modifier.fillMaxSize().background(c.top).windowInsetsPadding(WindowInsets.safeDrawing)) {
            val phone = maxWidth < 600.dp
            val page = @Composable { m: Modifier ->
                Box(m) {
                    when (current) {
                        Screen.DASHBOARD -> DashboardScreen(engine) { current = Screen.WEBWX }
                        Screen.WEBWX -> WebWxScreen(engine) { settingsTab = WEB_TAB; current = Screen.SETTINGS }
                        Screen.SENSORS -> SensorsScreen(engine) { settingsTab = SENSORS_TAB; current = Screen.SETTINGS }
                        Screen.SWEEP -> SweepScreen(engine)
                        Screen.DECODER -> DecoderScreen(engine)
                        Screen.SETTINGS -> SettingsScreen(engine, settingsTab, openSensors = { current = Screen.SENSORS }) { settingsTab = it }
                    }
                }
            }
            if (phone) Column(Modifier.fillMaxSize()) {
                page(Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.fillMaxWidth().height(62.dp).background(c.top), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    Screen.values().forEach { sc -> RailItem(sc.icon(), sc.title, sc == current, Modifier.weight(1f)) { go(sc) } }
                    RailItem(WxIcons.info, "About", false, Modifier.weight(1f)) { about = true }
                }
            } else Row(Modifier.fillMaxSize()) {
                Column(
                    Modifier.width(72.dp).fillMaxHeight().background(c.top).padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Spacer(Modifier.height(6.dp))   // the app icon sits in the brand of the header now
                    listOf(Screen.DASHBOARD, Screen.WEBWX, Screen.SENSORS, Screen.SWEEP, Screen.DECODER).forEach { sc -> RailItem(sc.icon(), sc.title, sc == current) { go(sc) } }
                    Spacer(Modifier.weight(1f))
                    RailItem(Screen.SETTINGS.icon(), Screen.SETTINGS.title, current == Screen.SETTINGS) { go(Screen.SETTINGS) }
                    RailItem(WxIcons.info, "About", false) { about = true }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(Color.White.copy(alpha = 0.08f)))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    page(Modifier.weight(1f).fillMaxWidth())
                    StatusBar(engine)
                }
            }
        }
    }
    if (about) AboutDialog { about = false }
}

/** Bottom status bar as in PhoenixSDR: receiver, band, packets, sensors, LEDs, local time. */
@Composable
private fun StatusBar(engine: WeatherEngine) {
    val c = LocalWx.current
    val st by engine.state.collectAsStateWithLifecycle()
    val count by engine.registry.messageCount.collectAsStateWithLifecycle()
    val sensors by engine.sensorsUi.collectAsStateWithLifecycle()
    val now by produceState(0L) { while (true) { value = engine.platform.elapsedMs(); delay(1000) } }
    val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
    Row(
        Modifier.fillMaxWidth().height(34.dp).background(c.top).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        StatusCell("Receiver", st.deviceName ?: "none")
        StatusCell("Mode", if (!st.running) "idle" else if (st.mode == RxMode.SWEEP) "sweep" else "decode")
        st.band?.let { StatusCell("Band", it.name) }
        if (st.nextBandAtMs > 0 && st.band != null) StatusCell("Switch in", "${((st.nextBandAtMs - now) / 1000).coerceAtLeast(0)} s")
        StatusCell("Packets", "$count")
        StatusCell("Sensors", "${sensors.size}")
        Spacer(Modifier.weight(1f))
        Text(st.status, color = c.topMuted, fontSize = 11.sp, maxLines = 1, modifier = Modifier.widthIn(max = 380.dp))
        LedCell("USB", if (st.deviceReady) "ok" else "off")
        LedCell("RX", if (st.running) "ok" else "off")
        LedCell("Error", if (st.error != null) "bad" else "off")
        Text(time, color = c.topText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun StatusCell(label: String, value: String) {
    val c = LocalWx.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label ", color = c.topMuted, fontSize = 12.sp)
        Text(value, color = c.topText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun LedCell(label: String, state: String) {
    val c = LocalWx.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, color = c.topMuted, fontSize = 12.sp)
        Led(state)
    }
}

@Composable
private fun RailItem(icon: ImageVector, label: String, selected: Boolean, modifier: Modifier = Modifier.width(64.dp), onClick: () -> Unit) {
    val c = LocalWx.current
    Column(
        modifier.clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick).padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WxIcon(icon, label, if (selected) c.brand else c.topMuted, 22.dp)
        Text(label, color = if (selected) Color.White else c.topMuted, fontSize = 10.sp, maxLines = 1, textAlign = TextAlign.Center)
    }
}

// --- About ---------------------------------------------------------------------------------

@Composable
private fun AboutDialog(onClose: () -> Unit) {
    val c = LocalWx.current
    var credits by remember { mutableStateOf(false) }
    if (credits) CreditsDialog { credits = false }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { credits = true }) { Text("Credits") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onClose) { Text("Close") }
            }
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                BrandLockup(24.sp, wx = if (c.dark) OpenWxWhite else c.text)
                Text("Version " + AppInfo.VERSION_NAME, fontSize = 14.sp, color = c.muted)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Dashboard for wireless weather sensors: temperature, humidity, wind, rain and more, received on 433 and 868 MHz " +
                    "with a software defined radio and decoded by rtl_433.", color = c.text)
                Text("Receivers: RTL-SDR sticks (librtlsdr) and Airspy R2 / Mini (own Kotlin USB driver from PhoenixSDR), on Windows " +
                    "(WinUSB) and Android (USB-OTG). Functions: dashboard with 24 h charts, spectrum sweep, raw decoder with device type " +
                    "identification, sensor names and units.", color = c.muted, fontSize = 13.sp)
                Text("Built on the PhoenixSDR core of the OpenWX family.", color = c.muted, fontSize = 13.sp)
                Text("© 2026 Meinhard F. Guenther, DL2MF · OpenWX.de · GPL v2+", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                HorizontalDivider(color = c.line)
                Text("Free software under the GNU GPL v2 or later. Third-party components and the note on AI generation: see Credits.",
                    color = c.muted, fontSize = 12.sp)
            }
        },
    )
}

private data class Credit(val name: String, val licence: String, val authors: String, val use: String)

private val credits = listOf(
    Credit("PhoenixSDR", "GPL-2.0-or-later", "Meinhard F. Guenther, DL2MF",
        "DSP core (sweep, spectrum, ISM channel), RTL-SDR and Airspy drivers, menu rail, theme and decoder pages this app is built from."),
    Credit("rtl_433 25.02", "GPL-2.0-or-later", "Benjamin Larsson and the rtl_433 contributors",
        "Device decoders, pulse detector and baseband code for the 433 / 868 MHz sensors."),
    Credit("librtlsdr (osmocom, RTL-SDR Blog)", "GPL-2.0-or-later", "Steve Markgraf, Dimitri Stolnikov, Hoernchen, Kyle Keen and contributors",
        "RTL2832U / tuner driver for RTL-SDR sticks."),
    Credit("libusb 1.0.27", "LGPL-2.1-or-later", "The libusb project", "USB access (Android file descriptor, Windows WinUSB)."),
    Credit("libairspy (reference)", "BSD-3-Clause", "Benjamin Vernoux, Youssef Touil (Airspy)",
        "USB protocol and conversion the own Kotlin Airspy driver follows; no code linked."),
    Credit("Open-Meteo.com", "Data CC BY 4.0", "Open-Meteo, data from national weather services",
        "Web WX: weather and geocoding web service; request and settings as in OpenWXStation (DL2MF)."),
    Credit("Kotlin, kotlinx.coroutines", "Apache-2.0", "JetBrains and contributors", "Language and concurrency of the app."),
    Credit("Compose Multiplatform, Material 3, AndroidX", "Apache-2.0", "JetBrains, the Android Open Source Project",
        "User interface on Windows and Android."),
    Credit("org.json", "Public domain (JSON License)", "Douglas Crockford and contributors", "JSON of the settings and the rtl_433 messages (Windows)."),
    Credit("Android NDK, LLVM", "Apache-2.0 with LLVM exception", "Google, the LLVM project", "C++ toolchain of the DSP core."),
)

@Composable
private fun CreditsDialog(onClose: () -> Unit) {
    val c = LocalWx.current
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxWidth(0.92f).fillMaxHeight(0.85f)
                .clip(RoundedCornerShape(20.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(20.dp)),
        ) {
            Text("Credits", color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 24.dp, top = 20.dp, end = 24.dp, bottom = 4.dp))
            Text("Third-party components used in OpenWX Wetterstation, with thanks to their authors.",
                color = c.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 24.dp))
            HorizontalDivider(color = c.line, modifier = Modifier.padding(top = 12.dp))
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(credits) { cr ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(cr.name, color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text(cr.licence, color = c.muted, fontSize = 12.sp)
                        }
                        Text(cr.authors, color = c.text, fontSize = 13.sp)
                        Text(cr.use, color = c.muted, fontSize = 12.sp)
                    }
                    HorizontalDivider(color = c.line2)
                }
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Made with AI", color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text("OpenWX Wetterstation was written with Claude, an AI model by Anthropic, working in Claude Code, reusing the " +
                            "PhoenixSDR code base: the dashboard, sensor model, engine and screens of this app.", color = c.text, fontSize = 13.sp)
                        Text("Meinhard F. Guenther, DL2MF, set the goals and the user interface of the OpenWX family and directs the work.",
                            color = c.text, fontSize = 13.sp)
                    }
                }
            }
            HorizontalDivider(color = c.line)
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onClose) { Text("Close") }
            }
        }
    }
}
