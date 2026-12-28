package de.wetterstation.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import de.phoenixsdr.desktop.NativeLibs
import de.phoenixsdr.platform.Platforms
import de.wetterstation.data.SettingsStore
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.ui.AppShell
import de.wetterstation.ui.LocalUiPlatform
import de.wetterstation.ui.Screen
import de.wetterstation.ui.UiPlatform
import de.wetterstation.ui.WEB_TAB
import de.wetterstation.ui.LOCATION_TAB
import de.wetterstation.ui.theme.WxTheme
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/**
 * Development tool: renders every screen offscreen (demo sensors, day and night) into PNG files.
 *   java ... de.wetterstation.desktop.ScreenshotsKt <outDir> [width height [nodemo]]
 * "nodemo": without the demo sensors, so the dashboard shows the Web WX backup.
 */
fun main(args: Array<String>) {
    val out = File(args.getOrElse(0) { "screenshots" }).apply { mkdirs() }
    val w = args.getOrNull(1)?.toInt() ?: 1360
    val h = args.getOrNull(2)?.toInt() ?: 860
    NativeLibs.load()
    val platform = DesktopPlatform().also { Platforms.current = it }
    val settings = SettingsStore(platform)
    val demo = args.getOrNull(3) != "nodemo"
    settings.update { it.copy(demo = demo) }
    val engine = WeatherEngine(platform, settings)
    Thread.sleep(6000)   // demo backfill and the first live packets
    val owner = object : LifecycleOwner {
        val reg = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = reg
    }
    val ui = object : UiPlatform {
        @androidx.compose.runtime.Composable override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {}
        override fun openUrl(url: String) {}
        override fun openFolder(dir: File) = false
        @Suppress("DEPRECATION")
        @androidx.compose.runtime.Composable override fun appIcon(): Painter = painterResource("wetterstation_icon.png")
    }
    val shots = Screen.values().map { it.name.lowercase() to it } + listOf("about" to Screen.DASHBOARD, "settings-web" to Screen.SETTINGS, "settings-sensors" to Screen.SETTINGS, "settings-location" to Screen.SETTINGS, "signal" to Screen.DASHBOARD, "dashboard-max" to Screen.DASHBOARD, "sensors-search" to Screen.SENSORS)
    for (theme in listOf("light", "dark")) for ((name, sc) in shots) {
        de.wetterstation.ui.initialMaxChart = if (name == "dashboard-max") "temp" else null
        de.wetterstation.ui.initialSensorQuery = if (name == "sensors-search") "18..23" else ""
        val scene = ImageComposeScene(w, h, Density(1f)) {
            CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner, LocalUiPlatform provides ui) {
                WxTheme(theme) {
                    if (name == "signal") {
                        AppShell(engine, sc)
                        engine.registry.sensors.value.maxByOrNull { it.signal.size }?.let { x -> de.wetterstation.ui.SignalDialog(x.defaultName, x.signal) {} }
                    } else AppShell(engine, sc, aboutOpen = name == "about", initialSettingsTab = when (name) { "settings-web" -> WEB_TAB; "settings-sensors" -> 2; "settings-location" -> LOCATION_TAB; else -> 0 }) }
            }
        }
        var t = 0L
        repeat(20) { scene.render(t); t += 50_000_000L; Thread.sleep(20) }
        val img = scene.render(t)
        File(out, "$name-$theme.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
        println("wrote $name-$theme.png")
    }
    engine.shutdown()
    System.exit(0)
}
