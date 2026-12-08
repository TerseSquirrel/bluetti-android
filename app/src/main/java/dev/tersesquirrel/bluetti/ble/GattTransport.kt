package dev.tersesquirrel.bluetti.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import dev.tersesquirrel.bluetti.protocol.StationError
import dev.tersesquirrel.bluetti.protocol.StationTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Android GATT link to a station. Android allows one GATT operation at a time,
 * so each one waits for its callback before the next starts.
 */
@SuppressLint("MissingPermission") // checked by BluetoothProblem.current()
class GattTransport(private val context: Context, private val address: String) : StationTransport {

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val ops = Mutex()

    @Volatile private var connected = false
    @Volatile private var opened = false
    private var connectResult = CompletableDeferred<Unit>()
    private var servicesResult = CompletableDeferred<Int>()
    private var mtuResult = CompletableDeferred<Int>()
    @Volatile private var opResult: CompletableDeferred<Int>? = null

    private var onNotify: (ByteArray) -> Unit = {}
    private var onDisconnect: () -> Unit = {}

    override val isConnected: Boolean get() = connected

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true
                connectResult.complete(Unit)
                return
            }
            if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                val wasOpen = opened
                connected = false
                opened = false
                connectResult.completeExceptionally(StationError(connectError(status)))
                servicesResult.completeExceptionally(StationError("Connection lost"))
                opResult?.completeExceptionally(StationError("Connection lost"))
                g.close()
                if (gatt === g) gatt = null
                if (wasOpen) onDisconnect()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            servicesResult.complete(status)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            mtuResult.complete(mtu)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            opResult?.complete(status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            opResult?.complete(status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == NOTIFY_UUID) onNotify(value.copyOf())
        }

        @Deprecated("Android 12 path")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            // Android 13+ calls both overloads; only use this one before that.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            if (c.uuid == NOTIFY_UUID) c.value?.let { onNotify(it.copyOf()) }
        }
    }

    override suspend fun open(onNotify: (ByteArray) -> Unit, onDisconnect: () -> Unit) {
        BluetoothProblem.current(context)?.let { throw BluetoothUnavailable(it) }
        this.onNotify = onNotify
        this.onDisconnect = onDisconnect
        connectResult = CompletableDeferred()
        servicesResult = CompletableDeferred()
        mtuResult = CompletableDeferred()

        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        val device = try {
            adapter.getRemoteDevice(address.uppercase())
        } catch (e: IllegalArgumentException) {
            throw StationError("Invalid Bluetooth address $address")
        }
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw StationError("Cannot connect")
        gatt = g
        try {
            withTimeoutOrNull(20_000) { connectResult.await() }
                ?: throw StationError("Cannot connect: the station did not answer")

            // Bigger packets: the encrypted key exchange sends 146 bytes in one write.
            if (g.requestMtu(517)) withTimeoutOrNull(3_000) { mtuResult.await() }

            if (!g.discoverServices()) throw StationError("Cannot read the station's services")
            val status = withTimeoutOrNull(15_000) { servicesResult.await() }
                ?: throw StationError("The station did not list its services")
            if (status != BluetoothGatt.GATT_SUCCESS) throw StationError("Service discovery failed ($status)")

            val chars = g.services.flatMap { it.characteristics }
            val notify = chars.firstOrNull { it.uuid == NOTIFY_UUID }
            val write = chars.firstOrNull { it.uuid == WRITE_UUID }
            if (notify == null || write == null) {
                throw StationError("Not a Bluetti station, or it refused notifications")
            }
            writeChar = write

            if (!g.setCharacteristicNotification(notify, true)) {
                throw StationError("Not a Bluetti station, or it refused notifications")
            }
            val cccd = notify.getDescriptor(CCCD_UUID)
                ?: throw StationError("Not a Bluetti station, or it refused notifications")
            opened = true // notifications may arrive as soon as the descriptor is written
            op("Subscribing failed") {
                writeDescriptorCompat(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }
        } catch (e: Exception) {
            opened = false
            close()
            throw e
        }
    }

    override suspend fun write(data: ByteArray) {
        val g = gatt ?: throw StationError("Not connected")
        val c = writeChar ?: throw StationError("Not connected")
        op("Write failed") { writeCharacteristicCompat(g, c, data) }
    }

    override suspend fun close() {
        val g = gatt ?: return
        gatt = null
        opened = false
        connected = false
        try {
            g.disconnect()
        } catch (_: Exception) {
        }
        g.close()
    }

    /** Start one GATT operation and wait for its callback. */
    private suspend fun op(what: String, start: () -> Boolean) = ops.withLock {
        val result = CompletableDeferred<Int>()
        opResult = result
        try {
            // The stack may be busy for a moment (e.g. right after a notification).
            var started = start()
            var tries = 0
            while (!started && tries++ < 5) {
                kotlinx.coroutines.delay(50)
                started = start()
            }
            if (!started) throw StationError(what)
            val status = withTimeout(5_000) { result.await() }
            if (status != BluetoothGatt.GATT_SUCCESS) throw StationError("$what (status $status)")
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw StationError("$what: no answer")
        } finally {
            opResult = null
        }
    }

    @Suppress("DEPRECATION")
    private fun writeCharacteristicCompat(g: BluetoothGatt, c: BluetoothGattCharacteristic, data: ByteArray): Boolean {
        val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, data, type) == BluetoothStatusCodes.SUCCESS
        } else {
            c.writeType = type
            c.value = data
            g.writeCharacteristic(c)
        }
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptorCompat(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
        } else {
            d.value = value
            g.writeDescriptor(d)
        }

    private fun connectError(status: Int) = when (status) {
        133 -> "Cannot connect (GATT error 133). Is the station on, in range, and not connected to the BLUETTI app?"
        8 -> "Connection timed out"
        19 -> "The station closed the connection"
        else -> "Cannot connect (status $status)"
    }

    companion object {
        val NOTIFY_UUID: UUID = UUID.fromString("0000ff01-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID: UUID = UUID.fromString("0000ff02-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
