package de.phoenixsdr.sdr

import de.phoenixsdr.dsp.NativeDsp

/**
 * Synthetic signals generated in the native core, paced to real time: lets
 * the whole app run without an SDR attached (and on the emulator).
 */
class DemoSource : SdrSource {
    override val name = "Demo signals"
    override val details = "Synthetic band activity, no hardware"
    override val sampleRates = listOf(6_000_000, 3_000_000, 2_400_000)
    override val minHz = 24_000_000L
    override val maxHz = 1_800_000_000L
    override val hasBiasTee = false

    @Volatile private var centerHz = 145_000_000L
    @Volatile private var rate = 6_000_000
    @Volatile private var thread: Thread? = null
    @Volatile private var running = false

    override fun setFrequency(hz: Long): Boolean {
        centerHz = hz.coerceIn(minHz, maxHz)
        return true
    }

    override fun setSampleRate(rate: Int): Boolean {
        if (rate !in sampleRates) return false
        this.rate = rate
        return true
    }

    override fun applyGain(gain: GainSettings) = true
    override fun setBiasTee(on: Boolean) = false

    override fun start(dsp: NativeDsp, listener: StreamListener) {
        stop()
        running = true
        thread = Thread({
            val chunk = rate / 100                  // 10 ms blocks
            val t0 = System.nanoTime()
            var produced = 0L
            try {
                while (running) {
                    if (dsp.pushDemo(chunk, centerHz.toDouble())) listener.onFrame()
                    produced += chunk
                    val due = t0 + produced * 1_000_000_000L / rate
                    val wait = due - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000L, (wait % 1_000_000L).toInt())
                    else if (wait < -500_000_000L) produced = (System.nanoTime() - t0) * rate / 1_000_000_000L // fell behind: skip
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                listener.onError(e.message ?: "demo source failed")
            }
        }, "demo-rx").also { it.start() }
    }

    override fun startSweep(dsp: NativeDsp, plan: SweepPlan, listener: SweepListener) {
        stop()
        running = true
        thread = Thread({
            try {
                var hop = 0
                // Paced like a real sweep: settle time plus the collected samples.
                val hopNanos = ((plan.settleMs / 1000.0 + plan.samplesPerHop.toDouble() / plan.sampleRate) * 1e9).toLong()
                var due = System.nanoTime()
                while (running) {
                    dsp.sweepBegin(hop)
                    var done = false
                    while (!done && running) done = dsp.sweepPushDemo(plan.samplesPerHop)
                    val last = hop == plan.centers.size - 1
                    listener.onHop(hop, last)
                    hop = if (last) 0 else hop + 1
                    due += hopNanos
                    val wait = due - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000L, (wait % 1_000_000L).toInt())
                    else if (wait < -200_000_000L) due = System.nanoTime()
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                listener.onError(e.message ?: "demo sweep failed")
            }
        }, "demo-sweep").also { it.start() }
    }

    override fun stop() {
        running = false
        thread?.let {
            it.interrupt()
            it.join(1000)
        }
        thread = null
    }

    override fun close() = stop()
}
