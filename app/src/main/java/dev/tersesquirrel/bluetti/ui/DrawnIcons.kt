package dev.tersesquirrel.bluetti.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Icons drawn in code (ported from the desktop app), so they scale and take any color. */
object DrawnIcons {
    private fun stroke(w: Float) = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round)

    fun DrawScope.sun(r: Rect, color: Color) {
        val c = r.center
        val s = r.width
        drawCircle(color, s * 0.17f, c)
        for (i in 0 until 8) {
            val a = i * PI / 4
            drawLine(
                color,
                Offset(c.x + cos(a).toFloat() * s * 0.30f, c.y + sin(a).toFloat() * s * 0.30f),
                Offset(c.x + cos(a).toFloat() * s * 0.42f, c.y + sin(a).toFloat() * s * 0.42f),
                strokeWidth = s * 0.075f, cap = StrokeCap.Round,
            )
        }
    }

    /** Mains plug lying sideways: two prongs left, body, cable right. */
    fun DrawScope.plug(r: Rect, color: Color) {
        val s = r.width
        val x = r.left
        val y = r.center.y
        val head = Path().apply {
            moveTo(x + s * 0.34f, y - s * 0.26f)
            lineTo(x + s * 0.52f, y - s * 0.26f)
            quadraticTo(x + s * 0.70f, y - s * 0.26f, x + s * 0.70f, y)
            quadraticTo(x + s * 0.70f, y + s * 0.26f, x + s * 0.52f, y + s * 0.26f)
            lineTo(x + s * 0.34f, y + s * 0.26f)
            close()
        }
        drawPath(head, color)
        val w = s * 0.085f
        drawLine(color, Offset(x + s * 0.12f, y - s * 0.12f), Offset(x + s * 0.34f, y - s * 0.12f), w, StrokeCap.Round)
        drawLine(color, Offset(x + s * 0.12f, y + s * 0.12f), Offset(x + s * 0.34f, y + s * 0.12f), w, StrokeCap.Round)
        drawLine(color, Offset(x + s * 0.70f, y), Offset(x + s * 0.92f, y), w, StrokeCap.Round)
    }

    /** USB plug standing up, cable down. */
    fun DrawScope.usb(r: Rect, color: Color) {
        val s = r.width
        val x = r.center.x
        val y = r.top
        drawRoundRect(
            color, Offset(x - s * 0.09f, y + s * 0.12f), Size(s * 0.18f, s * 0.18f),
            CornerRadius(s * 0.02f), style = stroke(s * 0.06f),
        )
        drawRoundRect(color, Offset(x - s * 0.13f, y + s * 0.30f), Size(s * 0.26f, s * 0.28f), CornerRadius(s * 0.05f))
        drawLine(color, Offset(x, y + s * 0.58f), Offset(x, y + s * 0.88f), s * 0.08f, StrokeCap.Round)
    }

    /** AC outlet face: a disc with two slots. */
    fun DrawScope.socket(r: Rect, color: Color, hole: Color) {
        val s = r.width
        val c = r.center
        drawCircle(color, s * 0.36f, c)
        for (dx in listOf(-0.13f, 0.13f)) {
            drawRoundRect(
                hole, Offset(c.x + dx * s - s * 0.045f, c.y - s * 0.11f), Size(s * 0.09f, s * 0.17f),
                CornerRadius(s * 0.04f),
            )
        }
        drawRoundRect(hole, Offset(c.x - s * 0.06f, c.y + s * 0.12f), Size(s * 0.12f, s * 0.07f), CornerRadius(s * 0.03f))
    }

    /** A generic portable power station: box, handle, screen, sockets. */
    fun DrawScope.station(r: Rect, color: Color, accent: Color) {
        val s = r.width
        val x = r.left
        val y = r.top
        val body = Rect(Offset(x + s * 0.06f, y + s * 0.24f), Size(s * 0.88f, s * 0.62f))
        drawRoundRect(color, body.topLeft, body.size, CornerRadius(s * 0.1f))
        drawRoundRect(
            color, Offset(x + s * 0.28f, y + s * 0.10f), Size(s * 0.44f, s * 0.2f),
            CornerRadius(s * 0.06f), style = stroke(s * 0.06f),
        )
        drawRoundRect(
            accent, Offset(body.left + s * 0.1f, body.top + s * 0.12f), Size(s * 0.3f, s * 0.18f),
            CornerRadius(s * 0.03f),
        )
        for (i in 0 until 3) {
            drawCircle(
                Color(1f, 1f, 1f, 0.67f), s * 0.035f,
                Offset(body.left + s * 0.55f + i * s * 0.1f, body.top + s * 0.21f),
            )
        }
        drawRect(accent, Offset(body.left, body.bottom - s * 0.16f), Size(body.width, s * 0.05f))
    }
}

@Composable
fun StationPicture(size: Dp, modifier: Modifier = Modifier) {
    val color = Tones.text.copy(alpha = 0.82f)
    Canvas(modifier.size(size)) {
        with(DrawnIcons) { station(Rect(Offset.Zero, this@Canvas.size), color, Accent.Orange) }
    }
}
