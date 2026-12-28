package de.wetterstation.engine

import de.wetterstation.sensors.Reading
import kotlinx.coroutines.delay
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Settings > Data > Demo sensors: synthetic rtl_433 messages (models named "Demo-...") with a day
 * cycle, so the dashboard can be tried without a receiver. Not written to the history files.
 */
internal object DemoSensors {
    private val rnd = Random(433)
    private var rain = 12.4

    suspend fun run(engine: WeatherEngine) {
        var wasOn = false
        var tick = 0L
        while (true) {
            val on = engine.demoOn
            if (on && !wasOn) backfill(engine)
            wasOn = on
            if (on) {
                val now = System.currentTimeMillis()
                when ((tick++ % 4).toInt()) {
                    0 -> engine.inject(station(now))
                    1 -> engine.inject(thermo(now, "Demo-TFA-303221", "1", "21", 21.5, 46.0, 433_920_000))
                    2 -> engine.inject(thermo(now, "Demo-Nexus-TH", "2", "135", 18.2, 58.0, 433_920_000))
                    else -> engine.inject(thermo(now, "Demo-Bresser-3CH", "3", "7", 4.0, 82.0, 868_300_000, outdoor = true))
                }
            }
            delay(if (on) 4_000 else 1_000)
        }
    }

    /** 24 hours of history, one point per 5 minutes, so the charts are not empty. */
    private fun backfill(engine: WeatherEngine) {
        val now = System.currentTimeMillis()
        rain = 10.0
        var t = now - 86_400_000L
        while (t < now - 60_000) {
            engine.inject(station(t))
            engine.inject(thermo(t, "Demo-TFA-303221", "1", "21", 21.5, 46.0, 433_920_000))
            engine.inject(thermo(t, "Demo-Nexus-TH", "2", "135", 18.2, 58.0, 433_920_000))
            engine.inject(thermo(t, "Demo-Bresser-3CH", "3", "7", 4.0, 82.0, 868_300_000, outdoor = true))
            t += 300_000L
        }
    }

    /** 0 at 3 am, 1 at 3 pm. */
    private fun day(t: Long): Double {
        val h = ((t / 3_600_000.0) + 1) % 24          // CET-ish local hour
        return 0.5 - 0.5 * cos((h - 3) / 24 * 2 * PI)
    }

    private fun station(t: Long): Reading {
        val d = day(t)
        val temp = 2.0 + 9.0 * d + rnd.nextDouble(-0.2, 0.2)
        val hum = 92 - 35 * d + rnd.nextDouble(-1.0, 1.0)
        val wind = max(0.0, 2.5 + 3.0 * d + 1.5 * sin(t / 900_000.0) + rnd.nextDouble(-0.6, 0.6))
        val gust = wind * rnd.nextDouble(1.3, 1.8)
        val dir = (225 + 40 * sin(t / 3_000_000.0) + rnd.nextDouble(-15.0, 15.0) + 360) % 360
        if (rnd.nextDouble() < 0.08) rain += 0.4
        val o = JSONObject()
            .put("model", "Demo-Bresser-6in1").put("id", 1_234_567).put("channel", 0).put("battery_ok", 1)
            .put("temperature_C", r1(temp)).put("humidity", hum.toInt())
            .put("wind_max_m_s", r1(gust)).put("wind_avg_m_s", r1(wind)).put("wind_dir_deg", dir.toInt())
            .put("rain_mm", r1(rain)).put("uv", r1(max(0.0, 3.2 * d - 0.6))).put("mic", "CRC")
        signal(o, 22.0)
        return Reading.parse(o.toString(), t, 868_300_000)!!
    }

    private fun thermo(t: Long, model: String, ch: String, id: String, base: Double, hum: Double, f: Long, outdoor: Boolean = false): Reading {
        val d = day(t)
        val temp = base + (if (outdoor) 7.0 else 1.2) * d + rnd.nextDouble(-0.1, 0.1)
        val o = JSONObject().put("model", model).put("id", id.toInt()).put("channel", ch.toInt()).put("battery_ok", if (ch == "2") 0 else 1)
            .put("temperature_C", r1(temp)).put("humidity", (hum - (if (outdoor) 25 else 4) * d).toInt())
        signal(o, if (outdoor) 13.0 else 27.0)
        return Reading.parse(o.toString(), t, f)!!
    }

    private fun r1(v: Double) = Math.round(v * 10) / 10.0

    /** Signal of the package as the native core reports it (rssi / snr / noise, dB). */
    private fun signal(o: JSONObject, snr: Double) {
        val noise = -32.0 + rnd.nextDouble(-0.8, 0.8)
        val v = snr + rnd.nextDouble(-4.0, 4.0)
        o.put("rssi", r1(noise + v)).put("snr", r1(v)).put("noise", r1(noise))
    }
}
