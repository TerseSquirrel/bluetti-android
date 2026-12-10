package dev.tersesquirrel.bluetti.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One component and the bundled license file that covers it (from the repository root). */
private data class LicenseEntry(val name: String, val license: String, val description: String, val file: String)

private val ENTRIES = listOf(
    LicenseEntry(
        "Bluetti Monitor",
        "GPL-2.0-or-later",
        "This app. A port of Bluetti Monitor for Linux, Windows and macOS; portions derived from bluetti-mac.",
        "LICENSE",
    ),
    LicenseEntry(
        "bluetti-bt-lib and bluetti_mqtt",
        "MIT",
        "Register maps and the encryption handshake, ported to Kotlin.",
        "NOTICE",
    ),
    LicenseEntry(
        "AndroidX, Jetpack Compose, Material 3, Kotlin, kotlinx.coroutines",
        "Apache-2.0",
        "Libraries the app is built with.",
        "LICENSE-APACHE-2.0.txt",
    ),
)

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf<String?>(null) }

    SubScreen("Open-source licenses", onBack) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            items(ENTRIES, key = { it.file }) { entry ->
                val expanded = open == entry.file
                Section(Modifier.padding(vertical = 6.dp)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { open = if (expanded) null else entry.file }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.titleSmall)
                            Text(entry.license, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                            Hint(entry.description)
                        }
                        Icon(
                            if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                            if (expanded) "Hide license" else "Show license",
                            tint = Tones.muted,
                        )
                    }
                    if (expanded) {
                        val text = remember(entry.file) {
                            try {
                                context.assets.open("licenses/${entry.file}").bufferedReader().use { it.readText() }
                            } catch (e: java.io.IOException) {
                                "The license file is missing from this build: ${entry.file}"
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        SelectionContainer {
                            Text(
                                text,
                                Modifier.horizontalScroll(rememberScrollState()),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}
