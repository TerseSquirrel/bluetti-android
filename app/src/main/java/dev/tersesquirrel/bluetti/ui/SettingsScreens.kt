package dev.tersesquirrel.bluetti.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tersesquirrel.bluetti.BluettiApp
import dev.tersesquirrel.bluetti.BuildConfig
import dev.tersesquirrel.bluetti.monitor.State
import dev.tersesquirrel.bluetti.protocol.Devices
import dev.tersesquirrel.bluetti.protocol.formatValue

const val PROJECT_URL = "https://github.com/TerseSquirrel/bluetti-android"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubScreen(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = { actions() },
            )
        },
        content = content,
    )
}

@Composable
fun SettingsScreen(app: BluettiApp, onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val saved by app.prefs.station.collectAsStateWithLifecycle()
    val stations by app.monitor.stations.collectAsStateWithLifecycle()
    val scanning by app.monitor.scanning.collectAsStateWithLifecycle()
    val interval by app.prefs.interval.collectAsStateWithLifecycle()
    val autoConnect by app.prefs.autoConnect.collectAsStateWithLifecycle()
    val background by app.prefs.keepInBackground.collectAsStateWithLifecycle()
    val context = LocalContext.current

    SubScreen("Settings", onBack) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            item { Heading("Power station") }
            item {
                Section {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StationPicture(46.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            val s = saved
                            if (s != null) {
                                Text(
                                    if (s.model.isNotEmpty()) "Bluetti ${Devices.displayName(s.model)}" else s.name,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Hint("${s.name}\n${s.address}")
                            } else {
                                Text("No station selected", style = MaterialTheme.typography.titleMedium)
                                Hint("The first station found will be used")
                            }
                        }
                        OutlinedButton(onClick = { app.forget() }, enabled = saved != null) { Text("Forget") }
                    }
                }
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Heading("Nearby", Modifier.weight(1f))
                    if (scanning) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                    }
                    TextButton(onClick = { app.monitor.scan() }, enabled = !scanning) {
                        Text(if (scanning) "Scanning…" else "Scan")
                    }
                }
            }
            item {
                Section {
                    val list = stations
                    when {
                        list == null -> Hint("Tap Scan to look for power stations")
                        list.isEmpty() -> Hint("No power stations found. Is the station on and the BLUETTI app closed?")
                        else -> list.forEachIndexed { i, s ->
                            if (i > 0) HorizontalDivider(color = Tones.faint)
                            val current = saved?.address.equals(s.address, ignoreCase = true)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { app.useStation(s) }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Bluetti ${Devices.displayName(s.model)}", style = MaterialTheme.typography.bodyLarge)
                                    val enc = when (s.encrypted) { true -> " · encrypted"; false -> " · plain"; null -> "" }
                                    Hint("${s.name}\n${s.address} · ${s.rssi} dBm$enc")
                                }
                                if (current) Icon(Icons.Default.Check, "Current station", tint = Accent.Green)
                            }
                        }
                    }
                }
            }
            item {
                Hint(
                    "Tap a station to use it. The station accepts one Bluetooth connection at a time: " +
                        "close the BLUETTI app first.",
                    Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                )
            }

            item { Heading("Updates") }
            item {
                Section {
                    IntervalRow(interval, app::setInterval)
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Tones.faint)
                    SwitchRow("Connect to this station on start", null, autoConnect, app.prefs::setAutoConnect)
                }
            }

            item { Heading("Background") }
            item {
                Section {
                    SwitchRow(
                        "Keep watching in the background",
                        "Stays connected after you leave the app and shows battery level and power in a " +
                            "notification. Turn off to disconnect whenever the app is closed.",
                        background,
                        app.prefs::setKeepInBackground,
                    )
                }
            }

            item { Heading("Advanced") }
            item {
                Section {
                    NavRow("Details", "Every field the station reports") { onOpen(Screen.Details) }
                    HorizontalDivider(color = Tones.faint)
                    NavRow("Registers", "Read raw Modbus registers") { onOpen(Screen.Registers) }
                    HorizontalDivider(color = Tones.faint)
                    NavRow("Log", "Connection and Bluetooth traffic") { onOpen(Screen.Log) }
                }
            }

            item { Heading("About") }
            item {
                Section {
                    Text("Bluetti Monitor ${BuildConfig.VERSION_NAME}")
                    Spacer(Modifier.height(4.dp))
                    Hint(
                        "Unofficial, not affiliated with BLUETTI. Talks to the station directly over " +
                            "Bluetooth LE; no cloud, no account. GPL-2.0-or-later. A port of Bluetti Monitor for Linux, Windows and macOS."
                    )
                    TextButton(
                        onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PROJECT_URL))) },
                        contentPadding = PaddingValues(0.dp),
                    ) { Text(PROJECT_URL.removePrefix("https://")) }
                    HorizontalDivider(color = Tones.faint)
                    NavRow("Open-source licenses", "This app's license and the code it builds on") {
                        onOpen(Screen.Licenses)
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun IntervalRow(value: Int, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    val parsed = text.toIntOrNull()
    val valid = parsed != null && parsed in 1..300
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Update every", style = MaterialTheme.typography.bodyLarge)
            Hint("1 to 300 seconds")
        }
        OutlinedTextField(
            value = text,
            onValueChange = { new ->
                text = new.filter { it.isDigit() }.take(3)
                text.toIntOrNull()?.takeIf { it in 1..300 }?.let(onChange)
            },
            modifier = Modifier.width(96.dp),
            singleLine = true,
            isError = !valid,
            suffix = { Text("s") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
}

@Composable
private fun SwitchRow(title: String, description: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            description?.let { Hint(it) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun NavRow(title: String, description: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Hint(description)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Tones.muted)
    }
}

// ------------------------------------------------------------------ advanced

@Composable
fun DetailsScreen(app: BluettiApp, onBack: () -> Unit) {
    val reading by app.monitor.reading.collectAsStateWithLifecycle()
    val info by app.monitor.info.collectAsStateWithLifecycle()
    val rows = remember(reading, info) {
        val values = reading?.values()?.filterValues { it != null } ?: emptyMap()
        (values + info.filterValues { it != null && it != "" }).toSortedMap().toList()
    }
    SubScreen("Details", onBack) { padding ->
        if (rows.isEmpty()) {
            Hint("No readings yet. Connect to a station first.", Modifier.padding(padding).padding(16.dp))
            return@SubScreen
        }
        SelectionContainer(Modifier.padding(padding)) {
            LazyColumn(contentPadding = PaddingValues(16.dp)) {
                items(rows, key = { it.first }) { (key, value) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(key, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                        Spacer(Modifier.width(12.dp))
                        Text(formatValue(value), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    }
                    HorizontalDivider(color = Tones.faint)
                }
            }
        }
    }
}

@Composable
fun RegistersScreen(app: BluettiApp, onBack: () -> Unit) {
    val result by app.monitor.raw.collectAsStateWithLifecycle()
    val status by app.monitor.status.collectAsStateWithLifecycle()
    var start by rememberSaveable { mutableStateOf("100") }
    var count by rememberSaveable { mutableStateOf("50") }
    val s = start.toIntOrNull()?.takeIf { it in 0..65535 }
    val c = count.toIntOrNull()?.takeIf { it in 1..64 }

    SubScreen("Registers", onBack) { padding ->
        Column(Modifier.padding(padding).padding(horizontal = 16.dp).fillMaxSize()) {
            Hint("Read raw Modbus registers to explore what your model reports. Read-only: nothing is written to the station.")
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    start, { start = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f),
                    label = { Text("Start") }, singleLine = true, isError = s == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    count, { count = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f),
                    label = { Text("Count") }, singleLine = true, isError = c == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Button(
                    onClick = { app.monitor.readRaw(s!!, c!!) },
                    enabled = s != null && c != null && status.state == State.CONNECTED,
                ) { Text("Read") }
            }
            Spacer(Modifier.height(12.dp))
            val r = result
            when {
                r == null -> Hint(if (status.state == State.CONNECTED) "" else "Connect to a station first.")
                r.error != null -> Text("Register ${r.start}: Error: ${r.error}", color = Accent.Red)
                else -> {
                    val payload = r.payload!!
                    Row(Modifier.padding(vertical = 4.dp)) {
                        Cell("Register", true); Cell("Decimal", true); Cell("Hex", true); Cell("ASCII", true)
                    }
                    HorizontalDivider(color = Tones.faint)
                    SelectionContainer {
                        LazyColumn {
                            items(payload.size / 2) { i ->
                                val hi = payload[2 * i].toInt() and 0xFF
                                val lo = payload[2 * i + 1].toInt() and 0xFF
                                val value = (hi shl 8) or lo
                                val ascii = listOf(hi, lo).joinToString("") { b -> if (b in 32..126) b.toChar().toString() else "·" }
                                Row(Modifier.padding(vertical = 3.dp)) {
                                    Cell("${r.start + i}"); Cell("$value"); Cell("0x%04X".format(value)); Cell(ascii)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Cell(text: String, header: Boolean = false) {
    Text(
        text,
        Modifier.weight(1f),
        style = MaterialTheme.typography.bodyMedium,
        fontFamily = FontFamily.Monospace,
        fontWeight = if (header) FontWeight.Bold else FontWeight.Normal,
        color = if (header) Tones.muted else Tones.text,
    )
}

@Composable
fun LogScreen(app: BluettiApp, onBack: () -> Unit) {
    val log by app.monitor.log.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val listState = rememberLazyListState()
    LaunchedEffect(log.size) {
        if (log.isNotEmpty()) listState.scrollToItem(log.size - 1)
    }
    SubScreen(
        "Log", onBack,
        actions = {
            TextButton(onClick = {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Bluetti log", log.joinToString("\n")))
                Toast.makeText(context, "Log copied", Toast.LENGTH_SHORT).show()
            }) { Text("Copy") }
            IconButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, log.joinToString("\n"))
                context.startActivity(Intent.createChooser(send, "Share log"))
            }) { Icon(Icons.Default.Share, "Share log") }
        },
    ) { padding ->
        SelectionContainer(Modifier.padding(padding)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().horizontalScroll(rememberScrollState()),
                contentPadding = PaddingValues(12.dp),
            ) {
                itemsIndexed(log) { _, line ->
                    Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, softWrap = false)
                }
            }
        }
    }
}
