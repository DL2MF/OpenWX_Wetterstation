package de.wetterstation.engine

import de.phoenixsdr.dsp.NativeDsp
import de.phoenixsdr.platform.Log
import de.phoenixsdr.platform.Platform
import de.phoenixsdr.platform.UsbDev
import de.phoenixsdr.platform.UsbHub
import de.phoenixsdr.platform.UsbKind
import de.phoenixsdr.sdr.GainSettings
import de.phoenixsdr.sdr.SdrSource
import de.phoenixsdr.sdr.StreamListener
import de.phoenixsdr.sdr.SweepListener
import de.phoenixsdr.sdr.SweepPlan
import de.wetterstation.data.DeviceType
import de.wetterstation.data.SettingsStore
import de.wetterstation.data.WxSettings
import de.wetterstation.sensors.Reading
import de.wetterstation.sensors.SensorRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors

internal fun fmt(v: Double, decimals: Int): String = String.format(java.util.Locale.US, "%.${decimals}f", v)

enum class RxMode { RECEIVE, SWEEP }

/** One ISM band the receiver listens on. */
data class Band(val name: String, val freqHz: Long)

data class EngineState(
    val running: Boolean = false,
    val mode: RxMode = RxMode.RECEIVE,
    val deviceName: String? = null,
    val deviceDetails: String = "",
    val deviceReady: Boolean = false,
    val sampleRate: Int = 0,
    val status: String = "No receiver",
    val error: String? = null,
    /** Band the decoder listens on now (null: not decoding). */
    val band: Band? = null,
    /** Elapsed-ms when the receiver switches to the other band (0: no switching). */
    val nextBandAtMs: Long = 0,
    /** rtl_433 protocol decoders loaded in the native core. */
    val decoders: Int = 0,
)

/** Sweep result for the Sweep page: band power, max hold and the signals above the threshold. */
class SweepData(
    val startHz: Long, val stopHz: Long, val power: FloatArray, val maxHold: FloatArray,
    val noiseDb: Float, val sweeps: Long, val signals: List<SweepSignal>,
)

data class SweepSignal(val peakHz: Double, val peakDb: Float, val snrDb: Float, val bandwidthHz: Double)

/**
 * The receiver side of Wetterstation: opens the RTL-SDR / Airspy (PhoenixSDR drivers), runs
 * rtl_433 in the native core on 433 / 868 MHz (switching between them when both are on),
 * feeds the decoded messages to the [SensorRegistry], and runs the spectrum sweep.
 */
class WeatherEngine(val platform: Platform, val settings: SettingsStore) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "wx-engine").apply { isDaemon = true } }
    private val scope = CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher())
    private val background = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    private val dsp = NativeDsp()
    private val usb: UsbHub = platform.usb
    private val s: WxSettings get() = settings.value

    val registry = SensorRegistry(File(platform.filesDir, "history"))

    /** The sensors for the screens: at most one update per second (a busy band brings several packets a second). */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    val sensorsUi: StateFlow<List<de.wetterstation.sensors.Sensor>> by lazy {
        registry.sensors.sample(1000).stateIn(background, SharingStarted.Eagerly, registry.sensors.value)
    }

    /** Web WX: Open-Meteo weather, the backup when no sensor is in range. */
    val web = WebWeather(settings)

    /** Settings > Location: stored locations, the current one, the location tags of the sensors. */
    val locations = Locations(settings, registry)

    /** Wall clock until which the dashboard's "No sensor in range" banner stays closed (memory only: back at the next start). */
    val backupBannerClosedUntil = MutableStateFlow(0L)
    fun closeBackupBanner() { backupBannerClosedUntil.value = System.currentTimeMillis() + 4 * 3_600_000L }

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val _sweep = MutableStateFlow<SweepData?>(null)
    val sweep: StateFlow<SweepData?> = _sweep.asStateFlow()

    /** Written on the engine thread, read by the message poll on another thread. */
    @Volatile private var source: SdrSource? = null
    private var sourceDev: UsbDev? = null
    private var pendingPermission: UsbDev? = null
    private var hopJob: Job? = null
    private var lastMessageId = 0L
    private var bandIndex = 0
    private var maxHold: FloatArray? = null
    private var sweepRange = 0L..0L

    private val liveListener = object : StreamListener {
        override fun onFrame() {}
        override fun onError(message: String) = streamFailed(message)
    }

    private val sweepListener = object : SweepListener {
        override fun onHop(hop: Int, sweepDone: Boolean) {
            if (sweepDone) scope.launch { sweepFinished() }
        }
        override fun onError(message: String) = streamFailed(message)
    }

    private val usbListener = object : UsbHub.Listener {
        override fun onAttached() = refreshDevices()
        override fun onDetached(kind: UsbKind?, id: String?) {
            scope.launch {
                val mine = sourceDev ?: return@launch
                val gone = if (id != null) id == mine.id else usb.list().none { it.id == mine.id }
                if (!gone) return@launch
                val was = _state.value.deviceName ?: "Receiver"
                val wasRunning = _state.value.running
                closeSource()
                _state.update { it.copy(running = wasRunning && s.demo, deviceReady = false, deviceName = null, status = "$was disconnected", band = null) }
            }
        }
    }

    // --- bands ---------------------------------------------------------------------------

    /** The bands switched on in Settings, in order. */
    fun bands(st: WxSettings = s): List<Band> = buildList {
        if (st.band433) add(Band("433 MHz", st.freq433))
        if (st.band868) add(Band("868 MHz", st.freq868))
    }

    // --- device handling -----------------------------------------------------------------

    fun refreshDevices() {
        scope.launch { refreshNow() }
    }

    private fun refreshNow() {
        if (source != null) return
        val want = when (s.deviceType) {
            DeviceType.RTLSDR -> setOf(UsbKind.RTLSDR)
            DeviceType.AIRSPY_R2, DeviceType.AIRSPY_MINI -> setOf(UsbKind.AIRSPY)
            DeviceType.AUTO -> setOf(UsbKind.AIRSPY, UsbKind.RTLSDR)
        }
        val list = runCatching { usb.list() }.getOrDefault(emptyList()).filter { it.kind in want }.sortedBy { it.kind.ordinal }
        if (list.isEmpty()) {
            _state.update { it.copy(deviceReady = false, deviceName = null, status = if (s.demo) "Demo sensors (no receiver)" else "No receiver: plug in an RTL-SDR or Airspy") }
            return
        }
        // Airspy first (better front end), then RTL-SDR; a busy one (other program, no WinUSB) is skipped
        list.firstOrNull { usb.hasAccess(it) }?.let { openDevice(it); return }
        val dev = list.first()
        if (pendingPermission == null) {
            pendingPermission = dev
            _state.update { it.copy(status = "Waiting for USB permission (${dev.label})") }
            // the answer comes on the system's thread: handled on the engine thread like all device state
            usb.requestAccess(dev) { ok ->
                scope.launch {
                    pendingPermission = null
                    if (ok) openDevice(dev)
                    else _state.update { it.copy(status = "${dev.label}: no access (Windows: WinUSB driver via Zadig, or the receiver is used by another program)") }
                }
            }
        }
    }

    private fun openDevice(dev: UsbDev) {
        if (source != null) return
        try {
            attach(usb.openSdr(dev), dev)
        } catch (e: Exception) {
            Log.e(TAG, "open failed", e)
            _state.update { it.copy(deviceReady = false, error = e.message, status = e.message ?: "Receiver could not be opened") }
        }
    }

    private fun attach(src: SdrSource, dev: UsbDev) {
        source = src
        sourceDev = dev
        val rate = if (s.sampleRate in src.sampleRates) s.sampleRate else defaultRate(src)
        src.setSampleRate(rate)
        applyGainNow(src)
        if (src.hasBiasTee) src.setBiasTee(s.biasTee)
        _state.update {
            it.copy(deviceName = src.name, deviceDetails = src.details, deviceReady = true, sampleRate = rate, error = null, status = "${src.name} ready")
        }
        Log.i(TAG, "attached ${src.name} (${src.details}) at $rate S/s")
        if (pendingStart != null || (s.autoStart && !_state.value.running)) {
            val m = pendingStart ?: RxMode.RECEIVE
            pendingStart = null
            startNow(m)
        }
    }

    /** The lowest rate of at least 1 MS/s: rtl_433 needs 250 kS/s after decimation, less data is less CPU. */
    private fun defaultRate(src: SdrSource): Int =
        src.sampleRates.filter { it >= 1_000_000 }.minOrNull() ?: src.sampleRates.last()

    private fun closeSource() {
        hopJob?.cancel()
        hopJob = null
        dsp.setIsm(false, 0.0, 0.0)
        runCatching { source?.stop() }
        runCatching { source?.close() }
        source = null
        sourceDev = null
    }

    private fun streamFailed(message: String) {
        scope.launch {
            Log.w(TAG, "stream failed: $message")
            closeSource()
            _state.update { it.copy(running = false, deviceReady = false, deviceName = null, error = message, status = "Stopped: $message", band = null) }
            // a dongle that hiccuped: try again in a moment
            delay(2000)
            refreshNow()
        }
    }

    private fun applyGainNow(src: SdrSource) {
        val g = if (src.usbKind == UsbKind.RTLSDR) GainSettings(lna = s.gain.lna, lnaAgc = s.rtlAgc) else s.gain
        src.applyGain(g)
    }

    // --- receiving ------------------------------------------------------------------------

    private var pendingStart: RxMode? = null

    fun setRunning(run: Boolean, mode: RxMode = _state.value.mode) = scope.launch {
        if (!run) stopNow() else startNow(mode)
    }

    private fun startNow(mode: RxMode) {
        val src = source
        if (src == null) {
            pendingStart = mode
            _state.update { it.copy(running = s.demo, mode = mode, status = if (s.demo) "Demo sensors (no receiver)" else it.status) }
            refreshNow()
            return
        }
        src.stop()
        hopJob?.cancel()
        dsp.setIsm(false, 0.0, 0.0)
        val rate = _state.value.sampleRate
        when (mode) {
            RxMode.RECEIVE -> {
                val bands = bands()
                if (bands.isEmpty()) {
                    _state.update { it.copy(running = false, status = "No band switched on (Settings > Bands)") }
                    return
                }
                dsp.configure(rate.toDouble(), 1024, 4, 10.0, 1)
                bandIndex = bandIndex.coerceIn(0, bands.size - 1)
                tuneBand(src, bands[bandIndex])
                src.start(dsp, liveListener)
                _state.update { it.copy(running = true, mode = mode, error = null, decoders = dsp.ismDevices) }
                if (bands.size > 1) hopJob = scope.launch {
                    while (true) {
                        val dwell = s.dwellSec.coerceIn(10, 600) * 1000L
                        _state.update { it.copy(nextBandAtMs = platform.elapsedMs() + dwell) }
                        delay(dwell)
                        val b = bands()
                        if (b.size < 2) break
                        bandIndex = (bandIndex + 1) % b.size
                        source?.let { tuneBand(it, b[bandIndex]) }
                    }
                    _state.update { it.copy(nextBandAtMs = 0) }
                } else _state.update { it.copy(nextBandAtMs = 0) }
            }
            RxMode.SWEEP -> {
                val st = s
                val start = minOf(st.sweepStartHz, st.sweepStopHz - 1_000_000)
                val stop = maxOf(st.sweepStopHz, start + 1_000_000)
                val fft = 2048
                val hops = dsp.sweepConfigure(start.toDouble(), stop.toDouble(), rate.toDouble(), fft, 8, 0.8, 1)
                val centers = DoubleArray(hops) { dsp.sweepHopCenter(it) }
                maxHold = null
                sweepRange = start..stop
                src.startSweep(dsp, SweepPlan(centers, rate, fft * 8, 15.0), sweepListener)
                _state.update { it.copy(running = true, mode = mode, error = null, band = null, nextBandAtMs = 0, status = "Sweeping ${fmt(start / 1e6, 1)}-${fmt(stop / 1e6, 1)} MHz ($hops hops)") }
            }
        }
    }

    /** Centres the receiver a little beside the sensor frequency (no DC spike on it) and starts rtl_433 there. */
    private fun tuneBand(src: SdrSource, band: Band) {
        val rate = _state.value.sampleRate
        val offset = (rate * 0.2).toLong().coerceAtMost(300_000)
        val center = band.freqHz + offset
        src.setFrequency(center)
        val ok = dsp.setIsm(true, center.toDouble(), band.freqHz.toDouble())
        _state.update { it.copy(band = if (ok) band else null, status = if (ok) "Decoding ${band.name} (${fmt(band.freqHz / 1e6, 3)} MHz)" else "rtl_433 did not start") }
        Log.i(TAG, "band ${band.name}: centre $center, rtl_433 ${if (ok) "on" else "failed"}")
    }

    private fun stopNow() {
        hopJob?.cancel()
        hopJob = null
        dsp.setIsm(false, 0.0, 0.0)
        source?.stop()
        pendingStart = null
        _state.update { it.copy(running = false, band = null, nextBandAtMs = 0, status = if (it.deviceReady) "Stopped" else it.status) }
        registry.flush()
    }

    /** Settings that touch the running receiver (gain, bias-tee, bands, rate, device type). */
    fun applySettings(old: WxSettings, new: WxSettings) = scope.launch {
        val src = source
        if (new.deviceType != old.deviceType || new.sampleRate != old.sampleRate) {
            val was = _state.value.running
            val mode = _state.value.mode
            closeSource()
            _state.update { it.copy(deviceReady = false, deviceName = null, running = false) }
            if (was) pendingStart = mode
            refreshNow()
            return@launch
        }
        if (src != null) {
            if (new.gain != old.gain || new.rtlAgc != old.rtlAgc) applyGainNow(src)
            if (new.biasTee != old.biasTee && src.hasBiasTee) src.setBiasTee(new.biasTee)
        }
        val bandsChanged = bands(new) != bands(old) || new.dwellSec != old.dwellSec
        val sweepChanged = new.sweepStartHz != old.sweepStartHz || new.sweepStopHz != old.sweepStopHz
        val st = _state.value
        if (st.running && ((st.mode == RxMode.RECEIVE && bandsChanged) || (st.mode == RxMode.SWEEP && sweepChanged))) startNow(st.mode)
    }

    /** Decode on one band only, e.g. from a sweep peak: that band's frequency becomes [hz]. */
    fun decodeAt(hz: Long) {
        settings.update { if (hz < 600_000_000L) it.copy(band433 = true, freq433 = hz) else it.copy(band868 = true, freq868 = hz) }
        scope.launch {
            bandIndex = bands().indexOfFirst { kotlin.math.abs(it.freqHz - hz) < 1000 }.coerceAtLeast(0)
            startNow(RxMode.RECEIVE)
        }
    }

    // --- sweep -----------------------------------------------------------------------------

    private fun sweepFinished() {
        val st = _state.value
        if (!st.running || st.mode != RxMode.SWEEP) return
        val cols = 1200
        val p = FloatArray(cols)
        val n = dsp.sweepRead(p, sweepRange.first.toDouble(), sweepRange.last.toDouble())
        val mh = maxHold?.takeIf { it.size == cols } ?: FloatArray(cols) { -200f }
        // max hold falls back slowly (0.15 dB per sweep): bursts of the sensors stay visible for a while
        for (i in 0 until cols) mh[i] = maxOf(p[i], mh[i] - 0.15f)
        maxHold = mh
        val stats = dsp.sweepStats()
        val raw = dsp.sweepSignals(s.sweepThresholdDb.toFloat(), 25_000.0)
        val sig = List(raw.size / 5) { i -> SweepSignal(raw[i * 5 + 2], raw[i * 5 + 3].toFloat(), raw[i * 5 + 4].toFloat(), raw[i * 5 + 1] - raw[i * 5]) }
        _sweep.value = SweepData(sweepRange.first, sweepRange.last, p, mh.copyOf(), stats[2].toFloat(), n, sig)
    }

    fun clearMaxHold() = scope.launch { maxHold = null }

    // --- decoded messages --------------------------------------------------------------------

    private fun pollMessages() {
        val json = dsp.messagesJson(lastMessageId)
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return
        val band = _state.value.band
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            lastMessageId = maxOf(lastMessageId, o.getLong("id"))
            if (o.optString("type") != "ISM") continue
            val r = Reading.parse(o.getString("text"), System.currentTimeMillis(), band?.freqHz ?: 0L) ?: continue
            registry.ingest(r)
        }
    }

    init {
        usb.watch(usbListener)
        refreshDevices()
        if (s.autoStart || s.demo) setRunning(true, RxMode.RECEIVE)
        background.launch {
            var lastFlush = platform.elapsedMs()
            var keep = false
            while (true) {
                runCatching {
                    if (source != null) pollMessages()
                    val now = platform.elapsedMs()
                    if (now - lastFlush > 30_000) { registry.flush(); lastFlush = now }
                    val want = _state.value.running
                    if (want != keep) { keep = want; platform.keepRunning(want) }
                }.onFailure { Log.w(TAG, "tick", it) }
                delay(300)
            }
        }
        // demo sensors: synthetic rtl_433 messages, for trying the app without a receiver
        background.launch { DemoSensors.run(this@WeatherEngine) }
        // receiver settings follow the Settings page
        background.launch {
            var old = s
            settings.state.collect { n -> if (n != old) { applySettings(old, n); old = n } }
        }
    }

    /** Engine end (Windows: window closed). */
    fun shutdown() {
        // waits (at most 3 s) until the receiver is stopped and released, then writes history and settings
        runCatching { kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(3000) { scope.launch { stopNow(); closeSource() }.join() } } }
        registry.flush()
        settings.saveNow()
    }

    internal fun inject(r: Reading) = registry.ingest(r, persist = false, toLog = r.timeMs > System.currentTimeMillis() - 10_000)
    internal val demoOn: Boolean get() = s.demo

    companion object {
        private const val TAG = "WeatherEngine"
    }
}
