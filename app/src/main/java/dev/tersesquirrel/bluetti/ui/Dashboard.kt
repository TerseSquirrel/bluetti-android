package dev.tersesquirrel.bluetti.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tersesquirrel.bluetti.BluettiApp
import dev.tersesquirrel.bluetti.ble.FoundStation
import dev.tersesquirrel.bluetti.monitor.State
import dev.tersesquirrel.bluetti.monitor.Status
import dev.tersesquirrel.bluetti.protocol.History
import dev.tersesquirrel.bluetti.protocol.Reading
import dev.tersesquirrel.bluetti.protocol.Devices
import dev.tersesquirrel.bluetti.protocol.EnumValue
import dev.tersesquirrel.bluetti.protocol.enumText
import kotlinx.coroutines.delay

private val OUTPUTS = listOf("ctrl_ac" to "AC output", "ctrl_dc" to "DC / USB output")

private val AC_MODES = mapOf(
    "STOP" to "Off",
    "INVERTER_OUTPUT" to "Inverter (from battery)",
    "BYPASS_OUTPUT_C" to "Grid passthrough",
    "BYPASS_OUTPUT_D" to "Grid passthrough",
    "LOAD_MATCHING" to "Load matching",
)

/** Short footer text while not connected; the header shows the full message. */
private fun footerStatus(state: State) = when (state) {
    State.SCANNING -> "Scanning…"
    State.CONNECTING -> "Connecting…"
    State.RECONNECTING -> "Reconnecting…"
    else -> "Not connected"
}

/** Everything the dashboard shows, so it can also be rendered without a live station. */
data class DashboardState(
    val status: Status,
    val reading: Reading?,
    val station: FoundStation?,
    val savedModel: String?,
    val switches: List<String>,
    val pending: Set<String>,
    val chartRange: Int,
    val interval: Int,
    val scanning: Boolean,
)

@Composable
fun DashboardScreen(app: BluettiApp, onSettings: () -> Unit, permissionCard: @Composable () -> Unit) {
    val monitor = app.monitor
    val status by monitor.status.collectAsStateWithLifecycle()
    val reading by monitor.reading.collectAsStateWithLifecycle()
    val station by monitor.station.collectAsStateWithLifecycle()
    val saved by app.prefs.station.collectAsStateWithLifecycle()
    val switches by monitor.switches.collectAsStateWithLifecycle()
    val pending by app.pendingSwitches.collectAsStateWithLifecycle()
    val chartRange by app.prefs.chartRange.collectAsStateWithLifecycle()
    val interval by app.prefs.interval.collectAsStateWithLifecycle()
    val scanning by monitor.scanning.collectAsStateWithLifecycle()

    var confirmOff by remember { mutableStateOf<Pair<String, String>?>(null) }
    var writeError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        monitor.writes.collect { if (!it.ok) writeError = it.message }
    }

    DashboardContent(
        state = DashboardState(
            status, reading, station, saved?.model?.takeIf { it.isNotEmpty() },
            switches, pending, chartRange, interval, scanning,
        ),
        history = app.history,
        onSettings = onSettings,
        onRefresh = app::refresh,
        onStop = app::stopMonitoring,
        onChartRange = app.prefs::setChartRange,
        onSwitch = { field, label, on -> if (on) app.setSwitch(field, true) else confirmOff = field to label },
        permissionCard = permissionCard,
    )

    confirmOff?.let { (field, label) ->
        AlertDialog(
            onDismissRequest = { confirmOff = null },
            title = { Text("Turn off?") },
            text = { Text("Turn off $label? Anything plugged into it loses power.") },
            confirmButton = {
                TextButton(onClick = { confirmOff = null; app.setSwitch(field, false) }) { Text("Turn off") }
            },
            dismissButton = { TextButton(onClick = { confirmOff = null }) { Text("Cancel") } },
        )
    }

    writeError?.let { message ->
        AlertDialog(
            onDismissRequest = { writeError = null },
            title = { Text("Could not switch") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { writeError = null }) { Text("OK") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardContent(
    state: DashboardState,
    history: History,
    onSettings: () -> Unit,
    onRefresh: () -> Unit,
    onStop: () -> Unit,
    onChartRange: (Int) -> Unit,
    onSwitch: (field: String, label: String, on: Boolean) -> Unit,
    permissionCard: @Composable () -> Unit = {},
) {
    val status = state.status
    val reading = state.reading
    val station = state.station
    val switches = state.switches
    val pending = state.pending
    val chartRange = state.chartRange
    val interval = state.interval
    val scanning = state.scanning
    val connected = status.state == State.CONNECTED
    val model = station?.model ?: state.savedModel
    var menu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StationPicture(40.dp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                if (model != null) "Bluetti ${Devices.displayName(model)}" else "Bluetti Monitor",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val st = station
                            val subtitle = if (connected && st != null) {
                                st.name + if (st.encrypted == true) " · encrypted" else ""
                            } else status.message.ifEmpty { "Not connected" }
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = Tones.muted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Refresh now") },
                            leadingIcon = { Icon(Icons.Default.Refresh, null) },
                            onClick = { menu = false; onRefresh() },
                        )
                        DropdownMenuItem(
                            text = { Text(if (connected) "Disconnect" else "Stop") },
                            onClick = { menu = false; onStop() },
                        )
                    }
                },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = scanning,
            onRefresh = onRefresh,
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                permissionCard()
                Spacer(Modifier.height(8.dp))
                PowerFlow(reading, connected)
                Spacer(Modifier.height(16.dp))
                Section {
                    HistoryChart(
                        history = history,
                        rangeIndex = chartRange,
                        onRangeChange = onChartRange,
                        intervalSeconds = interval,
                        revision = reading,
                    )
                }

                val r = reading
                val infoRows = buildList {
                    (r?.extra?.get("ac_output_mode") as? EnumValue)?.let { add("AC mode" to (AC_MODES[it.name] ?: enumText(it.name))) }
                    (r?.extra?.get("ctrl_charging_mode") as? EnumValue)?.let { add("Charging mode" to enumText(it.name)) }
                }
                if (infoRows.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Section {
                        infoRows.forEach { (label, value) ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text(label, Modifier.weight(1f))
                                Text(value, color = Tones.muted)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Section {
                    val values = r?.values() ?: emptyMap()
                    OUTPUTS.forEachIndexed { i, (field, label) ->
                        if (i > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Tones.faint)
                        val available = connected && field in switches
                        val state = values[field] as? Boolean
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                label,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (available) Tones.text else Tones.muted,
                            )
                            Switch(
                                checked = state == true,
                                enabled = available && state != null && field !in pending,
                                onCheckedChange = { on ->
                                    onSwitch(field, label, on)
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Footer(status.state, r?.updated)
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun Footer(state: State, updated: Long?) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val color = when (state) {
        State.CONNECTED -> Accent.Green
        State.CONNECTING, State.RECONNECTING, State.SCANNING -> Accent.Orange
        State.ERROR -> Accent.Red
        State.IDLE -> Tones.muted
    }
    val text = if (state == State.CONNECTED && updated != null) {
        val ago = ((now - updated) / 1000).coerceAtLeast(0)
        when {
            ago < 2 -> "Updated just now"
            ago < 120 -> "Updated $ago s ago"
            else -> "Updated ${ago / 60} min ago"
        }
    } else footerStatus(state)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Spacer(Modifier.size(10.dp).background(color, CircleShape))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Tones.muted)
    }
}
