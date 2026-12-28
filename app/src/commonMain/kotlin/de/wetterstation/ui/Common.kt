package de.wetterstation.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.wetterstation.ui.theme.LocalWx
import java.io.File
import kotlin.math.roundToInt

/** What the shared screens need from the platform's UI toolkit. */
interface UiPlatform {
    /** Back gesture / key: Android back, Escape on Windows. */
    @Composable fun BackHandler(enabled: Boolean, onBack: () -> Unit)
    fun openUrl(url: String)
    /** Shows a folder (Windows Explorer); false where not possible. */
    fun openFolder(dir: File): Boolean
    @Composable fun appIcon(): Painter
}

val LocalUiPlatform = staticCompositionLocalOf<UiPlatform> { error("UiPlatform not provided") }

/** Stroke icons in the OpenWX style (24x24, stroke 1.8, round caps), tinted by Icon. From PhoenixSDR, plus the weather symbols. */
object WxIcons {
    private val cache = HashMap<String, ImageVector>()
    private fun icon(name: String, d: String): ImageVector = cache.getOrPut(name) {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                PathParser().parsePathString(d).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    val dashboard get() = icon("dashboard", "M4 14a8 8 0 1 1 16 0M12 14l4-5")
    val sweep get() = icon("sweep", "M3 20h18M3 16l2-3 2 2 2-6 2 4 2-9 2 7 2-3 2 5 2-2M3 4h4M17 4h4")
    val decoders get() = icon("decoders", "M7 8a5 5 0 1 0 10 0a5 5 0 1 0-10 0M12 13v4M10 17h4v4h-4z")
    val settings get() = icon("settings", "M9 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0M12 2v3M12 19v3M2 12h3M19 12h3M4.9 4.9l2.1 2.1M17 17l2.1 2.1M4.9 19.1L7 17M17 7l2.1-2.1")
    val info get() = icon("info", "M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0M12 11v6M12 7.5v.5")
    val moon get() = icon("moon", "M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5z")
    val sun get() = icon("sun", "M8 12a4 4 0 1 0 8 0a4 4 0 1 0-8 0M12 2v2M12 20v2M2 12h2M20 12h2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4")
    val play get() = icon("play", "M7 5l12 7-12 7z")
    val stop get() = icon("stop", "M7 7h10v10H7z")
    val close get() = icon("close", "M6 6l12 12M18 6L6 18")
    val edit get() = icon("edit", "M4 20h4L19 9l-4-4L4 16zM13 7l4 4")
    val trash get() = icon("trash", "M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v6M14 11v6")
    val receiver get() = icon("receiver", "M12 13v8M9 21h6M8.5 9.5a5 5 0 0 1 7 0M6 7a8.5 8.5 0 0 1 12 0M11 12a1 1 0 1 0 2 0a1 1 0 1 0-2 0")
    val thermometer get() = icon("thermo", "M10 13.5V5a2 2 0 1 1 4 0v8.5a4 4 0 1 1-4 0zM12 9v7")
    val droplet get() = icon("droplet", "M12 3c3 4 6 7.5 6 11a6 6 0 0 1-12 0c0-3.5 3-7 6-11z")
    val wind get() = icon("wind", "M3 8h10a3 3 0 1 0-3-3M3 12h15a3 3 0 1 1-3 3M3 16h7")
    val rain get() = icon("rain", "M7 15a4 4 0 0 1-.5-8A5.5 5.5 0 0 1 17 6a4 4 0 0 1 1 8M8 18l-1 2M12 18l-1 2M16 18l-1 2")
    val gauge get() = icon("gauge", "M4 16a8 8 0 1 1 16 0M12 16l3.5-5M7 16h.5M16.5 16h.5")
    val battery get() = icon("battery", "M3 8h15v8H3zM20 11v2M6 11v2")
    val signal get() = icon("signal", "M4 20v-3M9 20v-6M14 20v-9M19 20V5")
    val bolt get() = icon("bolt", "M13 3L5 14h6l-1 7 8-11h-6z")
    val uv get() = icon("uv", "M7 14a5 5 0 0 1 10 0M12 4v3M4.9 7.9l2 2M19.1 7.9l-2 2M3 18h18")
    val sensor get() = icon("sensor", "M8 3h8v18H8zM11 7h2M12 17h.5")
    val sensors get() = icon("sensors", "M3 5h7v14H3zM14 5h7v14h-7zM5.5 8h2M16.5 8h2M6.5 16h.5M17.5 16h.5")
    val search get() = icon("search", "M4 11a7 7 0 1 0 14 0a7 7 0 1 0-14 0M16 16l4.5 4.5")
    val plant get() = icon("plant", "M12 21v-8M12 13c0-4-3-6-7-6 0 4 3 6 7 6zM12 11c0-4 3-6 7-6 0 4-3 6-7 6z")
    val cloud get() = icon("cloud", "M7 18a4 4 0 0 1-.5-8A5.5 5.5 0 0 1 17 9a4.5 4.5 0 0 1 0 9z")
    val globe get() = icon("globe", "M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0M3 12h18M12 3c2.5 2.5 3.5 5.5 3.5 9s-1 6.5-3.5 9M12 3c-2.5 2.5-3.5 5.5-3.5 9s1 6.5 3.5 9")
    val refresh get() = icon("refresh", "M20 12a8 8 0 1 1-2.3-5.7M20 4v5h-5")
    // maximise / restore of a dashboard tile, as PhoenixSDR
    val max get() = icon("max", "M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5")
    val restore get() = icon("restore", "M9 4v5H4M15 4v5h5M9 20v-5H4M15 20v-5h5")
    val clock get() = icon("clock", "M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0M12 7v5l3 2")
}

@Composable
fun WxIcon(v: ImageVector, desc: String?, tint: Color, size: Dp = 16.dp, modifier: Modifier = Modifier) =
    Icon(v, desc, tint = tint, modifier = modifier.size(size))

/** A card tile: title row with icon and actions, then the body. */
@Composable
fun Tile(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    sub: String = "",
    actions: @Composable RowScope.() -> Unit = {},
    /** Maximise / restore button in the title row (null: none). */
    onMax: (() -> Unit)? = null,
    isMax: Boolean = false,
    body: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWx.current
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(14.dp))) {
        Row(
            Modifier.fillMaxWidth().height(42.dp).padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) WxIcon(icon, null, iconTint ?: c.accent, 18.dp)
            Text(title, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(sub, color = c.faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            actions()
            if (onMax != null) Box(Modifier.clip(RoundedCornerShape(5.dp)).clickable(onClick = onMax).padding(4.dp)) {
                WxIcon(if (isMax) WxIcons.restore else WxIcons.max, if (isMax) "Restore" else "Maximise", c.muted, 18.dp)
            }
        }
        HorizontalDivider(color = c.line2)
        body()
    }
}

/** OpenWX corporate colours: "Open" (and the product name) blue, "WX" white on dark / ink on light. */
val OpenWxBlue = Color(0xFF5FA6FE)
val OpenWxWhite = Color(0xFFF0F0F0)

/** Brand lockup "OpenWX [app icon] Wetterstation", as "OpenWX [radar] SDR" of the OpenWX family. */
@Composable
fun BrandLockup(fontSize: TextUnit = 20.sp, wx: Color = OpenWxWhite, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text("Open", color = OpenWxBlue, fontSize = fontSize, fontWeight = FontWeight.Bold, maxLines = 1)
        Text("WX", color = wx, fontSize = fontSize, fontWeight = FontWeight.Bold, maxLines = 1)
        Image(LocalUiPlatform.current.appIcon(), "Wetterstation", Modifier.padding(horizontal = (fontSize.value * 0.3f).dp).size((fontSize.value * 1.6f).dp))
        Text("Wetterstation", color = OpenWxBlue, fontSize = fontSize, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Navy header bar of a screen: brand, title, sub line, then the screen's controls and the day / night switch. */
@Composable
fun ScreenHeader(title: String, sub: String, content: @Composable RowScope.() -> Unit = {}) {
    val c = LocalWx.current
    val theme = LocalThemeChoice.current
    BoxWithConstraints(Modifier.fillMaxWidth().background(c.top)) {
    val wide = maxWidth >= 600.dp
    Column {
    // phones: the brand gets its own line above the title
    if (!wide) BrandLockup(15.sp, modifier = Modifier.padding(start = 14.dp, top = 6.dp))
    Row(
        Modifier.fillMaxWidth().height(60.dp).padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (wide) {
            BrandLockup(20.sp)
            Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(30.dp).background(Color.White.copy(alpha = 0.15f)))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = c.topText, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(sub, color = c.topMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        content()
        // Day / night switch, as in PhoenixSDR's header
        val dark = c.dark
        Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable { theme.second(if (dark) "light" else "dark") }.padding(8.dp)) {
            WxIcon(if (dark) WxIcons.sun else WxIcons.moon, if (dark) "Day mode" else "Night mode", c.topText, 20.dp)
        }
    }    }
    }
}

/** Current theme key and its setter (light | dark | system); provided by the app shell. */
val LocalThemeChoice = staticCompositionLocalOf<Pair<String, (String) -> Unit>> { "system" to {} }

/** Pill button. */
@Composable
fun SmallButton(text: String, on: Boolean = false, enabled: Boolean = true, fontSize: TextUnit = 12.sp, onColor: Color? = null, onClick: () -> Unit) {
    val c = LocalWx.current
    val bg = if (on) (onColor ?: c.accent) else c.card2
    Text(
        text, color = if (on) Color.White else if (enabled) c.text else c.faint, fontSize = fontSize, fontWeight = FontWeight.SemiBold, maxLines = 1,
        textAlign = TextAlign.Center,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(bg).border(1.dp, if (on) bg else c.line, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 5.dp),
    )
}

/** Big coloured button (Start / Stop). */
@Composable
fun BigButton(text: String, color: Color, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(9.dp)).background(color.copy(alpha = if (enabled) 1f else 0.4f))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) WxIcon(icon, null, Color.White, 16.dp)
        Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Status LED: "ok", "warn", "bad" or off. */
@Composable
fun Led(state: String, size: Dp = 10.dp) {
    val c = LocalWx.current
    val col = when (state) {
        "ok" -> c.ok
        "warn" -> c.warn
        "bad" -> c.bad
        else -> c.off
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 2)).background(col))
}

@Composable
fun Note(text: String, color: Color = LocalWx.current.muted, modifier: Modifier = Modifier, lines: Int = 3) =
    Text(text, color = color, fontSize = 12.sp, modifier = modifier, maxLines = lines, overflow = TextOverflow.Ellipsis)

/** Thin slider (PhoenixSDR): tap or drag sideways; a vertical swipe is left to the scrolling page. */
@Composable
fun CompactSlider(value: Int, range: IntRange, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalWx.current
    var current by remember(value) { mutableIntStateOf(value) }
    Canvas(
        modifier.height(28.dp).pointerInput(range) {
            fun at(x: Float): Int = (range.first + ((x / size.width).coerceIn(0f, 1f) * (range.last - range.first))).roundToInt()
            fun set(v: Int) { if (v != current) { current = v; onChange(v) } }
            awaitEachGesture {
                val down = awaitFirstDown()
                val start = awaitHorizontalTouchSlopOrCancellation(down.id) { ch, _ -> ch.consume() }
                if (start != null) {
                    set(at(start.position.x))
                    horizontalDrag(start.id) { ch -> set(at(ch.position.x)); ch.consume() }
                } else {
                    val up = currentEvent.changes.firstOrNull { it.id == down.id }
                    if (up != null && up.changedToUp() && !up.isConsumed) { set(at(down.position.x)); up.consume() }
                }
            }
        },
    ) {
        val fr = (current - range.first).toFloat() / (range.last - range.first).coerceAtLeast(1)
        val y = size.height / 2
        val r = 7.dp.toPx()
        val x0 = r
        val x1 = size.width - r
        val x = x0 + (x1 - x0) * fr
        drawLine(c.line, Offset(x0, y), Offset(x1, y), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
        drawLine(c.accent, Offset(x0, y), Offset(x, y), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(c.accent, r, Offset(x, y))
    }
}

/** One settings row: label + help, then the control. */
@Composable
fun SettingRow(label: String, help: String = "", control: @Composable () -> Unit) {
    val c = LocalWx.current
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        if (help.isNotEmpty()) Text(help, color = c.muted, fontSize = 12.sp)
        control()
    }
}

@Composable
fun ValueSlider(value: Int, range: IntRange, label: (Int) -> String = { "$it" }, onChange: (Int) -> Unit) {
    val c = LocalWx.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        CompactSlider(value, range, onChange, Modifier.weight(1f))
        Text(label(value), color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(84.dp).padding(start = 10.dp))
    }
}

/** A row of pills, one selected. */
@Composable
fun <T> Choice(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { o -> SmallButton(label(o), on = o == selected) { onPick(o) } }
    }
}

/** A tick box with its label. */
@Composable
fun Check(label: String, checked: Boolean, help: String = "", onChange: (Boolean) -> Unit) {
    val c = LocalWx.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onChange(!checked) }.padding(vertical = 5.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(20.dp).clip(RoundedCornerShape(5.dp)).background(if (checked) c.accent else c.card2)
                .border(1.5.dp, if (checked) c.accent else c.faint, RoundedCornerShape(5.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) WxIcon(checkIcon, null, Color.White, 14.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(label, color = c.text, fontSize = 14.sp)
            if (help.isNotEmpty()) Text(help, color = c.muted, fontSize = 12.sp)
        }
    }
}

private val checkIcon: ImageVector by lazy {
    ImageVector.Builder("check", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(PathParser().parsePathString("M5 12l5 5 9-10").toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 3f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    }.build()
}
