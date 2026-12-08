package dev.tersesquirrel.bluetti

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.tersesquirrel.bluetti.ble.BluetoothProblem
import dev.tersesquirrel.bluetti.ble.FoundStation
import dev.tersesquirrel.bluetti.monitor.MonitorService
import dev.tersesquirrel.bluetti.monitor.Notifications
import dev.tersesquirrel.bluetti.monitor.Prefs
import dev.tersesquirrel.bluetti.monitor.SavedStation
import dev.tersesquirrel.bluetti.monitor.State
import dev.tersesquirrel.bluetti.monitor.StationMonitor
import dev.tersesquirrel.bluetti.protocol.History
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * Application-wide state: settings, history and the station monitor. The
 * station keeps being watched while the app is in the background (if enabled),
 * the way the desktop app keeps running in the system tray.
 */
class BluettiApp : Application() {
    lateinit var prefs: Prefs; private set
    lateinit var history: History; private set
    lateinit var monitor: StationMonitor; private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** No station saved: use the first one a scan finds. */
    private var pickFirst = false

    /** Disconnected because the app went to the background with background monitoring off. */
    private var pausedInBackground = false

    private val _foreground = MutableStateFlow(false)
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    /** Output switches waiting for the station to confirm a change. */
    private val _pendingSwitches = MutableStateFlow<Set<String>>(emptySet())
    val pendingSwitches: StateFlow<Set<String>> = _pendingSwitches.asStateFlow()

    private var started = false

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        history = History(File(filesDir, "history.txt"))
        monitor = StationMonitor(this, prefs.interval.value)
        pickFirst = prefs.station.value == null
        Notifications.createChannels(this)

        appScope.launch {
            monitor.reading.filterNotNull().collect { r -> history.add(r.totalIn, r.totalOut, r.soc) }
        }
        appScope.launch {
            monitor.stations.filterNotNull().collect { stations ->
                val state = monitor.status.value.state
                if (pickFirst && stations.isNotEmpty() && state in setOf(State.IDLE, State.SCANNING, State.ERROR)) {
                    useStation(stations.first())
                }
            }
        }
        appScope.launch {
            // Remember the model and encryption flag of the station we connected to.
            monitor.station.filterNotNull().collect { s ->
                val saved = prefs.station.value
                if (saved != null && saved.address.equals(s.address, ignoreCase = true)) {
                    prefs.setStation(SavedStation(s.address, s.name, s.model, s.encrypted ?: saved.encrypted))
                }
            }
        }
        appScope.launch {
            monitor.writes.collect { w -> _pendingSwitches.update { it - w.field } }
        }
        appScope.launch {
            combine(monitor.wantConnected, prefs.keepInBackground) { want, bg -> want && bg }
                .distinctUntilChanged()
                .collect { if (it) MonitorService.start(this@BluettiApp) }
        }
        appScope.launch {
            monitor.bluetooth.filterNotNull().collect { event ->
                // In the background a notification stands in for the in-app dialog.
                if (!_foreground.value) Notifications.showBluetoothProblem(this@BluettiApp, event.problem)
            }
        }
        appScope.launch {
            while (true) {
                delay(5 * 60 * 1000L)
                saveHistory()
            }
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                _foreground.value = true
                Notifications.cancelBluetoothProblem(this@BluettiApp)
                if (pausedInBackground) {
                    pausedInBackground = false
                    refresh()
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                _foreground.value = false
                saveHistory()
                if (!prefs.keepInBackground.value && monitor.wantConnected.value) {
                    pausedInBackground = true
                    monitor.disconnect()
                }
            }
        })

        // Retry right away when Bluetooth comes back on.
        ContextCompat.registerReceiver(
            this,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON) {
                        monitor.pollNow()
                    }
                }
            },
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** First start with permissions granted: connect to the saved station, or scan. */
    fun startIfNeeded() {
        if (started) return
        if (!BluetoothProblem.hasPermissions(this)) return
        started = true
        val saved = prefs.station.value
        if (saved != null && prefs.autoConnect.value) monitor.connect(saved.address) else monitor.scan()
    }

    fun useStation(station: FoundStation) {
        prefs.setStation(SavedStation(station.address, station.name, station.model, station.encrypted))
        pickFirst = false
        monitor.connect(station)
    }

    fun forget() {
        prefs.setStation(null)
        pickFirst = true
        monitor.forgetStation()
        monitor.scan()
    }

    /** Poll now if connected, else reconnect to the saved station, else scan. */
    fun refresh() {
        val saved = prefs.station.value
        when {
            monitor.status.value.state == State.CONNECTED -> monitor.pollNow()
            saved != null -> monitor.connect(saved.address)
            else -> monitor.scan()
        }
    }

    fun setInterval(seconds: Int) {
        prefs.setInterval(seconds)
        monitor.intervalSeconds = prefs.interval.value
    }

    fun setSwitch(field: String, on: Boolean) {
        _pendingSwitches.update { it + field }
        monitor.setSwitch(field, on)
    }

    /** Stop watching the station (the desktop app's Quit). */
    fun stopMonitoring() {
        pausedInBackground = false
        monitor.disconnect()
        saveHistory()
    }

    fun saveHistory() {
        appScope.launch(Dispatchers.IO) {
            try {
                history.save()
            } catch (e: Exception) {
                monitor.log("Could not save history: ${e.message}")
            }
        }
    }
}

val Context.app: BluettiApp get() = applicationContext as BluettiApp
