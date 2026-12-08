package dev.tersesquirrel.bluetti.ble

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/** Why Bluetooth can't be used right now, in words for the user. */
enum class BluetoothProblem(val title: String, val advice: String) {
    OFF(
        "Bluetooth is off",
        "Turn on Bluetooth to talk to your power station.",
    ),
    NO_ADAPTER(
        "No Bluetooth on this device",
        "This phone or tablet has no Bluetooth, which the app needs to talk to the station.",
    ),
    NO_BLE(
        "Bluetooth LE isn't supported",
        "Bluetti stations use Bluetooth Low Energy, which this device doesn't support.",
    ),
    DENIED(
        "Nearby devices permission needed",
        "The app needs the Nearby devices permission to find and connect to your station. " +
            "It doesn't use your location.",
    );

    companion object {
        val PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

        fun hasPermissions(context: Context): Boolean = PERMISSIONS.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

        /** The current problem, or null when Bluetooth is ready. */
        fun current(context: Context): BluetoothProblem? {
            if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)) return NO_ADAPTER
            if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return NO_BLE
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return NO_ADAPTER
            if (!hasPermissions(context)) return DENIED
            if (!adapter.isEnabled) return OFF
            return null
        }
    }
}

/** Thrown when a Bluetooth operation fails because of a [BluetoothProblem]. */
class BluetoothUnavailable(val problem: BluetoothProblem) :
    dev.tersesquirrel.bluetti.protocol.StationError(problem.title)
