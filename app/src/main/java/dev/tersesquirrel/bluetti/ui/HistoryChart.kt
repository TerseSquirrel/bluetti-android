package dev.tersesquirrel.bluetti.ui

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tersesquirrel.bluetti.protocol.History
import dev.tersesquirrel.bluetti.protocol.Sample
import dev.tersesquirrel.bluetti.protocol.formatPower
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Label, span and tick spacing in seconds. */
private val RANGES = listOf(Triple("15 min", 15 * 60, 5 * 60), Triple("1 h", 3600, 15 * 60), Triple("24 h", 24 * 3600, 6 * 3600))

private fun niceMax(value: Double): Double {
    for (step in listOf(100, 200, 250, 500, 1000, 1500, 2000, 2500, 3000, 4000, 5000, 7500, 10000)) {
        if (value <= step) return step.toDouble()
    }
    return ((value / 5000).toInt() + 1) * 5000.0
}

private fun axisLabel(w: Double) =
    if (w >= 1000) String.format(Locale.getDefault(), "%.1f kW", w / 1000) else "${w.toInt()} W"

/**
 * Input and output power as filled areas, battery level as a line over the full
 * height (0–100 %). Gaps in the data break the lines. Touch and drag to read the
 * values at a point in time.
 */
@Composable
fun HistoryChart(
    history: History,
    rangeIndex: Int,
    onRangeChange: (Int) -> Unit,
    intervalSeconds: Int,
    revision: Any?,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            RANGES.forEachIndexed { i, (label, _, _) ->
                SegmentedButton(
                    selected = i == rangeIndex,
                    onClick = { onRangeChange(i) },
                    shape = SegmentedButtonDefaults.itemShape(i, RANGES.size),
                    icon = {},
                    label = { Text(label, maxLines = 1) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Plot(history, RANGES[rangeIndex.coerceIn(RANGES.indices)], intervalSeconds, revision)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Legend("In", Accent.Green)
            Spacer(Modifier.width(16.dp))
            Legend("Out", Accent.Orange)
            Spacer(Modifier.width(16.dp))
            Legend("Battery", Accent.Blue)
        }
    }
}

@Composable
private fun Legend(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Spacer(Modifier.size(8.dp).background(color, CircleShape))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Plot(history: History, range: Triple<String, Int, Int>, intervalSeconds: Int, revision: Any?) {
    val context = LocalContext.current
    val is24h = DateFormat.is24HourFormat(context)
    val tickFormat = remember(is24h) { SimpleDateFormat(if (is24h) "HH:mm" else "h:mm", Locale.getDefault()) }
    val hoverFormat = remember(is24h) { SimpleDateFormat(if (is24h) "HH:mm:ss" else "h:mm:ss a", Locale.getDefault()) }
    val measurer = rememberTextMeasurer()
    var hoverX by remember { mutableStateOf<Float?>(null) }

    // Keep the time axis moving between readings.
    var now by remember { mutableDoubleStateOf(History.now()) }
    LaunchedEffect(revision) { now = History.now() }
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            now = History.now()
        }
    }

    val text = Tones.text
    val muted = Tones.muted
    val faint = Tones.faint
    val card = MaterialTheme.colorScheme.surfaceContainerHighest

    Canvas(
        Modifier
            .fillMaxWidth()
            .height(200.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    hoverX = down.position.x
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) break
                        hoverX = change.position.x
                        // Horizontal drags scrub the chart instead of scrolling the page.
                        if (abs(change.position.x - change.previousPosition.x) >
                            abs(change.position.y - change.previousPosition.y)
                        ) change.consume()
                    }
                    hoverX = null
                }
            },
    ) {
        val (_, seconds, tick) = range
        val start = now - seconds
        val data = history.series(seconds.toDouble(), now)
        val small = TextStyle(color = muted, fontSize = 11.sp)
        val labelH = measurer.measure("8", small).size.height

        val peak = (data.maxOfOrNull { max(it.powerIn, it.powerOut) } ?: 0.0).coerceAtLeast(50.0)
        val topW = niceMax(peak * 1.05)
        val labelW = measurer.measure("8888 W", small).size.width + 6.dp.toPx()
        val plot = Rect(labelW, 6.dp.toPx(), size.width - 4.dp.toPx(), size.height - labelH - 6.dp.toPx())

        fun xOf(t: Double) = (plot.left + (t - start) / seconds * plot.width).toFloat()
        fun yOf(w: Double) = (plot.bottom - min(w, topW) / topW * plot.height).toFloat()
        fun ySoc(s: Double) = (plot.bottom - s / 100 * plot.height).toFloat()

        // Grid: dashed lines at the top and middle, labels on the left.
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
        for (frac in listOf(1.0, 0.5)) {
            val y = (plot.bottom - frac * plot.height).toFloat()
            drawLine(faint, Offset(plot.left, y), Offset(plot.right, y), 1.dp.toPx(), pathEffect = dash)
            val l = measurer.measure(axisLabel(topW * frac), small)
            drawText(l, topLeft = Offset(labelW - 6.dp.toPx() - l.size.width, y - l.size.height / 2f))
        }
        drawLine(faint, Offset(plot.left, plot.bottom), Offset(plot.right, plot.bottom), 1.dp.toPx())

        // Time ticks.
        var t = ((start.toLong() / tick) + 1) * tick.toDouble()
        while (t < now) {
            val x = xOf(t)
            drawLine(faint, Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx(), pathEffect = dash)
            val l = measurer.measure(tickFormat.format(Date((t * 1000).toLong())), small)
            drawText(l, topLeft = Offset(x - l.size.width / 2f, plot.bottom + 3.dp.toPx()))
            t += tick
        }

        if (data.isEmpty()) {
            val l = measurer.measure("No data yet", TextStyle(color = muted, fontSize = 13.sp))
            drawText(l, topLeft = plot.center - Offset(l.size.width / 2f, l.size.height / 2f))
            return@Canvas
        }

        val maxGap = max(intervalSeconds * 4.0, if (seconds > 3600) 90.0 else 20.0)
        val segments = segments(data, maxGap)
        val lineStroke = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        clipRect(plot.left - 1, plot.top - 4, plot.right + 1, plot.bottom + 1) {
            for ((value, color) in listOf<Pair<(Sample) -> Double, Color>>(
                { s: Sample -> s.powerIn } to Accent.Green,
                { s: Sample -> s.powerOut } to Accent.Orange,
            )) {
                for (seg in segments) {
                    val line = Path()
                    seg.forEachIndexed { i, s ->
                        if (i == 0) line.moveTo(xOf(s.t), yOf(value(s))) else line.lineTo(xOf(s.t), yOf(value(s)))
                    }
                    val area = Path().apply {
                        addPath(line)
                        lineTo(xOf(seg.last().t), plot.bottom)
                        lineTo(xOf(seg.first().t), plot.bottom)
                        close()
                    }
                    drawPath(area, color.copy(alpha = 0.22f))
                    drawPath(line, color, style = lineStroke)
                }
            }
            for (seg in segments) {
                val line = Path()
                var started = false
                for (s in seg) {
                    val soc = s.soc ?: continue
                    if (!started) line.moveTo(xOf(s.t), ySoc(soc)) else line.lineTo(xOf(s.t), ySoc(soc))
                    started = true
                }
                drawPath(line, Accent.Blue, style = lineStroke)
            }
        }

        val hx = hoverX
        if (hx != null && hx >= plot.left && hx <= plot.right) {
            drawHover(hx, data, plot, start, seconds, ::xOf, measurer, hoverFormat, text, muted, card)
        }
    }
}

private fun segments(data: List<Sample>, maxGap: Double): List<List<Sample>> {
    val out = mutableListOf(mutableListOf(data[0]))
    for (i in 1 until data.size) {
        if (data[i].t - data[i - 1].t > maxGap) out.add(mutableListOf(data[i])) else out.last().add(data[i])
    }
    return out
}

private fun DrawScope.drawHover(
    hx: Float, data: List<Sample>, plot: Rect, start: Double, seconds: Int, xOf: (Double) -> Float,
    measurer: TextMeasurer, format: SimpleDateFormat, text: Color, muted: Color, card: Color,
) {
    val t = start + (hx - plot.left) / plot.width * seconds
    val s = data.minBy { abs(it.t - t) }
    val x = xOf(s.t)
    drawLine(muted, Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx())
    val lines = buildList {
        add(format.format(Date((s.t * 1000).toLong())))
        add("In ${formatPower(s.powerIn)}")
        add("Out ${formatPower(s.powerOut)}")
        s.soc?.let { add("Battery ${it.toInt()}%") }
    }
    val style = TextStyle(color = text, fontSize = 12.sp)
    val layouts = lines.map { measurer.measure(it, style) }
    val pad = 8.dp.toPx()
    val bw = layouts.maxOf { it.size.width } + 2 * pad
    val lineH = layouts[0].size.height
    val bh = lineH * layouts.size + pad
    val bx = if (x + pad + bw < plot.right) x + pad else x - pad - bw
    val top = plot.top + 4.dp.toPx()
    drawRoundRect(card, Offset(bx, top), Size(bw, bh), CornerRadius(6.dp.toPx()))
    layouts.forEachIndexed { i, l -> drawText(l, topLeft = Offset(bx + pad, top + pad / 2 + i * lineH)) }
}
