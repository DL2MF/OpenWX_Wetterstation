package de.wetterstation.ui

import de.wetterstation.data.PressureUnit
import de.wetterstation.data.RainUnit
import de.wetterstation.data.TempUnit
import de.wetterstation.data.WindUnit
import de.wetterstation.data.WxSettings
import de.wetterstation.sensors.Metric
import java.util.Locale

/** Values in the units chosen in Settings > Units. */
class Units(private val s: WxSettings) {
    fun temp(c: Double): Double = if (s.tempUnit == TempUnit.F) c * 1.8 + 32 else c
    fun wind(ms: Double): Double = when (s.windUnit) {
        WindUnit.KMH -> ms * 3.6
        WindUnit.MS -> ms
        WindUnit.MPH -> ms / 0.44704
        WindUnit.KN -> ms * 1.943844
    }
    fun pressure(hpa: Double): Double = when (s.pressureUnit) {
        PressureUnit.HPA -> hpa
        PressureUnit.INHG -> hpa * 0.02953
        PressureUnit.MMHG -> hpa * 0.750062
    }
    fun rain(mm: Double): Double = if (s.rainUnit == RainUnit.IN) mm / 25.4 else mm

    val tempUnit get() = s.tempUnit.label
    val windUnit get() = s.windUnit.label
    val pressureUnit get() = s.pressureUnit.label
    val rainUnit get() = s.rainUnit.label

    /** A metric in the display unit. */
    fun convert(m: Metric, v: Double): Double = when (m) {
        Metric.TEMP, Metric.TEMP2 -> temp(v)
        Metric.WIND, Metric.GUST -> wind(v)
        Metric.PRESSURE -> pressure(v)
        Metric.RAIN -> rain(v)
        Metric.RAIN_RATE -> rain(v)
        else -> v
    }

    fun unit(m: Metric): String = when (m) {
        Metric.TEMP, Metric.TEMP2 -> tempUnit
        Metric.WIND, Metric.GUST -> windUnit
        Metric.PRESSURE -> pressureUnit
        Metric.RAIN -> rainUnit
        Metric.RAIN_RATE -> "$rainUnit/h"
        else -> m.baseUnit
    }

    fun decimals(m: Metric): Int = when (m) {
        Metric.HUM, Metric.WIND_DIR, Metric.LUX, Metric.MOISTURE, Metric.STRIKES, Metric.LIGHTNING_DIST -> 0
        Metric.PRESSURE -> if (s.pressureUnit == PressureUnit.INHG) 2 else 1
        Metric.RAIN, Metric.RAIN_RATE -> if (s.rainUnit == RainUnit.IN) 2 else 1
        else -> 1
    }

    fun show(m: Metric, v: Double): String = num(convert(m, v), decimals(m))
}

fun num(v: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", v).let { if (it.startsWith("-") && it.trim('-', '0', '.').isEmpty()) it.drop(1) else it }

/** "12 s ago", "5 min ago", "3 h ago". */
fun ago(ms: Long, now: Long = System.currentTimeMillis()): String {
    val s = ((now - ms) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "$s s ago"
        s < 3600 -> "${s / 60} min ago"
        s < 86_400 -> "${s / 3600} h ago"
        else -> "${s / 86_400} d ago"
    }
}

fun mhz(hz: Long, decimals: Int = 3): String = String.format(Locale.US, "%.${decimals}f MHz", hz / 1e6)
