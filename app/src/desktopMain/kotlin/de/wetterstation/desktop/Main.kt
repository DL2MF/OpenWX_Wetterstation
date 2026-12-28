package de.wetterstation.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.phoenixsdr.desktop.NativeLibs
import de.phoenixsdr.platform.Platforms
import de.wetterstation.AppInfo
import de.wetterstation.data.SettingsStore
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.ui.AppShell
import de.wetterstation.ui.LocalUiPlatform
import de.wetterstation.ui.UiPlatform
import de.wetterstation.ui.theme.LocalWx
import de.wetterstation.ui.theme.WxTheme
import java.awt.Desktop
import java.awt.event.KeyEvent
import java.io.File
import java.net.URI

/** Wetterstation for Windows: the shared engine and screens in a Compose Desktop window. */
fun main() {
    NativeLibs.load()
    val platform = DesktopPlatform().also { Platforms.current = it }
    val settings = SettingsStore(platform)
    // test runs: -Dwetterstation.demo=true switches the demo sensors on
    System.getProperty("wetterstation.demo")?.let { d -> settings.update { it.copy(demo = d == "true") } }
    val engine = WeatherEngine(platform, settings)

    application {
        val state = rememberWindowState(size = DpSize(1360.dp, 860.dp))
        Window(
            onCloseRequest = {
                engine.shutdown()
                exitApplication()
            },
            title = "OpenWX Wetterstation ${AppInfo.VERSION_NAME}",
            icon = @Suppress("DEPRECATION") painterResource("wetterstation_icon.png"),
            state = state,
        ) {
            window.minimumSize = java.awt.Dimension(900, 600)
            val ui = remember { DesktopUiPlatform(window) }
            val s by settings.state.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalUiPlatform provides ui) {
                WxTheme(s.theme) {
                    Box(Modifier.fillMaxSize().background(LocalWx.current.top)) { AppShell(engine) }
                }
            }
        }
    }
}

private class DesktopUiPlatform(private val window: java.awt.Window) : UiPlatform {
    /** Escape = back. */
    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        val cb by rememberUpdatedState(onBack)
        val on by rememberUpdatedState(enabled)
        DisposableEffect(window) {
            val d = java.awt.KeyEventDispatcher { e ->
                if (on && e.id == KeyEvent.KEY_PRESSED && e.keyCode == KeyEvent.VK_ESCAPE && e.component?.let { javax.swing.SwingUtilities.getWindowAncestor(it) } == window) {
                    cb(); true
                } else false
            }
            java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(d)
            onDispose { java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(d) }
        }
    }

    override fun openUrl(url: String) { runCatching { Desktop.getDesktop().browse(URI(url)) } }

    override fun openFolder(dir: File): Boolean = runCatching { dir.mkdirs(); Desktop.getDesktop().open(dir); true }.getOrDefault(false)

    @Suppress("DEPRECATION")
    @Composable
    override fun appIcon(): Painter = painterResource("wetterstation_icon.png")
}
