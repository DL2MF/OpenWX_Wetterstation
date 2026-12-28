package de.wetterstation.sensors

import kotlin.math.abs

/**
 * Plausibility check of the values the dashboard charts draw: values outside the range of outdoor
 * weather (a sauna, oven or BBQ probe, a decoding error) and single spikes stay out of the charts.
 * The tiles and the Decoder still show what the sensor sent.
 */
object Plausible {
    /** All current values of a sensor in their plausible range (a sensor sending 128 °C or 110 % is not shown on the dashboard). */
    fun current(values: Map<Metric, Double>): Boolean = values.all { (m, v) -> range(m)?.let { r -> !v.isNaN() && v.toFloat() in r } ?: true }

    /** Range of plausible weather values (°C, %, m/s, hPa); null = no check. */
    fun range(m: Metric): ClosedFloatingPointRange<Float>? = when (m) {
        Metric.TEMP -> -45f..55f
        Metric.HUM -> 1f..100f
        Metric.WIND -> 0f..60f
        Metric.GUST -> 0f..80f
        Metric.PRESSURE -> 850f..1090f
        else -> null
    }

    /** Largest plausible step between two neighbouring values; a value further off both neighbours is a spike. */
    private fun jump(m: Metric): Float? = when (m) {
        Metric.TEMP -> 8f
        Metric.HUM -> 30f
        Metric.PRESSURE -> 10f
        else -> null
    }

    /** The series without implausible values and spikes. */
    fun clean(t: LongArray, v: FloatArray, m: Metric): Pair<LongArray, FloatArray> {
        val r = range(m) ?: return t to v
        val inRange = v.indices.filter { !v[it].isNaN() && v[it] in r }
        val j = jump(m)
        val keep = if (j == null || inRange.size < 3) inRange else inRange.filterIndexed { k, i ->
            val prev = inRange.getOrNull(k - 1)?.let { v[it] }
            val next = inRange.getOrNull(k + 1)?.let { v[it] }
            val offPrev = prev != null && abs(v[i] - prev) > j
            val offNext = next != null && abs(v[i] - next) > j
            when {
                prev != null && next != null -> !(offPrev && offNext && abs(prev - next) <= j)
                next == null -> !(offPrev && inRange.getOrNull(k - 2)?.let { abs(v[it] - prev!!) <= j } == true)
                else -> !(offNext && inRange.getOrNull(k + 2)?.let { abs(v[it] - next!!) <= j } == true)
            }
        }
        if (keep.size == v.size) return t to v
        return LongArray(keep.size) { t[keep[it]] } to FloatArray(keep.size) { v[keep[it]] }
    }
}
