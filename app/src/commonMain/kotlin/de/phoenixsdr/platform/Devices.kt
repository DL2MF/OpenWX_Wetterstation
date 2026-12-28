package de.phoenixsdr.platform

import de.phoenixsdr.sdr.SdrSource

/**
 * The USB receivers Wetterstation drives (from PhoenixSDR, trimmed to RTL-SDR and Airspy R2 / Mini).
 * The package stays de.phoenixsdr: the shared native core (phoenixdsp) binds its JNI names to it.
 */
enum class UsbKind(val label: String) {
    AIRSPY("Airspy"), RTLSDR("RTL-SDR");

    companion object {
        /** By USB vendor / product id; null = not ours. */
        fun of(vendorId: Int, productId: Int): UsbKind? = when {
            vendorId == 0x1D50 && productId == 0x60A1 -> AIRSPY
            de.phoenixsdr.sdr.rtl.RtlSdrDevice.isRtlSdr(vendorId, productId) -> RTLSDR
            else -> null
        }
    }
}

/** One plugged-in device; [handle] is the platform's own object (UsbDevice on Android). */
class UsbDev(val kind: UsbKind, val id: String, val label: String, val handle: Any?) {
    override fun equals(other: Any?) = other is UsbDev && other.id == id
    override fun hashCode() = id.hashCode()
}

/** USB devices of the platform: listing, access, hot-plug and opening. */
interface UsbHub {
    interface Listener {
        fun onAttached()
        /** [kind] null when the platform cannot tell what left; [id] the [UsbDev.id] that left, when known. */
        fun onDetached(kind: UsbKind?, id: String?)
    }

    fun list(): List<UsbDev>
    fun hasAccess(d: UsbDev): Boolean
    /** Asks the user (Android permission dialog); [done] runs on the main thread. */
    fun requestAccess(d: UsbDev, done: (Boolean) -> Unit)
    fun watch(listener: Listener)
    /** Opens an SDR; throws with a readable message when it fails. */
    fun openSdr(d: UsbDev): SdrSource
}
