package de.wetterstation.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import de.wetterstation.ui.theme.LocalWx
import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** One line of a chart: times (epoch ms), values in display units. */
class ChartLine(val times: LongArray, val values: FloatArray, val color: Color, val label: String = "")

/**
 * Time chart of the last [spanMs] (24 h): smoothed line with a soft fill under the first line,
 * hour grid with labels, value grid on the left.
 */
@Composable
fun TimeChart(lines: List<ChartLine>, spanMs: Long, modifier: Modifier, decimals: Int = 1, minRange: Float = 2f, bars: Boolean = false, ceiling: Float? = null, barMs: Long = 3_600_000L) {
    val c = LocalWx.current
    val tm = rememberTextMeasurer()
    val labelStyle = TextStyle(color = c.faint, fontSize = 10.sp)
    Canvas(modifier) {
        val now = System.currentTimeMillis()
        val t0 = now - spanMs
        val all = lines.flatMap { l -> l.values.indices.filter { l.times[it] >= t0 }.map { l.values[it] } }
        val left = 40f * density / 2f + 18f
        val bottom = size.height - 18f * density / 2f - 8f
        val top = 6f
        val right = size.width - 4f
        if (all.isEmpty()) {
            val r = tm.measure(if (spanMs <= 26 * 3_600_000L) "No data in the last ${spanMs / 3_600_000} h yet" else "No data in the last ${spanMs / 86_400_000L} days yet", labelStyle)
            drawText(r, topLeft = Offset((size.width - r.size.width) / 2, (size.height - r.size.height) / 2))
            return@Canvas
        }
        var lo = all.min()
        var hi = all.max()
        if (bars) lo = 0f
        if (hi - lo < minRange) { val m = (hi + lo) / 2; lo = if (bars) 0f else m - minRange / 2; hi = if (bars) minRange else m + minRange / 2 }
        if (ceiling != null && hi > ceiling) { lo -= hi - ceiling; hi = ceiling }   // e.g. humidity: never above 100 %
        val step = niceStep((hi - lo).toDouble(), 4).toFloat()
        lo = (floor(lo / step) * step)
        hi = (ceil(hi / step) * step)
        if (ceiling != null && hi > ceiling) hi = ceiling
        fun x(t: Long) = left + (right - left) * ((t - t0).toFloat() / spanMs)
        fun y(v: Float) = bottom - (bottom - top) * ((v - lo) / (hi - lo))
        // value grid
        var v = lo
        while (v <= hi + step / 2) {
            val yy = y(v)
            drawLine(c.grid, Offset(left, yy), Offset(right, yy), 1f)
            val r = tm.measure(num(v.toDouble(), if (step < 1) decimals else 0), labelStyle)
            drawText(r, topLeft = Offset(left - r.size.width - 6f, yy - r.size.height / 2))
            v += step
        }
        // time grid: every 3 h (24 h), every 12 h with the weekday (3 d), every day at midnight (7 d)
        val zone = ZoneId.systemDefault()
        val hourStep = when { spanMs <= 26 * 3_600_000L -> 3; spanMs <= 4 * 86_400_000L -> 12; else -> 24 }
        val firstHour = Instant.ofEpochMilli(t0).atZone(zone).withMinute(0).withSecond(0).withNano(0).plusHours(1)
        var h = firstHour
        while (h.toInstant().toEpochMilli() < now) {
            if (h.hour % hourStep == 0) {
                val xx = x(h.toInstant().toEpochMilli())
                drawLine(c.grid, Offset(xx, top), Offset(xx, bottom), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))
                val day = h.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)
                val r = tm.measure(when (hourStep) { 3 -> String.format("%02d:00", h.hour); 12 -> if (h.hour == 0) day else "12:00"; else -> "$day ${h.dayOfMonth}" }, labelStyle)
                drawText(r, topLeft = Offset((xx - r.size.width / 2).coerceIn(left, right - r.size.width), bottom + 4f))
            }
            h = h.plusHours(1)
        }
        lines.forEachIndexed { li, l ->
            if (bars) {
                val w = max(2f, (right - left) / (spanMs / barMs).coerceAtLeast(1L).toFloat() * 0.6f)
                for (i in l.values.indices) if (l.times[i] >= t0 && l.values[i] > 0f) {
                    val xx = x(l.times[i])
                    drawRect(l.color, Offset(xx - w, y(l.values[i])), Size(w, bottom - y(l.values[i])))
                }
                return@forEachIndexed
            }
            val pts = l.values.indices.filter { l.times[it] >= t0 }.map { Offset(x(l.times[it]), y(l.values[it])) }
            if (pts.isEmpty()) return@forEachIndexed
            val path = smoothPath(pts)
            if (li == 0 && pts.size > 1) {
                val fill = Path().apply { addPath(path); lineTo(pts.last().x, bottom); lineTo(pts.first().x, bottom); close() }
                drawPath(fill, Brush.verticalGradient(listOf(l.color.copy(alpha = 0.28f), l.color.copy(alpha = 0.02f)), top, bottom))
            }
            drawPath(path, l.color, style = Stroke(width = 2.2f * density / 1.5f, cap = StrokeCap.Round))
            drawCircle(l.color, 3.5f * density / 1.5f, pts.last())
        }
    }
}

/** Chaikin-like smoothing: quadratic segments through the midpoints. */
private fun smoothPath(p: List<Offset>): Path = Path().apply {
    moveTo(p[0].x, p[0].y)
    if (p.size < 3) { p.drop(1).forEach { lineTo(it.x, it.y) }; return@apply }
    for (i in 1 until p.size - 1) {
        val mid = Offset((p[i].x + p[i + 1].x) / 2, (p[i].y + p[i + 1].y) / 2)
        quadraticTo(p[i].x, p[i].y, mid.x, mid.y)
    }
    lineTo(p.last().x, p.last().y)
}

fun niceStep(span: Double, target: Int): Double {
    val raw = (span / target).coerceAtLeast(1e-6)
    val mag = Math.pow(10.0, floor(Math.log10(raw)))
    val n = raw / mag
    return mag * when {
        n < 1.5 -> 1.0
        n < 3.5 -> 2.0
        n < 7.5 -> 5.0
        else -> 10.0
    }
}

/** Wind rose: compass ring with N/E/S/W, an arrow from where the wind comes, and the recent directions as dots. */
@Composable
fun WindCompass(dirDeg: Double?, recent: FloatArray, modifier: Modifier) {
    val c = LocalWx.current
    val tm = rememberTextMeasurer()
    Canvas(modifier) {
        val r = min(size.width, size.height) / 2 - 4f
        val ctr = Offset(size.width / 2, size.height / 2)
        drawCircle(c.card2, r, ctr)
        drawCircle(c.line, r, ctr, style = Stroke(2f))
        for (i in 0 until 72) {
            val a = i * 5 * PI / 180
            val long = i % 18 == 0
            val l = if (long) 12f else if (i % 6 == 0) 7f else 3.5f
            drawLine(if (long) c.muted else c.faint, Offset(ctr.x + (r - l) * sin(a).toFloat(), ctr.y - (r - l) * cos(a).toFloat()),
                Offset(ctr.x + r * sin(a).toFloat(), ctr.y - r * cos(a).toFloat()), if (long) 2f else 1f)
        }
        listOf("N" to 0.0, "E" to 90.0, "S" to 180.0, "W" to 270.0).forEach { (t, d) ->
            val res = tm.measure(t, TextStyle(color = if (t == "N") c.bad else c.muted, fontSize = 12.sp, fontWeight = FontWeight.Bold))
            val a = d * PI / 180
            val rr = r - 26f
            drawText(res, topLeft = Offset(ctr.x + rr * sin(a).toFloat() - res.size.width / 2, ctr.y - rr * cos(a).toFloat() - res.size.height / 2))
        }
        // recent directions (last hour)
        recent.forEach { d ->
            val a = d * PI / 180
            drawCircle(c.wind.copy(alpha = 0.25f), 4f, Offset(ctr.x + (r - 18f) * sin(a).toFloat(), ctr.y - (r - 18f) * cos(a).toFloat()))
        }
        if (dirDeg != null) rotate(dirDeg.toFloat(), ctr) {
            // the arrow points where the wind goes; its tail sits where it comes from (top = from north)
            val tail = Offset(ctr.x, ctr.y - r + 16f)
            val head = Offset(ctr.x, ctr.y + r - 22f)
            drawLine(c.wind, tail, head, 4f, cap = StrokeCap.Round)
            val p = Path().apply {
                moveTo(head.x, head.y + 12f); lineTo(head.x - 10f, head.y - 6f); lineTo(head.x + 10f, head.y - 6f); close()
            }
            drawPath(p, c.wind)
            drawCircle(c.wind, 6f, tail)
        }
        drawCircle(c.card, r * 0.34f, ctr)
        drawCircle(c.line, r * 0.34f, ctr, style = Stroke(1.5f))
    }
}

/** Ring gauge 0..1 with a coloured arc (humidity, battery). */
@Composable
fun RingGauge(fraction: Float, color: Color, modifier: Modifier) {
    val c = LocalWx.current
    Canvas(modifier) {
        val stroke = min(size.width, size.height) * 0.11f
        val d = min(size.width, size.height) - stroke
        val tl = Offset((size.width - d) / 2, (size.height - d) / 2)
        drawArc(c.line2, 135f, 270f, false, tl, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
        drawArc(
            Brush.sweepGradient(listOf(color.copy(alpha = 0.55f), color, color.copy(alpha = 0.55f)), Offset(size.width / 2, size.height / 2)),
            135f, 270f * fraction.coerceIn(0f, 1f), false, tl, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

/** Spectrum of the sweep: band power (filled), max hold (line), threshold, signal markers, MHz axis. */
@Composable
fun SweepPlot(
    startHz: Long, stopHz: Long, power: FloatArray?, maxHold: FloatArray?, noiseDb: Float, thresholdDb: Float,
    markers: List<Double>, modifier: Modifier,
) {
    val c = LocalWx.current
    val tm = rememberTextMeasurer()
    val label = TextStyle(color = c.faint, fontSize = 10.sp)
    Canvas(modifier) {
        val left = 44f
        val bottom = size.height - 22f
        val top = 6f
        val right = size.width - 6f
        drawRect(c.plotBg, Offset(left, top), Size(right - left, bottom - top))
        val data = listOfNotNull(power, maxHold).flatMap { a -> a.filter { it > -199f } }
        if (data.isEmpty()) {
            val r = tm.measure("Start the sweep to see the band", label)
            drawText(r, topLeft = Offset((size.width - r.size.width) / 2, (size.height - r.size.height) / 2))
            return@Canvas
        }
        val lo = floor((noiseDb - 10) / 10) * 10
        val hi = max(lo + 30, ceil((data.max() + 5) / 10) * 10)
        fun y(v: Float) = bottom - (bottom - top) * ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
        fun x(hz: Double) = left + (right - left) * ((hz - startHz) / (stopHz - startHz)).toFloat()
        var g = lo
        while (g <= hi) {
            drawLine(c.grid, Offset(left, y(g)), Offset(right, y(g)), 1f)
            val r = tm.measure("${g.toInt()}", label)
            drawText(r, topLeft = Offset(left - r.size.width - 6f, y(g) - r.size.height / 2))
            g += 10
        }
        val span = (stopHz - startHz).toDouble()
        val step = niceStep(span, 6)
        var f = ceil(startHz / step) * step
        while (f <= stopHz) {
            val xx = x(f)
            drawLine(c.grid, Offset(xx, top), Offset(xx, bottom), 1f)
            val r = tm.measure(num(f / 1e6, if (step >= 1e6) 0 else if (step >= 1e5) 1 else 2), label)
            drawText(r, topLeft = Offset((xx - r.size.width / 2).coerceIn(left, right - r.size.width), bottom + 4f))
            f += step
        }
        fun trace(a: FloatArray): Path = Path().apply {
            a.forEachIndexed { i, v ->
                val xx = left + (right - left) * i / (a.size - 1).coerceAtLeast(1)
                val yy = y(if (v < -199f) lo else v)
                if (i == 0) moveTo(xx, yy) else lineTo(xx, yy)
            }
        }
        power?.let { p ->
            val path = trace(p)
            val fill = Path().apply { addPath(path); lineTo(right, bottom); lineTo(left, bottom); close() }
            drawPath(fill, Brush.verticalGradient(listOf(c.trace.copy(alpha = 0.45f), c.trace.copy(alpha = 0.05f)), top, bottom))
            drawPath(path, c.trace, style = Stroke(1.4f))
        }
        maxHold?.let { drawPath(trace(it), c.temp, style = Stroke(1.2f)) }
        val ty = y(noiseDb + thresholdDb)
        drawLine(c.warn, Offset(left, ty), Offset(right, ty), 1.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
        markers.forEach { hz ->
            val xx = x(hz)
            drawLine(c.bad, Offset(xx, top), Offset(xx, bottom), 1.5f)
        }
    }
}


