package dev.tersesquirrel.bluetti.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tersesquirrel.bluetti.BluettiApp
import dev.tersesquirrel.bluetti.app
import dev.tersesquirrel.bluetti.ble.BluetoothProblem

enum class Screen { Dashboard, Settings, Details, Registers, Log, Licenses }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BluettiTheme { AppRoot(app) }
        }
    }
}

@Composable
private fun AppRoot(app: BluettiApp) {
    var screen by rememberSaveable { mutableStateOf(Screen.Dashboard) }
    val context = LocalContext.current
    var hasPermissions by remember { mutableStateOf(BluetoothProblem.hasPermissions(context)) }
    var askedOnce by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPermissions = BluetoothProblem.hasPermissions(context)
        if (hasPermissions) {
            app.monitor.clearBluetoothProblem()
            app.startIfNeeded()
        }
    }
    val requestPermissions = {
        askedOnce = true
        val perms = BluetoothProblem.PERMISSIONS.toMutableList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(perms.toTypedArray())
    }

    // Re-check when coming back (e.g. from the system's app settings).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasPermissions = BluetoothProblem.hasPermissions(context)
        if (hasPermissions) app.startIfNeeded()
    }
    LaunchedEffect(Unit) {
        if (!hasPermissions && !askedOnce) requestPermissions()
    }

    BackHandler(enabled = screen != Screen.Dashboard) {
        screen = if (screen == Screen.Settings) Screen.Dashboard else Screen.Settings
    }

    when (screen) {
        Screen.Dashboard -> DashboardScreen(
            app,
            onSettings = { screen = Screen.Settings },
            permissionCard = {
                if (!hasPermissions) PermissionCard(askedOnce, requestPermissions)
            },
        )
        Screen.Settings -> SettingsScreen(app, onBack = { screen = Screen.Dashboard }, onOpen = { screen = it })
        Screen.Details -> DetailsScreen(app, onBack = { screen = Screen.Settings })
        Screen.Registers -> RegistersScreen(app, onBack = { screen = Screen.Settings })
        Screen.Log -> LogScreen(app, onBack = { screen = Screen.Settings })
        Screen.Licenses -> LicensesScreen(onBack = { screen = Screen.Settings })
    }

    BluetoothDialog(app, requestPermissions)
}

@Composable
private fun PermissionCard(askedOnce: Boolean, request: () -> Unit) {
    val context = LocalContext.current
    Section(Modifier.padding(top = 8.dp)) {
        Text(BluetoothProblem.DENIED.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(BluetoothProblem.DENIED.advice, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        Row {
            Button(onClick = request) { Text("Allow") }
            if (askedOnce) {
                TextButton(onClick = { openAppSettings(context) }) { Text("App settings") }
            }
        }
    }
}

private fun openAppSettings(context: android.content.Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

/** Tell the user, once per problem, that Bluetooth is off or unusable. */
@Composable
private fun BluetoothDialog(app: BluettiApp, requestPermissions: () -> Unit) {
    val event by app.monitor.bluetooth.collectAsStateWithLifecycle()
    var dismissed by remember { mutableStateOf<Any?>(null) }
    val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        app.monitor.clearBluetoothProblem()
        app.refresh()
    }
    val e = event ?: return
    // The permission card already explains a missing permission.
    if (e.problem == BluetoothProblem.DENIED || dismissed === e) return

    AlertDialog(
        onDismissRequest = { dismissed = e },
        title = { Text(e.problem.title) },
        text = {
            Column {
                Text(e.problem.advice)
                if (e.retrying) {
                    Spacer(Modifier.height(8.dp))
                    Text("The app keeps checking and connects on its own once Bluetooth works.")
                }
            }
        },
        confirmButton = {
            if (e.problem == BluetoothProblem.OFF) {
                TextButton(onClick = {
                    dismissed = e
                    try {
                        enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    } catch (_: SecurityException) {
                        requestPermissions()
                    }
                }) { Text("Turn on") }
            } else {
                TextButton(onClick = {
                    dismissed = e
                    app.monitor.clearBluetoothProblem()
                    app.refresh()
                }) { Text("Try again") }
            }
        },
        dismissButton = { TextButton(onClick = { dismissed = e }) { Text("Close") } },
    )
}
