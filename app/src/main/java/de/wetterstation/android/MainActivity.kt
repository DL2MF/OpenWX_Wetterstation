package de.wetterstation.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.phoenixsdr.platform.Platforms
import de.wetterstation.R
import de.wetterstation.data.SettingsStore
import de.wetterstation.engine.WeatherEngine
import de.wetterstation.ui.AppShell
import de.wetterstation.ui.LocalUiPlatform
import de.wetterstation.ui.UiPlatform
import de.wetterstation.ui.theme.WxTheme
import java.io.File

class WxApp : Application() {
    val platform: AndroidPlatform by lazy { AndroidPlatform(this).also { Platforms.current = it } }
    val settings: SettingsStore by lazy { SettingsStore(platform) }
    val engine: WeatherEngine by lazy { WeatherEngine(platform, settings) }

    override fun onCreate() {
        super.onCreate()
        // device position for Settings > Location (falls back to the internet address without permission)
        de.wetterstation.engine.DeviceLocator.locate = { AndroidLocator.locate(this) }
    }
}

/** Wetterstation for Android: the same dashboard and screens as on Windows. */
class MainActivity : ComponentActivity() {
    private val engine get() = (application as WxApp).engine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = AndroidUi(this)
        val ask = buildList {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) add(android.Manifest.permission.POST_NOTIFICATIONS)
            // automatic location: ask once for the (coarse) device position
            // precise if the user allows it: "approximate" is snapped to a ~2 km grid
            if (engine.settings.value.locationAuto && !AndroidLocator.precise(this@MainActivity)) {
                add(android.Manifest.permission.ACCESS_FINE_LOCATION); add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
            }
        }
        if (ask.isNotEmpty()) requestPermissions(ask.toTypedArray(), 1)
        enableEdgeToEdge()
        val e = engine
        setContent {
            val s by e.settings.state.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalUiPlatform provides ui) {
                WxTheme(s.theme) { AppShell(e) }
            }
        }
    }

    @Deprecated("Activity Result API; kept for the one-shot location request")
    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (AndroidLocator.allowed(this) && engine.settings.value.locationAuto) engine.locations.detect()
    }

    override fun onResume() {
        super.onResume()
        engine.refreshDevices()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        engine.refreshDevices()
    }
}

private class AndroidUi(private val activity: ComponentActivity) : UiPlatform {
    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)

    override fun openUrl(url: String) {
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    override fun openFolder(dir: File): Boolean = false

    @Composable
    override fun appIcon(): Painter = painterResource(R.drawable.wetterstation_icon)
}
