package de.wetterstation.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import de.wetterstation.engine.GeoFix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Device position for Settings > Location: network / GPS via LocationManager (no Play services), place name from Geocoder. */
object AndroidLocator {
    fun allowed(ctx: Context) = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun precise(ctx: Context) = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun locate(ctx: Context): GeoFix {
        if (!allowed(ctx)) error("Location permission not granted (Android settings > Apps > Wetterstation > Permissions)")
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!LocationManagerCompat.isLocationEnabled(lm)) error("Location is switched off on this device")
        val enabled = lm.getProviders(true)
        // a recent fix is good enough (a weather station does not move fast)
        val recent = enabled.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 10 * 60_000L }.minByOrNull { it.accuracy }
        // fused (Android 12+, Google), network (Wi-Fi / cell, seconds), then GPS (a minute outdoors)
        val order = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).filter { it in enabled }
        var loc: Location? = recent
        for (p in order) {
            if (loc != null) break
            loc = withTimeoutOrNull(if (p == LocationManager.GPS_PROVIDER) 60_000L else 15_000L) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val cancel = CancellationSignal()
                    cont.invokeOnCancellation { cancel.cancel() }
                    LocationManagerCompat.getCurrentLocation(lm, p, cancel, ContextCompat.getMainExecutor(ctx)) { l -> if (cont.isActive) cont.resume(l) }
                }
            }
        }
        loc ?: error("No position fix (providers: ${order.ifEmpty { enabled }.joinToString()})")
        val name = withContext(Dispatchers.IO) {
            runCatching {
                if (!Geocoder.isPresent()) null
                else @Suppress("DEPRECATION") Geocoder(ctx).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
                    ?.let { a -> a.locality ?: a.subLocality ?: a.subAdminArea }
            }.getOrNull()
        }
        // "approximate" permission: Android snaps the position to a ~2 km grid
        val acc = if (precise(ctx)) loc.accuracy else maxOf(loc.accuracy, 2000f)
        return GeoFix(loc.latitude, loc.longitude, name, "device position ±${if (acc >= 1000) "%.1f km".format(acc / 1000) else "${acc.toInt()} m"}" +
            if (precise(ctx)) "" else " (approximate permission)", acc)
    }
}
