package de.wetterstation.desktop

import de.phoenixsdr.desktop.NativeLibs
import de.phoenixsdr.desktop.Win32
import de.phoenixsdr.desktop.WinUsb
import de.phoenixsdr.desktop.WinUsbPort
import de.phoenixsdr.platform.KeyValueStore
import de.phoenixsdr.platform.Log
import de.phoenixsdr.platform.Platform
import de.phoenixsdr.platform.UsbDev
import de.phoenixsdr.platform.UsbHub
import de.phoenixsdr.platform.UsbKind
import de.phoenixsdr.sdr.SdrSource
import de.phoenixsdr.sdr.airspy.AirspyDevice
import de.phoenixsdr.sdr.rtl.RtlSdrDevice
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties
import kotlin.concurrent.thread

/**
 * The Windows side of [Platform] (from PhoenixSDR):
 *  data   %LOCALAPPDATA%\Wetterstation   (settings, logs, sensor history)
 *  user   %USERPROFILE%\Documents\Wetterstation
 *  USB    libusb on WinUSB inside phoenixdsp.dll
 */
class DesktopPlatform : Platform {
    override val name = "windows"
    override val debug = System.getProperty("wetterstation.debug") == "true"

    override val filesDir: File = File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "Wetterstation").apply { mkdirs() }
    override val userDir: File = File(System.getProperty("user.home"), "Documents/Wetterstation")

    private val logFile = File(filesDir, "logs/wetterstation.log").apply { parentFile.mkdirs() }

    init {
        if (logFile.length() > 10_000_000) logFile.renameTo(File(logFile.parentFile, "wetterstation.1.log"))
        val out = PrintWriter(FileWriter(logFile, true), true)
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
        Log.sink = { level, tag, msg, t ->
            val line = "${fmt.format(LocalDateTime.now())} ${"?VDIWE".getOrElse(level - 1) { '?' }}/$tag: $msg"
            synchronized(out) {
                out.println(line)
                t?.printStackTrace(out)
            }
            if (level >= Log.INFO) System.err.println(line)
        }
    }

    override fun store(name: String): KeyValueStore = PropertiesStore(File(filesDir, "prefs/$name.properties"))

    private val t0 = System.nanoTime()
    override fun elapsedMs(): Long = (System.nanoTime() - t0) / 1_000_000

    override val usb: UsbHub by lazy { WinUsbHub() }

    override fun raiseThreadPriority() { Thread.currentThread().priority = Thread.MAX_PRIORITY }

    override fun keepRunning(on: Boolean) = Win32.keepAwake(on)
}

/** One properties file per store, written on every change. */
private class PropertiesStore(private val file: File) : KeyValueStore {
    private val props = Properties().apply {
        if (file.isFile) runCatching { file.reader(Charsets.UTF_8).use { load(it) } }
    }

    override fun getString(key: String): String? = synchronized(props) { props.getProperty(key) }
    override fun putString(key: String, value: String) = synchronized(props) { props.setProperty(key, value); save() }
    override fun remove(key: String) = synchronized(props) { props.remove(key); save() }

    private fun save() {
        file.parentFile.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writer(Charsets.UTF_8).use { props.store(it, "Wetterstation") }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}

/** USB devices through libusb (WinUSB). No hot-plug events on Windows: polled every 2 s. */
private class WinUsbHub : UsbHub {
    private var listener: UsbHub.Listener? = null
    @Volatile private var last: Set<String> = emptySet()

    init { NativeLibs.load() }

    override fun list(): List<UsbDev> = WinUsb.list().mapNotNull { e ->
        val kind = UsbKind.of(e.vendorId, e.productId) ?: return@mapNotNull null
        UsbDev(kind, e.id, kind.label, e)
    }

    /** WinUSB bound and not in use by another program. */
    override fun hasAccess(d: UsbDev): Boolean = WinUsb.list(probe = true).firstOrNull { it.id == d.id }?.usable == 1

    override fun requestAccess(d: UsbDev, done: (Boolean) -> Unit) {
        Log.w("WinUsbHub", "${d.label}: no WinUSB access (driver not WinUSB, or in use by another program)")
        done(false)
    }

    override fun watch(listener: UsbHub.Listener) {
        val first = this.listener == null
        this.listener = listener
        if (!first) return
        last = WinUsb.list().map { it.id }.toSet()
        thread(name = "usb-poll", isDaemon = true) {
            while (true) {
                Thread.sleep(2000)
                runCatching {
                    val ids = WinUsb.list().map { it.id }.toSet()
                    if (ids != last) {
                        val added = ids - last
                        val removed = last - ids
                        last = ids
                        if (removed.isNotEmpty()) listener.onDetached(null, removed.singleOrNull())
                        if (added.isNotEmpty()) listener.onAttached()
                    }
                }
            }
        }
    }

    override fun openSdr(d: UsbDev): SdrSource = when (d.kind) {
        UsbKind.RTLSDR -> RtlSdrDevice.open(-1)
        UsbKind.AIRSPY -> AirspyDevice.open(WinUsbPort.open(d.handle as WinUsb.Entry))
    }
}
