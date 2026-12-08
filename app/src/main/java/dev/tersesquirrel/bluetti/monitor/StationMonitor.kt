package dev.tersesquirrel.bluetti.monitor

import android.content.Context
import dev.tersesquirrel.bluetti.ble.BluetoothProblem
import dev.tersesquirrel.bluetti.ble.BluetoothUnavailable
import dev.tersesquirrel.bluetti.ble.FoundStation
import dev.tersesquirrel.bluetti.ble.GattTransport
import dev.tersesquirrel.bluetti.ble.Scanner
import dev.tersesquirrel.bluetti.protocol.DeviceProfile
import dev.tersesquirrel.bluetti.protocol.Devices
import dev.tersesquirrel.bluetti.protocol.Reading
import dev.tersesquirrel.bluetti.protocol.STATIC_FIELDS
import dev.tersesquirrel.bluetti.protocol.StationClient
import dev.tersesquirrel.bluetti.protocol.StationError
import dev.tersesquirrel.bluetti.protocol.planReads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class State { IDLE, SCANNING, CONNECTING, CONNECTED, RECONNECTING, ERROR }

data class Status(val state: State, val message: String)

/** A problem with Bluetooth, and whether the monitor keeps retrying on its own. */
data class BluetoothEvent(val problem: BluetoothProblem, val retrying: Boolean)

data class WriteResult(val field: String, val ok: Boolean, val message: String)

/** Result of a raw register read: payload or error message. */
data class RawResult(val start: Int, val count: Int, val payload: ByteArray?, val error: String?)

/**
 * Connects to a station, polls it and reconnects when the link drops.
 *
 * All work runs on one single-threaded dispatcher; the UI and the foreground
 * service observe the state flows and call the public (thread-safe) methods.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StationMonitor(private val context: Context, interval: Int = 3) {
    private val confined = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + confined)
    private val scanner = Scanner(context)

    @Volatile var intervalSeconds: Int = interval

    private val _status = MutableStateFlow(Status(State.IDLE, "Not connected"))
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _station = MutableStateFlow<FoundStation?>(null)
    val station: StateFlow<FoundStation?> = _station.asStateFlow()

    private val _stations = MutableStateFlow<List<FoundStation>?>(null)
    val stations: StateFlow<List<FoundStation>?> = _stations.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _reading = MutableStateFlow<Reading?>(null)
    val reading: StateFlow<Reading?> = _reading.asStateFlow()

    private val _info = MutableStateFlow<Map<String, Any?>>(emptyMap())
    val info: StateFlow<Map<String, Any?>> = _info.asStateFlow()

    private val _switches = MutableStateFlow<List<String>>(emptyList())
    val switches: StateFlow<List<String>> = _switches.asStateFlow()

    private val _raw = MutableStateFlow<RawResult?>(null)
    val raw: StateFlow<RawResult?> = _raw.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val _writes = MutableSharedFlow<WriteResult>(extraBufferCapacity = 8)
    val writes: SharedFlow<WriteResult> = _writes.asSharedFlow()

    private val _bluetooth = MutableStateFlow<BluetoothEvent?>(null)
    val bluetooth: StateFlow<BluetoothEvent?> = _bluetooth.asStateFlow()

    private val _wantConnected = MutableStateFlow(false)
    val wantConnected: StateFlow<Boolean> = _wantConnected.asStateFlow()

    private var client: StationClient? = null
    private var device: DeviceProfile? = null
    private var pollJob: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private val state get() = _status.value.state
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    // ------------------------------------------------------------ public API

    fun scan(seconds: Double = 8.0) {
        scope.launch { doScan(seconds) }
    }

    fun connect(station: FoundStation) {
        scope.launch { doConnect(station, station.address) }
    }

    fun connect(address: String) {
        scope.launch { doConnect(null, address) }
    }

    fun disconnect() {
        scope.launch { doDisconnect() }
    }

    fun setSwitch(field: String, on: Boolean) {
        scope.launch { doSetSwitch(field, on) }
    }

    fun readRaw(start: Int, count: Int) {
        scope.launch { doReadRaw(start, count) }
    }

    /** Poll now, or retry now while waiting for Bluetooth. */
    fun pollNow() {
        wake.trySend(Unit)
    }

    /** Forget a reported Bluetooth problem so it is reported again if it persists. */
    fun clearBluetoothProblem() {
        _bluetooth.value = null
    }

    fun log(message: String) {
        val line = "${timeFormat.format(Date())}  $message"
        _log.update { (if (it.size >= LOG_LINES) it.drop(it.size - LOG_LINES + 1) else it) + line }
    }

    // -------------------------------------------------------------- internals

    private fun setState(state: State, message: String = "") {
        _status.value = Status(state, message)
    }

    private fun bluetoothDown(problem: BluetoothProblem, retrying: Boolean) {
        setState(State.ERROR, if (retrying) "${problem.title}. Waiting for Bluetooth…" else "${problem.title}.")
        if (_bluetooth.value?.problem != problem) {
            log("Bluetooth unavailable: ${problem.name}")
            _bluetooth.value = BluetoothEvent(problem, retrying)
        }
    }

    private fun bluetoothUp() {
        if (_bluetooth.value != null) {
            log("Bluetooth is available again")
            _bluetooth.value = null
        }
    }

    /** Sleep, but wake early on [pollNow]. */
    private suspend fun nap(millis: Long) {
        withTimeoutOrNull(millis) { wake.receive() }
    }

    private suspend fun doScan(seconds: Double) {
        if (_scanning.value) return
        _scanning.value = true
        if (state !in setOf(State.CONNECTED, State.CONNECTING, State.RECONNECTING)) {
            setState(State.SCANNING, "Scanning for Bluetti stations…")
        }
        log("Scanning…")
        try {
            val found = try {
                scanner.scan(seconds)
            } catch (e: BluetoothUnavailable) {
                bluetoothDown(e.problem, retrying = false)
                return
            } catch (e: StationError) {
                log("Scan failed: ${e.message}")
                setState(State.ERROR, e.message ?: "Bluetooth scan failed")
                return
            } catch (e: SecurityException) {
                bluetoothDown(BluetoothProblem.DENIED, retrying = false)
                return
            }
            bluetoothUp()
            log("Found ${found.size} station(s)")
            _stations.value = found
            if (state == State.SCANNING) {
                setState(State.IDLE, if (found.isNotEmpty()) "Pick a station to connect" else "No Bluetti station found")
            }
        } finally {
            _scanning.value = false
        }
    }

    private suspend fun doConnect(station: FoundStation?, address: String) {
        doDisconnect()
        _wantConnected.value = true
        pollJob = scope.launch { run(station, address) }
    }

    private suspend fun doDisconnect() {
        _wantConnected.value = false
        pollJob?.let {
            pollJob = null
            it.cancel()
            it.join()
        }
        closeClient()
        if (state !in setOf(State.IDLE, State.SCANNING)) setState(State.IDLE, "Disconnected")
    }

    private suspend fun closeClient() {
        val c = client ?: return
        client = null
        withContext(NonCancellable) {
            try {
                c.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /** Scan for the station at [address], waiting while Bluetooth is unusable. */
    private suspend fun resolve(address: String): FoundStation? {
        while (_wantConnected.value) {
            setState(State.CONNECTING, "Looking for your station…")
            val found = try {
                scanner.find(address)
            } catch (e: BluetoothUnavailable) {
                bluetoothDown(e.problem, retrying = true)
                nap(BLUETOOTH_RETRY_MS)
                continue
            } catch (e: StationError) {
                log("Scan failed: ${e.message}")
                setState(State.ERROR, e.message ?: "Bluetooth scan failed")
                nap(BLUETOOTH_RETRY_MS)
                continue
            }
            bluetoothUp()
            if (found == null) {
                log("Station $address not found")
                setState(
                    State.ERROR,
                    "Can't find your station. Make sure it's on, in range, and not connected to the BLUETTI app.",
                )
                _wantConnected.value = false
            }
            return found
        }
        return null
    }

    private fun use(station: FoundStation): Boolean {
        _station.value = station
        device = Devices.build(station.model)
        if (device == null) {
            setState(State.ERROR, "Unsupported model ${station.model}")
            _wantConnected.value = false
            return false
        }
        return true
    }

    private suspend fun run(target: FoundStation?, address: String) {
        try {
            runStation(target, address)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Internal error: $e")
            setState(State.ERROR, "Error: ${e.message}")
        }
    }

    /** Connect, poll until told to stop, reconnect with backoff on failure. */
    private suspend fun runStation(target: FoundStation?, address: String) {
        var station = target
        var backoff = 3_000L
        var first = true
        while (_wantConnected.value) {
            if (station == null) {
                station = resolve(address) ?: return
            }
            if (_station.value != station || device == null) {
                if (!use(station)) return
            }
            val name = Devices.displayName(station.model)
            setState(if (first) State.CONNECTING else State.RECONNECTING, "Connecting to $name…")
            val c = StationClient(
                GattTransport(context, station.address),
                encryptedHint = station.encrypted,
                onDisconnect = { pollNow() },
                log = ::log,
            )
            try {
                c.connect()
            } catch (e: BluetoothUnavailable) {
                bluetoothDown(e.problem, retrying = true)
                nap(BLUETOOTH_RETRY_MS)
                station = null // the adapter's view of the device may be stale; find it again
                continue
            } catch (e: StationError) {
                log(e.message ?: "Connect failed")
                setState(State.RECONNECTING, "${e.message} Retrying in ${backoff / 1000} s…")
                nap(backoff)
                backoff = minOf(backoff * 2, 60_000)
                first = false
                continue
            } catch (e: SecurityException) {
                bluetoothDown(BluetoothProblem.DENIED, retrying = true)
                nap(BLUETOOTH_RETRY_MS)
                continue
            }
            client = c
            bluetoothUp()
            backoff = 3_000L
            first = false
            _switches.value = device!!.switchFields.map { it.name }
            setState(State.CONNECTED, "Connected to $name${if (c.isEncrypted) " (encrypted)" else ""}")
            readStatic(c)
            try {
                pollLoop(c)
            } catch (e: StationError) {
                log("Polling stopped: ${e.message}")
            }
            closeClient()
            _switches.value = emptyList()
            if (_wantConnected.value) {
                setState(State.RECONNECTING, "Connection lost, reconnecting…")
                delay(2_000)
            }
        }
    }

    private suspend fun readStatic(c: StationClient) {
        val d = device ?: return
        val info = LinkedHashMap<String, Any?>()
        for (f in d.fields) {
            if (f.name !in STATIC_FIELDS) continue
            try {
                info.putAll(d.parse(f.address, c.read(f.address, f.size)))
            } catch (e: StationError) {
                log("Could not read ${f.name}: ${e.message}")
            }
        }
        if (info.isNotEmpty()) _info.value = info
    }

    private suspend fun pollLoop(c: StationClient) {
        val d = device ?: return
        val model = _station.value?.model ?: return
        val reads = planReads(d)
        var failures = 0
        while (_wantConnected.value) {
            if (!c.isConnected) return
            val values = LinkedHashMap<String, Any?>()
            var ok = false
            for ((start, count) in reads) {
                val payload = try {
                    c.read(start, count)
                } catch (e: StationError) {
                    log("Read $start+$count failed: ${e.message}")
                    if (!c.isConnected) return
                    continue
                }
                ok = true
                values.putAll(d.parse(start, payload))
            }
            if (ok) {
                failures = 0
                _reading.value = Reading.fromValues(model, values)
            } else if (++failures >= 3) {
                throw StationError("station stopped answering")
            }
            nap(intervalSeconds * 1000L)
        }
    }

    private suspend fun doSetSwitch(field: String, on: Boolean) {
        val c = client
        val d = device
        if (c == null || d == null) {
            _writes.emit(WriteResult(field, false, "Not connected"))
            return
        }
        val cmd = d.buildWriteCommand(field, on)
        if (cmd == null) {
            _writes.emit(WriteResult(field, false, "$field is not writable on this model"))
            return
        }
        log("Setting $field -> ${if (on) "on" else "off"}")
        try {
            c.write(cmd.address, cmd.value)
        } catch (e: StationError) {
            _writes.emit(WriteResult(field, false, e.message ?: "Write failed"))
            return
        }
        _writes.emit(WriteResult(field, true, ""))
        delay(500)
        pollNow()
    }

    private suspend fun doReadRaw(start: Int, count: Int) {
        val c = client
        if (c == null) {
            _raw.value = RawResult(start, count, null, "Not connected")
            return
        }
        _raw.value = try {
            RawResult(start, count, c.read(start, count), null)
        } catch (e: StationError) {
            RawResult(start, count, null, e.message)
        }
    }

    /** Clear what belonged to the forgotten station. */
    fun forgetStation() {
        scope.launch {
            doDisconnect()
            _station.value = null
            device = null
            _reading.value = null
            _info.value = emptyMap()
        }
    }

    companion object {
        const val BLUETOOTH_RETRY_MS = 5_000L
        const val LOG_LINES = 5000
    }
}
