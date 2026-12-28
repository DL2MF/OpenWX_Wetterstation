package de.phoenixsdr.platform

import java.io.File

/**
 * Everything the shared engine needs from the operating system (PhoenixSDR's Platform,
 * trimmed for Wetterstation). Implementations: AndroidPlatform (src/main) and
 * DesktopPlatform (src/desktopMain).
 */
interface Platform {
    /** "android" or "windows". */
    val name: String
    val debug: Boolean

    /** Private app data (settings, logs, sensor history). */
    val filesDir: File
    /** Folder the user reaches (exports). */
    val userDir: File

    /** Persistent key/value store (SharedPreferences on Android, a properties file on Windows). */
    fun store(name: String): KeyValueStore

    /** Monotonic milliseconds. */
    fun elapsedMs(): Long

    /** USB SDRs (enumeration, access, hot-plug, opening). */
    val usb: UsbHub

    /** Real-time priority for the calling thread (USB readers). */
    fun raiseThreadPriority()

    /** Keeps receiving in the background (Android foreground service; Windows: stay awake). */
    fun keepRunning(on: Boolean)
}

/** The running app's platform, for the few places without an engine reference. */
object Platforms {
    @Volatile private var p: Platform? = null
    var current: Platform
        get() = p ?: error("Platform not set")
        set(v) { p = v }
}

interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}
