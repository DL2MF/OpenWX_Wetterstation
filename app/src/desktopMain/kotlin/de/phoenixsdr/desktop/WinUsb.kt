package de.phoenixsdr.desktop

/** USB list from phoenixdsp.dll (libusb, WinUSB backend). */
object WinUsb {
    init {
        NativeLibs.load()
    }

    /** One device; [usable] 1 = libusb can open it, 0 = not (other driver or busy), -1 = not probed. */
    class Entry(val vendorId: Int, val productId: Int, val bus: Int, val address: Int, val usable: Int) {
        val id get() = "%04x:%04x@%d.%d".format(vendorId, productId, bus, address)
    }

    @JvmStatic private external fun nativeList(probe: Boolean): Array<String>

    fun list(probe: Boolean = false): List<Entry> = nativeList(probe).mapNotNull { s ->
        val p = s.split(':')
        if (p.size < 5) null
        else Entry(p[0].toInt(16), p[1].toInt(16), p[2].toInt(), p[3].toInt(), p[4].toInt())
    }
}

/** Small Win32 calls from phoenixdsp.dll. */
object Win32 {
    init {
        NativeLibs.load()
    }

    @JvmStatic private external fun nativeKeepAwake(on: Boolean)

    fun keepAwake(on: Boolean) = runCatching { nativeKeepAwake(on) }.let { }
}

/** Loads libusb-1.0.dll before phoenixdsp.dll: Windows ignores java.library.path for a DLL's own dependencies. */
object NativeLibs {
    @Volatile private var loaded = false

    @Synchronized
    fun load() {
        if (loaded) return
        // installed / portable app: the DLLs sit in the app's resources folder; gradle run: java.library.path
        val dir = System.getProperty("compose.application.resources.dir")?.let { java.io.File(it) }?.takeIf { java.io.File(it, "phoenixdsp.dll").isFile }
        if (dir != null) {
            System.load(java.io.File(dir, "libusb-1.0.dll").absolutePath)
            System.load(java.io.File(dir, "phoenixdsp.dll").absolutePath)
        } else {
            System.loadLibrary("libusb-1.0")
            System.loadLibrary("phoenixdsp")
        }
        loaded = true
    }
}