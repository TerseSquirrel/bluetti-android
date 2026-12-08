package dev.tersesquirrel.bluetti.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tersesquirrel.bluetti.protocol.Eta
import dev.tersesquirrel.bluetti.protocol.Reading
import dev.tersesquirrel.bluetti.protocol.formatMinutes
import dev.tersesquirrel.bluetti.protocol.formatPower
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private enum class NodeIcon { SUN, PLUG, USB, SOCKET }

private class Node(
    val label: String,
    val watts: Double?,
    val center: Offset,
    val isInput: Boolean,
    val icon: NodeIcon,
    val top: Boolean,
    val left: Boolean,
) {
    val active get() = (watts ?: 0.0) > 0
    val color get() = if (isInput) Accent.Green else Accent.Orange
}

/**
 * Power-flow diagram: solar/DC and grid at the top, DC/USB and AC at the bottom,
 * the battery gauge in the middle. While power flows, a line takes the node's
 * color and dots travel along it (towards the battery for inputs, away for
 * outputs), faster with more power.
 */
@Composable
fun PowerFlow(reading: Reading?, connected: Boolean, modifier: Modifier = Modifier) {
    val flowing = reading != null && (reading.totalIn > 0 || reading.totalOut > 0)
    var seconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(flowing) {
        if (!flowing) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                seconds += (now - last) / 1e9f
                last = now
            }
        }
    }

    val measurer = rememberTextMeasurer()
    val text = Tones.text
    val muted = Tones.muted
    val faint = Tones.faint
    val background = MaterialTheme.colorScheme.surface
    val description = describe(reading)

    Canvas(
        modifier
            .fillMaxWidth()
            .height(260.dp)
            .semantics { contentDescription = description },
    ) {
        val nodeR = 23.dp.toPx()
        val gaugeR = 60.dp.toPx()
        val cx = size.width / 2
        val cy = size.height / 2 + 2.dp.toPx()
        val lx = nodeR + 6.dp.toPx()
        val rx = size.width - nodeR - 6.dp.toPx()
        val ty = nodeR + 6.dp.toPx()
        val by = size.height - nodeR - 6.dp.toPx()

        val gv = reading?.gridVoltage
        val gridLabel = when {
            gv == null -> "Grid"
            gv > 0 -> "Grid · ${gv.toInt()} V"
            else -> "Grid off"
        }
        val nodes = listOf(
            Node("Solar / DC", reading?.dcIn, Offset(lx, ty), true, NodeIcon.SUN, top = true, left = true),
            Node(gridLabel, reading?.acIn, Offset(rx, ty), true, NodeIcon.PLUG, top = true, left = false),
            Node("DC / USB", reading?.dcOut, Offset(lx, by), false, NodeIcon.USB, top = false, left = true),
            Node("AC", reading?.acOut, Offset(rx, by), false, NodeIcon.SOCKET, top = false, left = false),
        )
        for (n in nodes) drawLine(n, cx, cy, nodeR, gaugeR, faint, seconds)
        for (n in nodes) {
            drawNode(n, nodeR, faint, muted, background)
            drawLabel(n, nodeR, measurer, text, muted)
        }
        drawGauge(reading, connected, cx, cy, gaugeR, faint, text, muted, measurer, seconds)
    }
}

private fun describe(r: Reading?): String {
    if (r == null) return "No reading yet"
    val soc = r.soc?.let { "Battery ${it.toInt()} percent. " } ?: ""
    return soc + "Solar ${formatPower(r.dcIn)}, grid ${formatPower(r.acIn)}, " +
        "DC output ${formatPower(r.dcOut)}, AC output ${formatPower(r.acOut)}."
}

/** Node -> vertical -> rounded corner -> horizontal -> gauge side. */
private fun DrawScope.flowPath(n: Node, cx: Float, cy: Float, nodeR: Float, gaugeR: Float): Path {
    val lineY = if (n.top) cy - 13.dp.toPx() else cy + 13.dp.toPx()
    val gaugeX = if (n.left) cx - gaugeR - 10.dp.toPx() else cx + gaugeR + 10.dp.toPx()
    val gap = nodeR + 4.dp.toPx()
    val start = Offset(n.center.x, n.center.y + if (n.top) gap else -gap)
    val corner = min(16.dp.toPx(), abs(lineY - start.y))
    val dirY = if (n.top) 1 else -1
    val dirX = if (n.left) 1 else -1
    return Path().apply {
        moveTo(start.x, start.y)
        lineTo(start.x, lineY - dirY * corner)
        quadraticTo(start.x, lineY, start.x + dirX * corner, lineY)
        lineTo(gaugeX, lineY)
    }
}

private fun DrawScope.drawLine(n: Node, cx: Float, cy: Float, nodeR: Float, gaugeR: Float, faint: Color, seconds: Float) {
    val path = flowPath(n, cx, cy, nodeR, gaugeR)
    val round = { w: Float -> Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    if (!n.active) {
        drawPath(path, faint, style = round(3.dp.toPx()))
        return
    }
    drawPath(path, n.color.copy(alpha = 0.30f), style = round(4.dp.toPx()))
    val measure = PathMeasure().apply { setPath(path, false) }
    val length = measure.length
    val gap = 16.dp.toPx()
    val speed = (14 + min(n.watts!!, 2500.0) / 2500 * 46).toFloat() * density // px/s
    var d = (seconds * speed) % gap
    while (d < length) {
        // Inputs flow node -> battery (path direction), outputs the other way.
        val at = if (n.isInput) d else length - d
        drawCircle(n.color, 3.2.dp.toPx(), measure.getPosition(at))
        d += gap
    }
}

private fun DrawScope.drawNode(n: Node, nodeR: Float, faint: Color, muted: Color, background: Color) {
    val iconColor: Color
    if (n.active) {
        drawCircle(n.color.copy(alpha = 0.28f), nodeR + 5.dp.toPx(), n.center)
        drawCircle(n.color, nodeR, n.center)
        iconColor = Color.White
    } else {
        drawCircle(faint, nodeR, n.center)
        iconColor = muted
    }
    val half = nodeR * 0.62f
    val box = Rect(n.center - Offset(half, half), Size(2 * half, 2 * half))
    with(DrawnIcons) {
        when (n.icon) {
            NodeIcon.SUN -> sun(box, iconColor)
            NodeIcon.PLUG -> plug(box, iconColor)
            NodeIcon.USB -> usb(box, iconColor)
            NodeIcon.SOCKET -> socket(box, iconColor, if (n.active) n.color else background)
        }
    }
}

private fun DrawScope.drawLabel(n: Node, nodeR: Float, measurer: TextMeasurer, text: Color, muted: Color) {
    val gap = nodeR + 12.dp.toPx()
    val width = size.width / 2 - gap - 20.dp.toPx()
    val value = measurer.measure(formatPower(n.watts), TextStyle(color = text, fontSize = 20.sp, fontWeight = FontWeight.Bold))
    val label = measurer.measure(n.label, TextStyle(color = muted, fontSize = 12.sp), maxLines = 1)
    fun x(w: Int) = if (n.left) n.center.x + gap else n.center.x - gap - min(w.toFloat(), width)
    drawText(value, topLeft = Offset(x(value.size.width), n.center.y - value.size.height + 2.dp.toPx()))
    drawText(label, topLeft = Offset(x(label.size.width), n.center.y + 3.dp.toPx()))
}

private fun DrawScope.drawGauge(
    r: Reading?, connected: Boolean, cx: Float, cy: Float, gaugeR: Float,
    faint: Color, text: Color, muted: Color, measurer: TextMeasurer, seconds: Float,
) {
    val w = 11.dp.toPx()
    val topLeft = Offset(cx - gaugeR, cy - gaugeR)
    val arcSize = Size(2 * gaugeR, 2 * gaugeR)
    val start = 135f
    val sweep = 270f
    drawArc(faint, start, sweep, false, topLeft, arcSize, style = Stroke(w, cap = StrokeCap.Round))

    val soc = r?.soc
    if (r != null && soc != null) {
        val color = if (soc <= 15) Accent.Red else Accent.Green
        val span = (sweep * max(soc, 1.0) / 100).toFloat()
        drawArc(color, start, span, false, topLeft, arcSize, style = Stroke(w, cap = StrokeCap.Round))
        if (r.isCharging && soc < 100) {
            // Charging: a lighter band sweeps along the filled arc.
            val band = 26f
            val pulse = (seconds / 2.2f) % 1f
            val pos = (span + band) * pulse - band
            val lo = max(pos, 0f)
            val hi = min(pos + band, span)
            if (hi > lo) {
                drawArc(
                    Color(1f, 1f, 1f, 0.45f), start + lo, hi - lo, false, topLeft, arcSize,
                    style = Stroke(w - 3.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
    }

    // Percentage: big number, small "%".
    val num = soc?.let { "${it.toInt()}" } ?: if (connected) "…" else "—"
    val big = measurer.measure(num, TextStyle(color = text, fontSize = 40.sp, fontWeight = FontWeight.Bold))
    val pct = if (soc != null) {
        measurer.measure("%", TextStyle(color = text, fontSize = 17.sp, fontWeight = FontWeight.Bold))
    } else null
    val total = big.size.width + (pct?.size?.width ?: 0)
    val x0 = cx - total / 2f
    val baseline = cy + 8.dp.toPx()
    drawText(big, topLeft = Offset(x0, baseline - big.firstBaseline))
    pct?.let { drawText(it, topLeft = Offset(x0 + big.size.width, baseline - it.firstBaseline)) }

    val (main, sub) = etaLines(r)
    if (main.isNotEmpty()) {
        val m = measurer.measure(main, TextStyle(color = text, fontSize = 13.sp, fontWeight = FontWeight.Bold))
        drawText(m, topLeft = Offset(cx - m.size.width / 2f, cy + 14.dp.toPx()))
    }
    if (sub.isNotEmpty()) {
        val s = measurer.measure(sub, TextStyle(color = muted, fontSize = 12.sp))
        drawText(s, topLeft = Offset(cx - s.size.width / 2f, cy + 31.dp.toPx()))
    }
}

private fun etaLines(r: Reading?): Pair<String, String> {
    if (r == null) return "" to ""
    return when (val eta = r.eta()) {
        null -> r.reportedMinutes?.let { formatMinutes(Math.rint(it).toInt()) to "left" } ?: ("" to "idle")
        Eta.Charged -> "Full" to ""
        is Eta.ToFull -> formatMinutes(eta.minutes) to "to full"
        is Eta.ToEmpty -> formatMinutes(eta.minutes) to "left"
    }
}
