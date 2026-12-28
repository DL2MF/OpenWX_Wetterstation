package de.phoenixsdr.sdr.rtl

import de.phoenixsdr.platform.Log
import de.phoenixsdr.dsp.NativeDsp
import de.phoenixsdr.sdr.GainMode
import de.phoenixsdr.sdr.GainSettings
import de.phoenixsdr.sdr.SdrSource
import de.phoenixsdr.sdr.StreamListener
import de.phoenixsdr.sdr.SweepListener
import de.phoenixsdr.sdr.SweepPlan

/** JNI entry points of the RTL-SDR module in libphoenixdsp. */
internal object RtlNative {
    init {
        System.loadLibrary("phoenixdsp")
    }

    @JvmStatic external fun nativeCreate(): Long
    @JvmStatic external fun nativeDestroy(h: Long)
    @JvmStatic external fun nativeOpen(h: Long, fd: Int): String
    @JvmStatic external fun nativeDescription(h: Long): String
    @JvmStatic external fun nativeGains(h: Long): IntArray
    @JvmStatic external fun nativeSetFrequency(h: Long, hz: Long): Boolean
    @JvmStatic external fun nativeSetSampleRate(h: Long, rate: Int): Boolean
    @JvmStatic external fun nativeSetGain(h: Long, tenths: Int)
    @JvmStatic external fun nativeSetBiasTee(h: Long, on: Boolean)
    @JvmStatic external fun nativeStartLive(h: Long, pipeline: Long): Boolean
    @JvmStatic external fun nativeStartSweep(h: Long, pipeline: Long, centers: DoubleArray, rate: Int, settleMs: Double): Boolean
    @JvmStatic external fun nativeStop(h: Long)
    @JvmStatic external fun nativeClose(h: Long)
    @JvmStatic external fun nativeFailed(h: Long): Boolean
}

/**
 * RTL2832U dongles (RTL-SDR Blog V3/V4 and others) through librtlsdr, opened
 * from Android's file descriptor as in OpenWXDroid / OpenWX SDRX, or found by\n * libusb itself on Windows (WinUSB). The stream
 * runs natively into the pipeline; a light watcher thread here reports new
 * frames / hops and a dongle that went away.
 */
class RtlSdrDevice private constructor(
    private val handle: Long,
    private val onClose: () -> Unit,
) : SdrSource {
    override val usbKind get() = de.phoenixsdr.platform.UsbKind.RTLSDR

    override val name = "RTL-SDR"
    override val details: String = RtlNative.nativeDescription(handle)
    override val sampleRates = listOf(2_880_000, 2_400_000, 2_048_000, 1_920_000, 1_024_000)
    override val minHz = 24_000_000L
    override val maxHz = 1_766_000_000L
    override val hasBiasTee = true

    private val gains: IntArray = RtlNative.nativeGains(handle)
    @Volatile private var watcher: Thread? = null
    @Volatile private var watching = false

    override fun setFrequency(hz: Long) = RtlNative.nativeSetFrequency(handle, hz.coerceIn(minHz, maxHz))
    override fun setSampleRate(rate: Int) = RtlNative.nativeSetSampleRate(handle, rate)

    /**
     * The presets 0..21 map onto the tuner's gain table; manual uses the LNA
     * slider (0..14) the same way; LNA AGC = tuner AGC.
     */
    override fun applyGain(gain: GainSettings): Boolean {
        if (gains.isEmpty()) return false
        val tenths = when {
            gain.mode == GainMode.MANUAL && gain.lnaAgc -> -1
            gain.mode == GainMode.MANUAL -> gains[(gain.lna * (gains.size - 1)) / 14]
            else -> gains[(gain.preset.coerceIn(0, 21) * (gains.size - 1)) / 21]
        }
        RtlNative.nativeSetGain(handle, tenths)
        return true
    }

    override fun setBiasTee(on: Boolean): Boolean {
        RtlNative.nativeSetBiasTee(handle, on)
        return true
    }

    override fun start(dsp: NativeDsp, listener: StreamListener) {
        stop()
        if (!RtlNative.nativeStartLive(handle, dsp.pipelineHandle)) {
            listener.onError("RTL-SDR did not start")
            return
        }
        watch {
            var last = dsp.frameId
            while (watching) {
                Thread.sleep(15)
                if (RtlNative.nativeFailed(handle)) {
                    listener.onError("RTL-SDR stream stopped (dongle removed?)")
                    return@watch
                }
                val id = dsp.frameId
                if (id != last) {
                    last = id
                    listener.onFrame()
                }
            }
        }
    }

    override fun startSweep(dsp: NativeDsp, plan: SweepPlan, listener: SweepListener) {
        stop()
        if (!RtlNative.nativeStartSweep(handle, dsp.pipelineHandle, plan.centers, plan.sampleRate, plan.settleMs)) {
            listener.onError("RTL-SDR sweep did not start")
            return
        }
        watch {
            var lastHops = dsp.sweepStats()[1].toLong()
            var lastSweeps = dsp.sweepStats()[0].toLong()
            while (watching) {
                Thread.sleep(10)
                if (RtlNative.nativeFailed(handle)) {
                    listener.onError("RTL-SDR retune or stream failed")
                    return@watch
                }
                val st = dsp.sweepStats()
                val hops = st[1].toLong()
                val sweeps = st[0].toLong()
                if (hops != lastHops) {
                    lastHops = hops
                    val done = sweeps != lastSweeps
                    lastSweeps = sweeps
                    listener.onHop(((hops - 1) % plan.centers.size).toInt(), done)
                }
            }
        }
    }

    private fun watch(body: () -> Unit) {
        watching = true
        watcher = Thread({
            try {
                body()
            } catch (_: InterruptedException) {
            }
        }, "rtl-watch").also { it.start() }
    }

    override fun stop() {
        watching = false
        watcher?.let {
            it.interrupt()
            it.join(500)
        }
        watcher = null
        RtlNative.nativeStop(handle)
    }

    override fun close() {
        stop()
        RtlNative.nativeClose(handle)
        RtlNative.nativeDestroy(handle)
        runCatching { onClose() }
        Log.i(TAG, "closed")
    }

    companion object {
        private const val TAG = "RtlSdrDevice"
        private const val REALTEK = 0x0BDA
        private val PRODUCTS = setOf(0x2832, 0x2838, 0x2835, 0x2836, 0x2837, 0x2814, 0x2821)

        fun isRtlSdr(vendorId: Int, productId: Int) = vendorId == REALTEK && productId in PRODUCTS

        /**
         * Opens a dongle: [fd] from Android's UsbDeviceConnection, or -1 to let libusb
         * enumerate (Windows: the first RTL-SDR on WinUSB). [onClose] releases the platform's handle.
         */
        fun open(fd: Int, onClose: () -> Unit = {}): RtlSdrDevice {
            val h = RtlNative.nativeCreate()
            val err = RtlNative.nativeOpen(h, fd)
            if (err.isNotEmpty()) {
                RtlNative.nativeDestroy(h)
                runCatching { onClose() }
                throw IllegalStateException("RTL-SDR: $err")
            }
            Log.i(TAG, "opened: ${RtlNative.nativeDescription(h)}")
            return RtlSdrDevice(h, onClose)
        }
    }
}
