package dev.tersesquirrel.bluetti.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import dev.tersesquirrel.bluetti.protocol.Devices
import dev.tersesquirrel.bluetti.protocol.StationError
import dev.tersesquirrel.bluetti.protocol.encryptedFromAdvert
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

data class FoundStation(
    val name: String,
    val model: String,
    val address: String,
    val rssi: Int,
    val encrypted: Boolean?,
)

/** BLE scan for Bluetti power stations. */
@SuppressLint("MissingPermission") // checked by BluetoothProblem.current()
class Scanner(private val context: Context) {

    private fun scanner() = run {
        BluetoothProblem.current(context)?.let { throw BluetoothUnavailable(it) }
        context.getSystemService(BluetoothManager::class.java).adapter.bluetoothLeScanner
            ?: throw BluetoothUnavailable(BluetoothProblem.OFF)
    }

    /** All Bluetti stations seen within [seconds], strongest signal first. */
    suspend fun scan(seconds: Double = 8.0): List<FoundStation> {
        val le = scanner()
        val found = LinkedHashMap<String, FoundStation>()
        val failed = CompletableDeferred<Int>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                station(result)?.let { synchronized(found) { found[it.address] = it } }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(0, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                failed.complete(errorCode)
            }
        }
        le.startScan(null, settings(), callback)
        try {
            val code = withTimeoutOrNull((seconds * 1000).toLong()) { failed.await() }
            if (code != null) throw StationError(scanError(code))
        } finally {
            stop(callback)
        }
        return synchronized(found) { found.values.sortedByDescending { it.rssi } }
    }

    /**
     * Look for one station by MAC address. The scan is filtered by address, so it
     * also works with the screen off (Android drops unfiltered background scans).
     */
    suspend fun find(address: String, seconds: Double = 10.0): FoundStation? {
        val le = scanner()
        val result = CompletableDeferred<FoundStation?>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                if (r.device.address.equals(address, ignoreCase = true)) {
                    station(r)?.let { result.complete(it) }
                }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(0, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                result.completeExceptionally(StationError(scanError(errorCode)))
            }
        }
        val filter = ScanFilter.Builder().setDeviceAddress(address.uppercase()).build()
        le.startScan(listOf(filter), settings(), callback)
        return try {
            withTimeoutOrNull((seconds * 1000).toLong()) { result.await() }
        } finally {
            stop(callback)
            delay(100) // let the stack settle before connecting
        }
    }

    private fun stop(callback: ScanCallback) {
        try {
            context.getSystemService(BluetoothManager::class.java).adapter.bluetoothLeScanner?.stopScan(callback)
        } catch (_: Exception) {
            // Bluetooth turned off meanwhile.
        }
    }

    private fun settings() = ScanSettings.Builder()
        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        .build()

    private fun station(r: ScanResult): FoundStation? {
        val name = r.scanRecord?.deviceName ?: r.device.name ?: return null
        val model = Devices.modelFromName(name) ?: return null
        val manufacturer = buildMap {
            val data = r.scanRecord?.manufacturerSpecificData ?: return@buildMap
            for (i in 0 until data.size()) put(data.keyAt(i), data.valueAt(i))
        }
        return FoundStation(name, model, r.device.address, r.rssi, encryptedFromAdvert(manufacturer))
    }

    private fun scanError(code: Int) = when (code) {
        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED ->
            "Bluetooth scan failed (too many scans). Wait a few seconds and try again."
        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "This device can't scan for Bluetooth LE."
        else -> "Bluetooth scan failed (code $code)"
    }
}
