package dev.tersesquirrel.bluetti.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Fixed accents, as in the desktop app; neutrals follow the (dynamic) Material theme. */
object Accent {
    val Green = Color(0xFF3FC463)   // power in, battery
    val Orange = Color(0xFFF4A03F)  // power out
    val Blue = Color(0xFF5B8DEF)    // battery line in the chart
    val Red = Color(0xFFE5534B)     // low battery, errors
}

@Composable
fun BluettiTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Muted text, faint lines and raised surfaces derived from the text color. */
object Tones {
    val text: Color @Composable get() = MaterialTheme.colorScheme.onSurface
    val muted: Color @Composable get() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    val faint: Color @Composable get() =
        MaterialTheme.colorScheme.onSurface.copy(alpha = if (isSystemInDarkTheme()) 0.16f else 0.13f)
}
