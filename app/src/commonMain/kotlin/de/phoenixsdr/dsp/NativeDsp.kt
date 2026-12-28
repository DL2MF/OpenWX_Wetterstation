package de.phoenixsdr.dsp

import java.nio.ByteBuffer

/**
 * One native receive chain (libphoenixdsp): raw device samples in, rtl_433
 * sensor decoding and the wideband sweep out. Push from the device thread.
 */
class NativeDsp : AutoCloseable {
    private var handle: Long = nativeCreate()

    /** [decimation] (power of two) narrows the live view to sampleRate / decimation. */
    fun configure(sampleRate: Double, fftSize: Int, averages: Int, fps: Double, decimation: Int = 1) =
        nativeConfigure(handle, sampleRate, fftSize, averages, fps, decimation)

    /** Airspy bulk data in a direct buffer. True when a new frame is ready. */
    fun pushAirspy(buffer: ByteBuffer, bytes: Int): Boolean = nativePushAirspy(handle, buffer, bytes)

    fun pushDemo(count: Int, centerHz: Double): Boolean = nativePushDemo(handle, count, centerHz)

    // --- wideband sweep ---------------------------------------------------

    /** Sets up a sweep; returns the number of hops. [history]: each bin is averaged over about this many sweeps. */
    fun sweepConfigure(startHz: Double, stopHz: Double, rate: Double, fftSize: Int, averages: Int, usable: Double, history: Int): Int =
        nativeSweepConfigure(handle, startHz, stopHz, rate, fftSize, averages, usable, history)

    fun sweepHopCenter(hop: Int): Double = nativeSweepHopCenter(handle, hop)
    fun sweepBegin(hop: Int) = nativeSweepBegin(handle, hop)
    fun sweepPushAirspy(buffer: ByteBuffer, bytes: Int, collect: Boolean): Boolean =
        nativeSweepPushAirspy(handle, buffer, bytes, collect)
    /** Airspy packed 12-bit stream (CMD_SET_PACKING 1) for [pushAirspy] / [sweepPushAirspy]. */
    fun setAirspyPacking(on: Boolean) = nativeSetAirspyPacking(handle, on)
    fun sweepPushDemo(count: Int): Boolean = nativeSweepPushDemo(handle, count)

    /** Band power over [fromHz, toHz); returns the number of complete sweeps. */
    fun sweepRead(out: FloatArray, fromHz: Double, toHz: Double): Long = nativeSweepRead(handle, out, fromHz, toHz)

    /** [sweeps, hopsDone, noiseFloorDb] */
    fun sweepStats(): DoubleArray = nativeSweepStats(handle)

    /** 5 values per signal: startHz, stopHz, peakHz, peakDb, snrDb. */
    fun sweepSignals(thresholdDb: Float, mergeHz: Double): DoubleArray = nativeSweepSignals(handle, thresholdDb, mergeHz)

    // --- sensors (rtl_433) ---------------------------------------------------

    /** ISM sensors with rtl_433 at [freqHz]; false when outside the window. */
    fun setIsm(on: Boolean, centerHz: Double, freqHz: Double): Boolean = nativeSetIsm(handle, on, centerHz, freqHz)
    val ismDevices: Int get() = nativeIsmDevices(handle)
    /** Decoded sensor messages newer than [afterId], as JSON. */
    fun messagesJson(afterId: Long): String = nativeMessages(handle, afterId)

    /** For other native modules (RTL-SDR) that push into this pipeline. */
    val pipelineHandle: Long get() = handle

    val frameId: Long get() = nativeFrameId(handle)

    override fun close() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    companion object {
        init {
            System.loadLibrary("phoenixdsp")
        }

        @JvmStatic private external fun nativeCreate(): Long
        @JvmStatic private external fun nativeDestroy(h: Long)
        @JvmStatic private external fun nativeConfigure(h: Long, rate: Double, fftSize: Int, averages: Int, fps: Double, decimation: Int)
        @JvmStatic private external fun nativePushAirspy(h: Long, buffer: ByteBuffer, bytes: Int): Boolean
        @JvmStatic private external fun nativePushDemo(h: Long, count: Int, centerHz: Double): Boolean
        @JvmStatic private external fun nativeFrameId(h: Long): Long
        @JvmStatic private external fun nativeSetIsm(h: Long, on: Boolean, centerHz: Double, freqHz: Double): Boolean
        @JvmStatic private external fun nativeIsmDevices(h: Long): Int
        @JvmStatic private external fun nativeMessages(h: Long, afterId: Long): String
        @JvmStatic private external fun nativeSweepConfigure(h: Long, startHz: Double, stopHz: Double, rate: Double, fftSize: Int, averages: Int, usable: Double, history: Int): Int
        @JvmStatic private external fun nativeSweepHopCenter(h: Long, hop: Int): Double
        @JvmStatic private external fun nativeSweepBegin(h: Long, hop: Int)
        @JvmStatic private external fun nativeSweepPushAirspy(h: Long, buffer: ByteBuffer, bytes: Int, collect: Boolean): Boolean
        @JvmStatic private external fun nativeSetAirspyPacking(h: Long, on: Boolean)
        @JvmStatic private external fun nativeSweepPushDemo(h: Long, count: Int): Boolean
        @JvmStatic private external fun nativeSweepRead(h: Long, out: FloatArray, fromHz: Double, toHz: Double): Long
        @JvmStatic private external fun nativeSweepStats(h: Long): DoubleArray
        @JvmStatic private external fun nativeSweepSignals(h: Long, thresholdDb: Float, mergeHz: Double): DoubleArray
    }
}
