package de.wetterstation.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import de.wetterstation.sensors.SignalSample
import de.wetterstation.ui.theme.LocalWx
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlin.math.floor

/** Colour of a signal by its bars: red (barely decodable) to green (strong). */
@Composable
fun signalColor(snrDb: Float): Color {
    val c = LocalWx.current
    return when (SignalSample.bars(snrDb)) {
        0 -> c.bad
        1 -> c.warn
        2 -> c.warn.copy(alpha = 0.85f).compositeOverGreen(c.ok)
        else -> c.ok
    }
}

private fun Color.compositeOverGreen(ok: Color): Color = Color((red + ok.red) / 2, (green + ok.green) / 2, (blue + ok.blue) / 2, 1f)

/** Four signal bars (as a phone's) for the SNR of the last transmission. */
@Composable
fun SignalBars(snrDb: Float?, size: Dp = 16.dp) {
    val c = LocalWx.current
    val n = snrDb?.let { SignalSample.bars(it) } ?: -1
    val on = snrDb?.let { signalColor(it) } ?: c.faint
    Canvas(Modifier.size(size)) {
        val w = this.size.width / 4
        for (i in 0 until 4) {
            val h = this.size.height * (i + 1) / 4
            drawRoundRect(
                if (i < n) on else c.line, Offset(i * w + w * 0.12f, this.size.height - h), Size(w * 0.76f, h),
                androidx.compose.ui.geometry.CornerRadius(w * 0.2f),
            )
        }
    }
}

/** Timeline of the last transmissions as small bars (height and colour = SNR), newest right. */
@Composable
fun SignalStrip(samples: List<SignalSample>, modifier: Modifier) {
    val c = LocalWx.current
    val colors = samples.map { signalColor(it.snrDb) }
    Canvas(modifier) {
        val slots = SignalSample.KEEP
        val w = size.width / slots
        for (i in 0 until slots) {
            val k = i - (slots - samples.size)
            val x = i * w + w * 0.15f
            if (k < 0) {
                drawRoundRect(c.line2, Offset(x, size.height - 2f), Size(w * 0.7f, 2f))
                continue
            }
            val f = (samples[k].snrDb / 36f).coerceIn(0.08f, 1f)
            drawRoundRect(colors[k], Offset(x, size.height * (1 - f)), Size(w * 0.7f, size.height * f), androidx.compose.ui.geometry.CornerRadius(w * 0.15f))
        }
    }
}

private val hm = DateTimeFormatter.ofPattern("HH:mm:ss")
private fun clock(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(hm)

/** The last transmissions of a sensor: SNR bars and RSSI / noise lines, with the values. */
@Composable
fun SignalDialog(name: String, samples: List<SignalSample>, onClose: () -> Unit) {
    val c = LocalWx.current
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.card)
                .border(1.dp, c.line, RoundedCornerShape(18.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SignalBars(samples.lastOrNull()?.snrDb, 22.dp)
                Column(Modifier.weight(1f)) {
                    Text("Signal · $name", color = c.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("Last ${samples.size} transmissions (best of the repeats), newest right", color = c.muted, fontSize = 12.sp)
                }
            }
            if (samples.isEmpty()) {
                Note("No signal values yet: they come with the next transmission of this sensor.")
            } else {
                Text("SNR, dB", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                SignalChart(samples, snr = true, Modifier.fillMaxWidth().height(130.dp))
                Text("RSSI and noise, dB below full scale", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                SignalChart(samples, snr = false, Modifier.fillMaxWidth().height(130.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val snr = samples.map { it.snrDb }
                    val rssi = samples.map { it.rssiDb }
                    Stat("SNR now", "${num(snr.last().toDouble(), 1)} dB")
                    Stat("SNR avg", "${num(snr.average(), 1)} dB")
                    Stat("SNR min / max", "${num(snr.min().toDouble(), 0)} / ${num(snr.max().toDouble(), 0)}")
                    Stat("RSSI avg", "${num(rssi.average(), 1)} dB")
                }
                HorizontalDivider(color = c.line2)
                Column(Modifier.height(150.dp).verticalScroll(rememberScrollState())) {
                    samples.asReversed().forEach { x ->
                        Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(clock(x.timeMs), color = c.muted, fontSize = 12.sp, modifier = Modifier.width(70.dp))
                            SignalBars(x.snrDb, 13.dp)
                            Text("SNR ${num(x.snrDb.toDouble(), 1)} dB", color = c.text, fontSize = 12.sp, modifier = Modifier.width(100.dp))
                            Text("RSSI ${num(x.rssiDb.toDouble(), 1)} dB", color = c.text, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                            x.noiseDb?.let { Text("noise ${num(it.toDouble(), 1)} dB", color = c.faint, fontSize = 12.sp) }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { TextButton(onClick = onClose) { Text("Close") } }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    val c = LocalWx.current
    Column {
        Text(label.uppercase(), color = c.muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Text(value, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Index chart of the samples: SNR as bars, or RSSI (line) with the noise floor (dashed area). */
@Composable
private fun SignalChart(samples: List<SignalSample>, snr: Boolean, modifier: Modifier) {
    val c = LocalWx.current
    val tm = rememberTextMeasurer()
    val label = TextStyle(color = c.faint, fontSize = 10.sp)
    val colors = samples.map { signalColor(it.snrDb) }
    Canvas(modifier) {
        val left = 34.dp.toPx()
        val bottom = size.height - 16.dp.toPx()
        val top = 4f
        val right = size.width - 4f
        val values = if (snr) samples.map { it.snrDb } else samples.map { it.rssiDb } + samples.mapNotNull { it.noiseDb }
        var lo = if (snr) 0f else floor(values.min() / 5f) * 5f - 5f
        var hi = ceil(values.max() / 5f) * 5f + if (snr) 5f else 5f
        if (hi - lo < 10f) hi = lo + 10f
        fun y(v: Float) = bottom - (bottom - top) * ((v - lo) / (hi - lo))
        val step = niceStep((hi - lo).toDouble(), 3).toFloat()
        var g = ceil(lo / step) * step
        while (g <= hi) {
            drawLine(c.line2, Offset(left, y(g)), Offset(right, y(g)), 1f)
            val r = tm.measure(num(g.toDouble(), 0), label)
            drawText(r, topLeft = Offset(left - r.size.width - 6f, y(g) - r.size.height / 2))
            g += step
        }
        val slot = (right - left) / SignalSample.KEEP
        val off = SignalSample.KEEP - samples.size
        fun x(i: Int) = left + (i + off + 0.5f) * slot
        if (snr) {
            samples.forEachIndexed { i, s ->
                drawRoundRect(colors[i], Offset(x(i) - slot * 0.32f, y(s.snrDb)), Size(slot * 0.64f, bottom - y(s.snrDb)),
                    androidx.compose.ui.geometry.CornerRadius(3f))
            }
            // decode limit: below about 8 dB packets get lost
            drawLine(c.bad.copy(alpha = 0.5f), Offset(left, y(8f)), Offset(right, y(8f)), 1.5f,
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
        } else {
            val noise = samples.mapIndexedNotNull { i, s -> s.noiseDb?.let { Offset(x(i), y(it)) } }
            if (noise.size > 1) drawPath(Path().apply { noise.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }, c.faint,
                style = Stroke(1.5f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 6f))))
            val pts = samples.mapIndexed { i, s -> Offset(x(i), y(s.rssiDb)) }
            if (pts.size > 1) drawPath(Path().apply { pts.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }, c.accent, style = Stroke(2.5f))
            pts.forEachIndexed { i, p -> drawCircle(colors[i], 4.5f, p) }
        }
        // time of the first and the last sample
        listOf(0, samples.size - 1).distinct().forEach { i ->
            val r = tm.measure(clock(samples[i].timeMs).substring(0, 5), label)
            drawText(r, topLeft = Offset((x(i) - r.size.width / 2).coerceIn(left, right - r.size.width), bottom + 2f))
        }
    }
}
