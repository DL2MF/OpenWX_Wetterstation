package de.phoenixsdr.sdr

import de.phoenixsdr.dsp.NativeDsp

enum class GainMode { LINEARITY, SENSITIVITY, MANUAL }

data class GainSettings(
    // Default as OpenWX SDRX runs the Airspy: manual LNA / mixer / VGA 14 / 14 / 14.
    // The presets (sensitivity 14 is LNA 14, mixer 9, VGA 6) leave weak sondes
    // under the ADC noise: a DFM at 17 km decoded only with 14 / 14 / 14.
    val mode: GainMode = GainMode.MANUAL,
    /** 0..21 for the linearity / sensitivity presets. */
    val preset: Int = 14,
    val lna: Int = 14,
    val mixer: Int = 14,
    val vga: Int = 14,
    val lnaAgc: Boolean = false,
    val mixerAgc: Boolean = false,
    /** HackRF: the 14 dB RF amp (manual mode). */
    val amp: Boolean = false,
)

/** Callbacks from a streaming source, called on its own thread. */
interface StreamListener {
    fun onFrame()
    fun onError(message: String)
}

/** A sweep set up in the native pipeline: hop centres and timing. */
data class SweepPlan(
    val centers: DoubleArray,
    val sampleRate: Int,
    /** IQ samples collected per hop (fft size x averages). */
    val samplesPerHop: Int,
    /** Data thrown away after each retune while the tuner settles. */
    val settleMs: Double,
    /** HackRF firmware sweep (as hackrf_sweep); null = host-driven hops. */
    val firmware: FirmwareSweep? = null,
)

/**
 * HackRF firmware sweep: the device hops by itself over [startMHz, stopMHz] in steps of
 * [stepHz] (INTERLEAVED: +step/4, +3 step/4), the LO [offsetHz] above each step frequency;
 * [blocksPerStep] blocks of 16384 bytes per step.
 */
data class FirmwareSweep(
    val startMHz: Int,
    val stopMHz: Int,
    val sampleRate: Int,
    val stepHz: Long,
    val offsetHz: Long,
    val blocksPerStep: Int,
)

interface SweepListener {
    /** A hop is complete; `sweepDone` when it was the last one of a sweep. */
    fun onHop(hop: Int, sweepDone: Boolean)
    fun onError(message: String)
}

/** A receiver front end that feeds a native pipeline. */
interface SdrSource {
    val name: String
    val details: String
    /** Supported IQ sample rates in samples/s, highest first. */
    val sampleRates: List<Int>
    val minHz: Long
    val maxHz: Long
    val hasBiasTee: Boolean
    /** Which USB receiver this is (null: demo / replay). */
    val usbKind: de.phoenixsdr.platform.UsbKind? get() = null

    fun setFrequency(hz: Long): Boolean
    fun setSampleRate(rate: Int): Boolean
    fun applyGain(gain: GainSettings): Boolean
    fun setBiasTee(on: Boolean): Boolean
    /** Airspy: fast mode (packed 12-bit samples) or standard (16-bit); others ignore it. */
    fun setFastMode(on: Boolean) {}

    fun start(dsp: NativeDsp, listener: StreamListener)

    /** Hops the tuner across [plan] continuously until [stop]. */
    fun startSweep(dsp: NativeDsp, plan: SweepPlan, listener: SweepListener)

    fun stop()
    fun close()
}
