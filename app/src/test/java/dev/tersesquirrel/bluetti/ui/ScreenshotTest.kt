package dev.tersesquirrel.bluetti.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.tersesquirrel.bluetti.ble.FoundStation
import dev.tersesquirrel.bluetti.monitor.State
import dev.tersesquirrel.bluetti.monitor.Status
import dev.tersesquirrel.bluetti.protocol.Enums
import dev.tersesquirrel.bluetti.protocol.History
import dev.tersesquirrel.bluetti.protocol.Reading
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Renders the dashboard with sample readings to docs/screenshot-*.png for the README:
 *
 *     ./gradlew testDebugUnitTest --tests '*ScreenshotTest' -PrecordScreenshots --rerun
 *
 * Excluded from normal test runs (see app/build.gradle.kts). The real app uses the phone's dynamic colors; these
 * fixed schemes stand in for them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h940dp-xhdpi", application = Application::class)
class ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val light = lightColorScheme(
        primary = Color(0xFF3478F6),
        secondaryContainer = Color(0xFFD9E5FD),
        onSecondaryContainer = Color(0xFF0B2A5B),
        background = Color.White,
        surface = Color.White,
        surfaceContainer = Color(0xFFF2F3F5),
        surfaceContainerHighest = Color(0xFFE4E6EA),
        onSurface = Color(0xFF1B1C1E),
        outline = Color(0xFFB8BCC2),
    )

    private val dark = darkColorScheme(
        primary = Color(0xFF8AB4FF),
        onPrimary = Color(0xFF0A2350),
        secondaryContainer = Color(0xFF26354F),
        onSecondaryContainer = Color(0xFFD9E5FD),
        background = Color(0xFF121314),
        surface = Color(0xFF121314),
        surfaceContainer = Color(0xFF1E2022),
        surfaceContainerHighest = Color(0xFF2C2F33),
        onSurface = Color(0xFFE6E7E9),
        outline = Color(0xFF5A5F66),
    )

    @Test
    fun dashboardLight() = render(light, "screenshot-light.png")

    @Test
    @Config(qualifiers = "+night")
    fun dashboardDark() = render(dark, "screenshot-dark.png")

    private fun render(scheme: ColorScheme, fileName: String) {
        assumeTrue("set -PrecordScreenshots to render", System.getProperty("recordScreenshots") == "true")
        val state = DashboardState(
            status = Status(State.CONNECTED, "Connected to Elite 200 V2 (encrypted)"),
            reading = Reading(
                model = "Elite 200 V2",
                soc = 76.0,
                acIn = 0.0,
                dcIn = 412.0,
                acOut = 286.0,
                dcOut = 18.0,
                acOn = true,
                dcOn = true,
                gridVoltage = 0.0,
                extra = mapOf("ctrl_charging_mode" to Enums.ChargingMode.of(0)),
            ),
            station = FoundStation("Elite 200 V22400000000001", "Elite 200 V2", "00:00:00:00:00:00", -58, true),
            savedModel = "Elite 200 V2",
            switches = listOf("ctrl_ac", "ctrl_dc"),
            pending = emptySet(),
            chartRange = 1,
            interval = 3,
            scanning = false,
        )
        compose.mainClock.autoAdvance = false // the power-flow animation never idles
        compose.setContent {
            MaterialTheme(colorScheme = scheme) {
                DashboardContent(state, sampleHistory(), {}, {}, {}, {}, { _, _, _ -> })
            }
        }
        compose.mainClock.advanceTimeBy(1_300)
        // Draw the view directly: captureToImage waits for an idle frame, which never comes here.
        val view = compose.activity.findViewById<android.view.View>(android.R.id.content)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            canvas.drawColor(scheme.background.toArgb())
            view.draw(canvas)
        }
        val dir = File(System.getProperty("screenshotDir") ?: "docs").apply { mkdirs() }
        File(dir, fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** An hour of a sunny afternoon: solar rising and falling, a fridge cycling on AC. */
    private fun sampleHistory(): History {
        val h = History()
        val now = History.now()
        val rnd = Random(7)
        var soc = 64.0
        var t = now - 3600
        while (t <= now) {
            val f = (t - (now - 3600)) / 3600
            val solar = (330 + 120 * sin(f * PI * 0.9) + rnd.nextDouble(-6.0, 6.0)).coerceAtLeast(0.0)
            val fridge = if (((t / 600).toLong() % 3) == 0L) 0.0 else 190.0
            val out = 70 + fridge + rnd.nextDouble(-3.0, 3.0) + if (f > 0.8) 30 else 0
            soc = (soc + (solar - out) * 3 / 3600 / 2073.6 * 100).coerceIn(0.0, 100.0)
            h.add(solar, out, soc, t)
            t += 3
        }
        return h
    }
}
