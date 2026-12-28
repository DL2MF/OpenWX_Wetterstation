package de.wetterstation.android

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import de.phoenixsdr.platform.AndroidUsbPort
import de.phoenixsdr.platform.KeyValueStore
import de.phoenixsdr.platform.Log
import de.phoenixsdr.platform.Platform
import de.phoenixsdr.platform.UsbDev
import de.phoenixsdr.platform.UsbHub
import de.phoenixsdr.platform.UsbKind
import de.phoenixsdr.sdr.SdrSource
import de.phoenixsdr.sdr.airspy.AirspyDevice
import de.phoenixsdr.sdr.rtl.RtlSdrDevice
import de.wetterstation.BuildConfig
import java.io.File

/** The Android side of [Platform] (from PhoenixSDR): Context, UsbManager, the receiver service. */
class AndroidPlatform(context: Context) : Platform {
    private val app = context.applicationContext

    init {
        Log.sink = { level, tag, msg, t ->
            when (level) {
                Log.ERROR -> android.util.Log.e(tag, msg, t)
                Log.WARN -> android.util.Log.w(tag, msg, t)
                Log.INFO -> android.util.Log.i(tag, msg, t)
                else -> android.util.Log.d(tag, msg, t)
            }
        }
    }

    override val name = "android"
    override val debug = BuildConfig.DEBUG
    override val filesDir: File get() = app.filesDir
    override val userDir: File get() = app.getExternalFilesDir(null) ?: app.filesDir

    override fun store(name: String): KeyValueStore = object : KeyValueStore {
        private val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        override fun getString(key: String): String? = prefs.all[key]?.toString()
        override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()
        override fun remove(key: String) = prefs.edit().remove(key).apply()
    }

    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()

    override val usb: UsbHub by lazy { AndroidUsbHub(app) }

    override fun raiseThreadPriority() = android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)

    override fun keepRunning(on: Boolean) = RxService.keep(app, on)
}

/** UsbManager with the permission dialog and attach / detach broadcasts. */
private class AndroidUsbHub(private val app: Context) : UsbHub {
    private val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val main = Handler(Looper.getMainLooper())
    private val pending = HashMap<String, (Boolean) -> Unit>()
    private var listener: UsbHub.Listener? = null

    private fun dev(d: UsbDevice): UsbDev? = UsbKind.of(d.vendorId, d.productId)?.let { UsbDev(it, d.deviceName, d.productName ?: it.label, d) }

    override fun list(): List<UsbDev> = usb.deviceList.values.mapNotNull { dev(it) }

    override fun hasAccess(d: UsbDev) = usb.hasPermission(d.handle as UsbDevice)

    override fun requestAccess(d: UsbDev, done: (Boolean) -> Unit) {
        synchronized(pending) {
            if (pending.containsKey(d.id)) return
            pending[d.id] = done
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        usb.requestPermission(d.handle as UsbDevice,
            PendingIntent.getBroadcast(app, 0, Intent(ACTION_USB_PERMISSION).setPackage(app.packageName), flags))
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val cb = device?.let { synchronized(pending) { pending.remove(it.deviceName) } }
                    cb?.let { main.post { it(granted) } }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> listener?.onAttached()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> listener?.onDetached(device?.let { UsbKind.of(it.vendorId, it.productId) }, device?.deviceName)
            }
        }
    }

    override fun watch(listener: UsbHub.Listener) {
        val first = this.listener == null
        this.listener = listener
        if (!first) return
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun openSdr(d: UsbDev): SdrSource {
        val device = d.handle as UsbDevice
        return when (d.kind) {
            UsbKind.RTLSDR -> {
                val conn = usb.openDevice(device) ?: throw IllegalStateException("cannot open the USB device")
                RtlSdrDevice.open(conn.fileDescriptor) { conn.close() }
            }
            UsbKind.AIRSPY -> AirspyDevice.open(AndroidUsbPort.open(usb, device))
        }
    }

    private companion object {
        const val ACTION_USB_PERMISSION = "de.wetterstation.USB_PERMISSION"
    }
}
