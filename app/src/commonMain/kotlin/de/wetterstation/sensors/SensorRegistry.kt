package de.wetterstation.sensors

import de.phoenixsdr.platform.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A time series of one metric of one sensor: parallel arrays, oldest first. */
class Series {
    var times = LongArray(64); private set
    var values = FloatArray(64); private set
    var size = 0; private set

    fun add(t: Long, v: Float) {
        if (size == times.size) {
            times = times.copyOf(size * 2)
            values = values.copyOf(size * 2)
        }
        times[size] = t; values[size] = v; size++
    }

    /** No points left in memory. */
    val isEmpty: Boolean get() = size == 0

    /** Drops points older than [t]. */
    fun trimBefore(t: Long) {
        var i = 0
        while (i < size && times[i] < t) i++
        if (i == 0) return
        System.arraycopy(times, i, times, 0, size - i)
        System.arraycopy(values, i, values, 0, size - i)
        size -= i
        // give memory back after a busy week (the arrays only grow while adding)
        if (times.size > 256 && size < times.size / 4) {
            times = times.copyOf(maxOf(64, size * 2))
            values = values.copyOf(maxOf(64, size * 2))
        }
    }

    fun since(t: Long): Pair<LongArray, FloatArray> {
        var i = 0
        while (i < size && times[i] < t) i++
        return times.copyOfRange(i, size) to values.copyOfRange(i, size)
    }

    /** Sum of the counter's increases since [t] (rain): resets (new batteries) count from zero. */
    fun increaseSince(t: Long): Double? {
        var i = 0
        while (i < size && times[i] < t) i++
        // the counter's value just before t is the base of the period
        var prev = if (i > 0) values[i - 1] else if (i < size) values[i] else return null
        var sum = 0.0
        while (i < size) {
            val v = values[i]
            sum += if (v >= prev) (v - prev).toDouble() else v.toDouble()
            prev = v
            i++
        }
        return sum
    }
}

/**
 * Collects the decoded readings: the sensor list, the raw message log of the Decoder page and
 * the history (memory: the last 8 days; disk: one CSV per month in history/, never deleted by the app).
 */
class SensorRegistry(private val dir: File) {
    private val _sensors = MutableStateFlow<List<Sensor>>(emptyList())
    val sensors: StateFlow<List<Sensor>> = _sensors.asStateFlow()

    private val _log = MutableStateFlow<List<Reading>>(emptyList())
    /** Newest first, at most [LOG_SIZE]. */
    val log: StateFlow<List<Reading>> = _log.asStateFlow()

    private val _changes = MutableStateFlow(0L)
    /** Counts every change of the history (charts redraw on it). */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    private val _messages = MutableStateFlow(0L)
    val messageCount: StateFlow<Long> = _messages.asStateFlow()

    private val map = LinkedHashMap<String, Sensor>()
    private val history = HashMap<String, HashMap<Metric, Series>>()
    private val pending = StringBuilder()
    private val lock = Any()
    private val fileLock = Any()

    init {
        dir.mkdirs()
        runCatching { load() }.onFailure { Log.w(TAG, "history load", it) }
    }

    /** One decoded message in. Repeats of the same packet (most sensors send 2-6) are counted once. */
    fun ingest(r: Reading, persist: Boolean = true, toLog: Boolean = true) {
        synchronized(lock) {
            if (toLog) _messages.value++
            val old = map[r.key]
            val repeat = old != null && r.timeMs - old.lastSeenMs < REPEAT_MS && old.values == r.values
            if (toLog) _log.value = (listOf(r) + _log.value).take(LOG_SIZE)
            // one transmission sends its packet 2-3 times: a repeat improves the transmission's sample
            val sample = if (r.rssiDb != null && r.snrDb != null) SignalSample(r.timeMs, r.rssiDb, r.snrDb, r.noiseDb) else null
            val oldSignal = old?.signal ?: emptyList()
            val sameTx = oldSignal.isNotEmpty() && r.timeMs - oldSignal.last().timeMs < REPEAT_MS
            val signal = when {
                sample == null -> oldSignal
                sameTx -> if (sample.snrDb > oldSignal.last().snrDb) oldSignal.dropLast(1) + sample.copy(timeMs = oldSignal.last().timeMs) else oldSignal
                else -> (oldSignal + sample).takeLast(SignalSample.KEEP)
            }
            if (repeat) {
                map[r.key] = old!!.copy(lastSeenMs = r.timeMs, signal = signal)
                if (signal !== oldSignal) _changes.value++
            } else {
                val h = history.getOrPut(r.key) { HashMap() }
                r.values.forEach { (m, v) ->
                    h.getOrPut(m) { Series() }.add(r.timeMs, v.toFloat())
                    if (persist) pending.append(r.timeMs).append(';').append(r.key).append(';').append(m.name).append(';').append(v).append('\n')
                }
                map[r.key] = Sensor(
                    key = r.key, model = r.model, id = r.id, channel = r.channel, group = r.group, freqHz = r.freqHz,
                    firstSeenMs = old?.firstSeenMs ?: r.timeMs, lastSeenMs = r.timeMs, count = (old?.count ?: 0) + 1,
                    values = (old?.values ?: emptyMap()) + r.values, batteryOk = r.batteryOk ?: old?.batteryOk, signal = signal,
                ).withRain(h[Metric.RAIN])
                _changes.value++
            }
            _sensors.value = map.values.toList()
        }
    }

    private fun Sensor.withRain(rain: Series?): Sensor {
        if (rain == null) return this
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return copy(rainTodayMm = rain.increaseSince(midnight), rain24hMm = rain.increaseSince(System.currentTimeMillis() - DAY))
    }

    fun series(key: String, metric: Metric, sinceMs: Long): Pair<LongArray, FloatArray> =
        synchronized(lock) { history[key]?.get(metric)?.since(sinceMs) } ?: (LongArray(0) to FloatArray(0))

    /** Removes a sensor from the list (its history stays on disk). */
    fun forget(key: String) = synchronized(lock) {
        map.remove(key); history.remove(key)
        _sensors.value = map.values.toList()
        _changes.value++
    }

    fun clearLog() = synchronized(lock) { _log.value = emptyList() }

    /**
     * Writes what came in since the last call; trims the memory history. Sensors not received for 8 days
     * leave the list (as after a restart): running for weeks, the list does not keep growing.
     */
    fun flush() {
        val text = synchronized(lock) {
            val cut = System.currentTimeMillis() - KEEP_MS
            history.values.forEach { m -> m.values.forEach { it.trimBefore(cut) } }
            history.values.forEach { m -> m.values.removeAll { it.isEmpty } }
            history.values.removeAll { it.isEmpty() }
            if (map.values.removeAll { it.lastSeenMs < cut }) {
                _sensors.value = map.values.toList()
                _changes.value++
            }
            if (pending.isEmpty()) return
            pending.toString().also { pending.setLength(0) }
        }
        // one writer at a time (the 30 s tick, Stop and the app end may flush together)
        synchronized(fileLock) {
            runCatching { monthFile(System.currentTimeMillis()).appendText(text) }.onFailure { Log.w(TAG, "history write", it) }
        }
    }

    private fun monthFile(ms: Long) = File(dir, MONTH.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())) + ".csv")

    /** The last 8 days from this and the previous month's file; sensors seen then come back with their last values. */
    private fun load() {
        val now = System.currentTimeMillis()
        val since = now - KEEP_MS
        val files = listOf(monthFile(now - 31L * DAY), monthFile(now)).distinct().filter { it.isFile }
        for (f in files) f.forEachLine { line ->
            val p = line.split(';')
            if (p.size < 4) return@forEachLine
            val t = p[0].toLongOrNull() ?: return@forEachLine
            if (t < since) return@forEachLine
            val m = runCatching { Metric.valueOf(p[2]) }.getOrNull() ?: return@forEachLine
            val v = p[3].toDoubleOrNull() ?: return@forEachLine
            val key = p[1]
            history.getOrPut(key) { HashMap() }.getOrPut(m) { Series() }.add(t, v.toFloat())
            val k = key.split('|')
            val old = map[key]
            map[key] = Sensor(
                key, k.getOrElse(0) { key }, k.getOrElse(1) { "-" }, k.getOrElse(2) { "-" }, old?.group ?: SensorGroup.THERMO, 0,
                old?.firstSeenMs ?: t, maxOf(t, old?.lastSeenMs ?: 0), old?.count ?: 0, (old?.values ?: emptyMap()) + (m to v), old?.batteryOk,
            )
        }
        // the group from the stored metrics (as Reading.parse classifies)
        map.replaceAll { key, s ->
            val ms = s.values.keys
            val wind = Metric.WIND in ms || Metric.GUST in ms || Metric.WIND_DIR in ms
            val rain = Metric.RAIN in ms
            val g = when {
                Metric.LIGHTNING_DIST in ms || Metric.STRIKES in ms -> SensorGroup.LIGHTNING
                wind && (rain || Metric.TEMP in ms) -> SensorGroup.WEATHER
                wind -> SensorGroup.WIND
                rain && Metric.TEMP in ms -> SensorGroup.WEATHER
                rain -> SensorGroup.RAIN
                Metric.MOISTURE in ms -> SensorGroup.SOIL
                Metric.TEMP2 in ms -> SensorGroup.POOL
                else -> SensorGroup.THERMO
            }
            s.copy(group = g).withRain(history[key]?.get(Metric.RAIN))
        }
        _sensors.value = map.values.toList()
        Log.i(TAG, "history: ${map.size} sensors from ${files.size} files")
    }

    companion object {
        private const val TAG = "SensorRegistry"
        const val DAY = 86_400_000L
        private const val KEEP_MS = 8 * DAY
        private const val REPEAT_MS = 4_000L
        private const val LOG_SIZE = 1000
        private val MONTH = DateTimeFormatter.ofPattern("yyyy-MM")
    }
}
