package de.phoenixsdr.sdr.airspy

import de.phoenixsdr.platform.UsbPort
import de.phoenixsdr.platform.Log
import de.phoenixsdr.dsp.NativeDsp
import de.phoenixsdr.sdr.GainMode
import de.phoenixsdr.sdr.GainSettings
import de.phoenixsdr.sdr.SdrSource
import de.phoenixsdr.sdr.StreamListener
import de.phoenixsdr.sdr.SweepListener
import de.phoenixsdr.sdr.SweepPlan
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeoutException

/**
 * Airspy One / Airspy Mini over a [UsbPort] (Android USB host API, or libusb on
 * Windows): vendor control requests for setup, a queue of bulk IN transfers for the sample stream.
 * The stream carries 12-bit real ADC samples at twice the IQ rate, packed
 * (8 samples in 12 bytes, CMD_SET_PACKING 1: a quarter less USB data) when the
 * firmware accepts it, else as 16-bit little-endian words; the native core
 * unpacks it and turns it into IQ.
 */
class AirspyDevice private constructor(private val port: UsbPort) : SdrSource {
    override val usbKind get() = de.phoenixsdr.platform.UsbKind.AIRSPY

    override val name: String
    override val details: String
    override val sampleRates: List<Int>
    override val minHz = 24_000_000L
    /** Airspy Mini: 24-1700 MHz; R2: 24-1800 MHz (tuner PLL limit). */
    override val maxHz: Long
    override val hasBiasTee = true

    /** Packed 12-bit samples (3 bytes per IQ sample instead of 4). */
    @Volatile private var packed: Boolean
    /** The firmware accepts packing (CMD_SET_PACKING). */
    private val packingOk: Boolean
    /** Fast mode (Settings > Live spectrum > FFT): packed samples; standard = 16-bit words as in 0.13.0. */
    @Volatile private var fast = false

    @Volatile private var reader: Reader? = null

    // One control request at a time: overlapping requests (a sweep retune
    // still running while a stop or restart sends RECEIVER_MODE) leave this
    // firmware in a state where it no longer answers.
    // Declared before init {}, which already sends requests.
    private val ctrlLock = Any()


    init {
        val version = ctrlIn(CMD_VERSION_STRING_READ, 0, 0, 128)
            ?.let { b -> String(b, Charsets.US_ASCII).substringBefore('\u0000').trim() }
            .orEmpty()
        val serial = ctrlIn(CMD_BOARD_PARTID_SERIALNO_READ, 0, 0, 24)?.let { b ->
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            val s2 = bb.getInt(16).toLong() and 0xffffffffL
            val s3 = bb.getInt(20).toLong() and 0xffffffffL
            "%08X%08X".format(s2, s3)
        }.orEmpty()
        if (version.isEmpty() && serial.isEmpty()) {
            // Control requests unanswered: the firmware hangs (seen after a
            // retune it could not lock). Only a power cycle helps.
            throw IllegalStateException("Airspy does not answer. Unplug it and plug it in again.")
        }
        sampleRates = readSampleRates()
        name = if (version.contains("MINI", ignoreCase = true) || sampleRates.contains(6_000_000)) "Airspy Mini" else "Airspy"
        maxHz = if (name == "Airspy Mini") 1_700_000_000L else 1_800_000_000L
        details = buildString {
            append(version.ifEmpty { "firmware unknown" })
            if (serial.isNotEmpty()) append(" · S/N ").append(serial)
        }
        // packing: wValue 0, wIndex 1 = on (as libairspy airspy_set_packing)
        packingOk = PACKING && ctrlIn(CMD_SET_PACKING, 0, 1, 1) != null
        packed = packingOk
        // standard mode until the engine asks for fast mode: 16-bit samples
        applyPacking()
        setReceiverMode(false)
        Log.i(TAG, "$name opened: $details, rates $sampleRates, packing ${if (packed) "on" else "off"}")
    }

    // --- control requests -------------------------------------------------

    private fun ctrlIn(request: Int, value: Int, index: Int, length: Int): ByteArray? = synchronized(ctrlLock) {
        val buf = ByteArray(length)
        val n = port.control(REQ_IN, request, value, index, buf, length, CTRL_TIMEOUT_MS)
        if (n < 1) Log.w(TAG, "control IN $request ($value, $index) failed: $n")
        if (n >= 1) buf.copyOf(n) else null
    }

    private fun ctrlOut(request: Int, value: Int, index: Int, data: ByteArray? = null): Boolean = synchronized(ctrlLock) {
        val n = port.control(REQ_OUT, request, value, index, data, data?.size ?: 0, CTRL_TIMEOUT_MS)
        if (n < 0) Log.w(TAG, "control OUT $request ($value, $index) failed: $n")
        n >= 0
    }

    private fun readSampleRates(): List<Int> {
        val count = ctrlIn(CMD_GET_SAMPLERATES, 0, 0, 4)
            ?.takeIf { it.size >= 4 }
            ?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).int }
            ?: 0
        if (count in 1..16) {
            val b = ctrlIn(CMD_GET_SAMPLERATES, 0, count, count * 4)
            if (b != null && b.size >= count * 4) {
                val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                val rates = List(count) { bb.int }.filter { it > 0 }
                if (rates.isNotEmpty()) return rates
            }
        }
        return listOf(10_000_000, 2_500_000)   // firmware without the list: Airspy R2 defaults
    }

    private fun setReceiverMode(on: Boolean) = ctrlOut(CMD_RECEIVER_MODE, if (on) 1 else 0, 0)

    override fun setFrequency(hz: Long): Boolean {
        val f = hz.coerceIn(minHz, maxHz)
        val data = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(f.toInt()).array()
        return ctrlOut(CMD_SET_FREQ, 0, 0, data)
    }

    override fun setSampleRate(rate: Int): Boolean {
        val index = sampleRates.indexOf(rate)
        if (index < 0) return false
        clearHalt()
        return ctrlIn(CMD_SET_SAMPLERATE, 0, index, 1) != null
    }

    override fun applyGain(gain: GainSettings): Boolean = when (gain.mode) {
        GainMode.LINEARITY, GainMode.SENSITIVITY -> {
            val i = (GAIN_STEPS - 1 - gain.preset.coerceIn(0, GAIN_STEPS - 1))
            val lin = gain.mode == GainMode.LINEARITY
            val vga = if (lin) LIN_VGA[i] else SENS_VGA[i]
            val mix = if (lin) LIN_MIXER[i] else SENS_MIXER[i]
            val lna = if (lin) LIN_LNA[i] else SENS_LNA[i]
            setMixerAgc(false) and setLnaAgc(false) and setVga(vga) and setMixer(mix) and setLna(lna)
        }
        GainMode.MANUAL -> {
            var ok = setLnaAgc(gain.lnaAgc) and setMixerAgc(gain.mixerAgc) and setVga(gain.vga)
            if (!gain.lnaAgc) ok = ok and setLna(gain.lna)
            if (!gain.mixerAgc) ok = ok and setMixer(gain.mixer)
            ok
        }
    }

    private fun setLna(v: Int) = ctrlIn(CMD_SET_LNA_GAIN, 0, v.coerceIn(0, 14), 1) != null
    private fun setMixer(v: Int) = ctrlIn(CMD_SET_MIXER_GAIN, 0, v.coerceIn(0, 15), 1) != null
    private fun setVga(v: Int) = ctrlIn(CMD_SET_VGA_GAIN, 0, v.coerceIn(0, 15), 1) != null
    private fun setLnaAgc(on: Boolean) = ctrlIn(CMD_SET_LNA_AGC, 0, if (on) 1 else 0, 1) != null
    private fun setMixerAgc(on: Boolean) = ctrlIn(CMD_SET_MIXER_AGC, 0, if (on) 1 else 0, 1) != null

    /** Bias-T: GPIO port 1, pin 13. */
    override fun setBiasTee(on: Boolean) = ctrlOut(CMD_GPIO_WRITE, if (on) 1 else 0, (1 shl 5) or 13)

    /** CLEAR_FEATURE(ENDPOINT_HALT) on the bulk IN endpoint. */
    private fun clearHalt() {
        synchronized(ctrlLock) { port.clearHalt() }
    }

    // --- streaming --------------------------------------------------------

    override fun setFastMode(on: Boolean) { fast = on }

    /**
     * Packed 12-bit samples only in fast mode. A lost USB packet (512 bytes, not whole 12-byte
     * groups) shifts the packed stream off its grid: the rest of the hop is noise at full scale,
     * which shows as bright stripes in the sweep, more often with a second SDR on the same bus.
     * 16-bit words keep their alignment. Sent while the receiver is off.
     */
    private fun applyPacking() {
        val want = packingOk && fast
        if (want == packed) return
        packed = want && ctrlIn(CMD_SET_PACKING, 0, 1, 1) != null
        if (!packed) ctrlIn(CMD_SET_PACKING, 0, 0, 1)
        Log.i(TAG, "packing ${if (packed) "on (fast mode)" else "off (standard)"}")
    }

    override fun start(dsp: NativeDsp, listener: StreamListener) {
        applyPacking()
        dsp.setAirspyPacking(packed)
        launch(object : Reader("airspy-rx", REQUEST_COUNT, REQUEST_BYTES, listener::onError) {
            override fun onBuffer(buf: ByteBuffer, bytes: Int) {
                if (dsp.pushAirspy(buf, bytes)) listener.onFrame()
            }
        })
    }

    /**
     * Sweep: retune, throw away what was in flight plus the settling time,
     * collect one hop, retune to the next. Few small requests keep the data
     * in flight short (~5 ms at 6 MSPS), which bounds the time per hop.
     */
    override fun startSweep(dsp: NativeDsp, plan: SweepPlan, listener: SweepListener) {
        applyPacking()
        dsp.setAirspyPacking(packed)
        val bytesPerSecond = plan.sampleRate * (if (packed) 3.0 else 4.0)   // 2 real samples per IQ sample
        // packed: requests of whole 12-byte groups holding the same time as 8 x 16 KiB of 16-bit words
        val requestBytes = if (packed) SWEEP_REQUEST_BYTES_PACKED else SWEEP_REQUEST_BYTES
        val inFlight = SWEEP_REQUEST_COUNT * requestBytes
        val settle = (plan.settleMs / 1000.0 * bytesPerSecond).toLong()
        // The last part of the discarded data primes the IQ converter's filter.
        val prime = 8192L
        launch(object : Reader("airspy-sweep", SWEEP_REQUEST_COUNT, requestBytes, listener::onError) {
            var hop = 0
            var received = 0L
            var discard = 0L
            // timing, logged once per sweep for tuning the hop parameters
            var hopStart = 0L
            var sweepStart = 0L
            var slowestNs = 0L
            var slowestHop = 0
            var sweeps = 0

            // Retunes run on their own thread: the reader must keep re-queuing
            // its requests while the firmware tunes (the 8 requests hold only
            // ~5 ms; a reader blocked in a slow retune lets the Airspy's buffer
            // overrun, after which the firmware stops answering).
            val tuner = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "airspy-tune") }
            var tuning = false
            @Volatile var tuneDone = false
            @Volatile var tuneOk = true

            @Volatile var noMoreTunes = false

            override fun beforeStop() {
                noMoreTunes = true
                tuner.shutdown()
                tuner.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS)
            }

            fun tune(h: Int) {
                if (noMoreTunes) return
                hop = h
                tuning = true
                tuneDone = false
                val hz = plan.centers[h].toLong()
                // a stop can shut the tuner down between the check above and here (sweep -> live
                // switch of the auto-listen / auto-record): that is a normal end, not a stream error
                if (tuner.isShutdown) return
                try { tuner.execute {
                    var ok = false
                    for (attempt in 0 until 3) {
                        if (Thread.currentThread().isInterrupted) break
                        if (setFrequency(hz)) {
                            ok = true
                            break
                        }
                        Log.w(TAG, "retune to $hz Hz failed, attempt ${attempt + 1}")
                    }
                    tuneOk = ok
                    tuneDone = true
                } } catch (_: java.util.concurrent.RejectedExecutionException) {
                    noMoreTunes = true
                }
            }

            /** The retune finished: from now on count the data to throw away. */
            fun tuned() {
                if (!tuneOk) throw IllegalStateException("retune to ${(plan.centers[hop] / 1e6).toInt()} MHz failed")
                tuning = false
                dsp.sweepBegin(hop)
                received = 0
                discard = inFlight + settle
                hopStart = System.nanoTime()
                if (hop == 0) {
                    sweepStart = hopStart
                    slowestNs = 0
                }
            }

            override fun onStarted() = tune(0)

            override fun onStopped() {
                // A retune still running must finish before the next start.
                tuner.shutdownNow()
                tuner.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS)
            }

            override fun onBuffer(buf: ByteBuffer, bytes: Int) {
                if (tuning) {
                    // packed: keep the unpacker on the 12-byte grid (16 KiB requests are not whole groups)
                    if (packed && bytes % 12 != 0) dsp.sweepPushAirspy(buf, bytes, false)
                    if (tuneDone) tuned()
                    return
                }
                if (received < discard) {
                    received += bytes
                    // packed: buffers that are not whole 12-byte groups all go through the unpacker, which keeps the sample alignment
                    if (received > discard - prime || (packed && bytes % 12 != 0)) dsp.sweepPushAirspy(buf, bytes, false)
                    return
                }
                received += bytes
                if (dsp.sweepPushAirspy(buf, bytes, true)) {
                    val now = System.nanoTime()
                    if (now - hopStart > slowestNs) {
                        slowestNs = now - hopStart
                        slowestHop = hop
                    }
                    val done = hop == plan.centers.size - 1
                    if (done && (++sweeps <= 3 || sweeps % 20 == 0)) {
                        val ms = (now - sweepStart) / 1e6
                        Log.i(TAG, "sweep $sweeps: ${plan.centers.size} hops in %.0f ms (%.2f ms/hop), slowest hop %.1f MHz %.2f ms"
                            .format(java.util.Locale.US, ms, ms / plan.centers.size, plan.centers[slowestHop] / 1e6, slowestNs / 1e6))
                    }
                    listener.onHop(hop, done)
                    tune(if (done) 0 else hop + 1)
                }
            }
        })
    }

    private fun launch(r: Reader) {
        stop()
        setReceiverMode(false)
        Thread.sleep(30)          // let the firmware drain its USB buffer before the next start
        clearHalt()
        reader = r
        r.start()
    }

    override fun stop() {
        val r = reader ?: return
        reader = null
        // Order matters for this firmware: no more retunes, wait for the one
        // in progress, then stop the receiver WHILE the reader still keeps
        // its requests queued. With no request queued the Airspy's USB buffer
        // fills up, it stops answering control requests and needs a replug.
        r.beforeStop()
        setReceiverMode(false)
        Thread.sleep(20)
        r.running = false
        r.join(2000)
    }

    override fun close() {
        stop()
        runCatching { setBiasTee(false) }
        port.close()
        Log.i(TAG, "closed ${port.name}")
    }

    /** Bulk IN reader: keeps [count] requests of [size] bytes queued. */
    private abstract inner class Reader(
        name: String,
        private val count: Int,
        private val size: Int,
        private val onError: (String) -> Unit,
    ) : Thread(name) {
        @Volatile var running = true

        open fun onStarted() {}
        open fun onStopped() {}
        open fun beforeStop() {}
        abstract fun onBuffer(buf: ByteBuffer, bytes: Int)

        override fun run() {
            de.phoenixsdr.platform.Platforms.current.raiseThreadPriority()
            var queue: de.phoenixsdr.platform.BulkInQueue? = null
            try {
                queue = port.openBulkIn(count, size)
                onStarted()
                // Right after a stop the firmware sometimes refuses the start:
                // give it a moment, clear the endpoint and ask again.
                var started = setReceiverMode(true)
                for (attempt in 1..3) {
                    if (started) break
                    Log.w(TAG, "receiver start refused, attempt $attempt")
                    Thread.sleep(60L * attempt)
                    setReceiverMode(false)
                    clearHalt()
                    started = setReceiverMode(true)
                }
                if (!started) throw IllegalStateException("Airspy did not start")
                var timeouts = 0
                while (running) {
                    val buf = try {
                        queue.next(1000)
                    } catch (e: TimeoutException) {
                        if (++timeouts >= 3) throw IllegalStateException("no data from the Airspy")
                        continue
                    } ?: throw IllegalStateException("USB transfer failed (device removed?)")
                    timeouts = 0
                    val bytes = buf.position()
                    if (bytes > 0 && running) onBuffer(buf, bytes)
                    if (running && !queue.requeue(buf)) throw IllegalStateException("USB request re-queue failed")
                }
            } catch (e: Exception) {
                if (running) {
                    Log.e(TAG, "stream stopped", e)
                    onError(e.message ?: e.javaClass.simpleName)
                }
            } finally {
                running = false
                runCatching { onStopped() }
                // Cancelled transfers must be reaped before they are freed (Android: else the
                // next reader can be handed an already freed request and crash in libusbhost).
                val left = queue?.let { runCatching { it.close() }.getOrDefault(0) } ?: 0
                if (left > 0) Log.w(TAG, "$left USB requests not reaped")
            }
        }
    }
    companion object {
        private const val TAG = "AirspyDevice"

        const val VENDOR_ID = 0x1d50
        const val PRODUCT_ID = 0x60a1

        private const val REQ_IN = 0xC0     // device to host, vendor
        private const val REQ_OUT = 0x40    // host to device, vendor
        private const val CTRL_TIMEOUT_MS = 500

        private const val CMD_RECEIVER_MODE = 1
        private const val CMD_VERSION_STRING_READ = 10
        private const val CMD_BOARD_PARTID_SERIALNO_READ = 11
        private const val CMD_SET_SAMPLERATE = 12
        private const val CMD_SET_FREQ = 13
        private const val CMD_SET_LNA_GAIN = 14
        private const val CMD_SET_MIXER_GAIN = 15
        private const val CMD_SET_VGA_GAIN = 16
        private const val CMD_SET_LNA_AGC = 17
        private const val CMD_SET_MIXER_AGC = 18
        private const val CMD_GPIO_WRITE = 21
        private const val CMD_GET_SAMPLERATES = 25
        private const val CMD_SET_PACKING = 26
        /** Ask the firmware for packed 12-bit samples (falls back to 16-bit words when it refuses). */
        private const val PACKING = true

        // 32 x 64 KiB in flight: ~87 ms of data at 6 MSPS.
        private const val REQUEST_COUNT = 32
        private const val REQUEST_BYTES = 65536

        // Sweep: 8 x 16 KiB in flight, ~5 ms at 6 MSPS.
        private const val SWEEP_REQUEST_COUNT = 8
        private const val SWEEP_REQUEST_BYTES = 16384
        // Packed (3 bytes per IQ sample instead of 4): 12288 B = 1024 groups of 12 bytes, 24 USB packets;
        // 8 of them hold the same time as 8 x 16 KiB unpacked, at every sample rate.
        private const val SWEEP_REQUEST_BYTES_PACKED = 12288

        const val GAIN_STEPS = 22

        // Register combinations of the Airspy linearity / sensitivity gain
        // presets (index 0 = highest gain), as defined by the Airspy host library.
        private val LIN_VGA = intArrayOf(13, 12, 11, 11, 11, 11, 11, 10, 10, 10, 10, 10, 10, 10, 10, 10, 9, 8, 7, 6, 5, 4)
        private val LIN_MIXER = intArrayOf(12, 12, 11, 9, 8, 7, 6, 6, 5, 0, 0, 1, 0, 0, 2, 2, 1, 1, 1, 1, 0, 0)
        private val LIN_LNA = intArrayOf(14, 14, 14, 13, 12, 10, 9, 9, 8, 9, 8, 6, 5, 3, 1, 0, 0, 0, 0, 0, 0, 0)
        private val SENS_VGA = intArrayOf(13, 12, 11, 10, 9, 8, 7, 6, 5, 5, 5, 5, 5, 4, 4, 4, 4, 4, 4, 4, 4, 4)
        private val SENS_MIXER = intArrayOf(12, 12, 12, 12, 11, 10, 10, 9, 9, 8, 7, 4, 4, 4, 3, 2, 2, 1, 0, 0, 0, 0)
        private val SENS_LNA = intArrayOf(14, 14, 14, 14, 14, 14, 14, 14, 14, 13, 12, 12, 9, 9, 8, 7, 6, 5, 3, 2, 1, 0)

        /** Opens an Airspy on an already opened [port] (interface 0 claimed); closes the port on failure. */
        fun open(port: UsbPort): AirspyDevice = try {
            AirspyDevice(port)
        } catch (e: Exception) {
            runCatching { port.close() }
            throw e
        }
    }
}
