package dev.tersesquirrel.bluetti.monitor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.tersesquirrel.bluetti.R
import dev.tersesquirrel.bluetti.ble.BluetoothProblem
import dev.tersesquirrel.bluetti.ble.FoundStation
import dev.tersesquirrel.bluetti.protocol.Devices
import dev.tersesquirrel.bluetti.protocol.Eta
import dev.tersesquirrel.bluetti.protocol.Reading
import dev.tersesquirrel.bluetti.protocol.formatMinutes
import dev.tersesquirrel.bluetti.protocol.formatPower
import dev.tersesquirrel.bluetti.ui.MainActivity

object Notifications {
    const val MONITOR_ID = 1
    const val BLUETOOTH_ID = 2
    private const val CH_MONITOR = "monitor"
    private const val CH_ALERTS = "alerts"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_MONITOR, "Station status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Battery level and power while the station is watched in the background"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Bluetooth problems", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Bluetooth is off or the app lost access to it"
            }
        )
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceAction(context: Context, action: String, code: Int) = PendingIntent.getService(
        context, code,
        Intent(context, MonitorService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun monitor(context: Context, status: Status, reading: Reading?, station: FoundStation?): Notification {
        val connected = status.state == State.CONNECTED
        val name = station?.let { "Bluetti ${Devices.displayName(it.model)}" } ?: "Bluetti"
        val title: String
        val text: String
        if (connected && reading != null) {
            val soc = reading.soc?.let { "${it.toInt()}%" } ?: "—"
            title = "$name · $soc"
            text = buildString {
                append("In ${formatPower(reading.totalIn)} · Out ${formatPower(reading.totalOut)}")
                when (val e = reading.eta()) {
                    is Eta.ToFull -> append(" · ${formatMinutes(e.minutes)} to full")
                    is Eta.ToEmpty -> append(" · ${formatMinutes(e.minutes)} left")
                    Eta.Charged -> append(" · Full")
                    null -> {}
                }
            }
        } else {
            title = name
            text = status.message.ifEmpty { "Not connected" }
        }
        return NotificationCompat.Builder(context, CH_MONITOR)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setLargeIcon(batteryBitmap(if (connected) reading?.soc else null, reading?.isCharging == true))
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context))
            .addAction(0, "Refresh", serviceAction(context, MonitorService.ACTION_REFRESH, 1))
            .addAction(0, "Stop", serviceAction(context, MonitorService.ACTION_STOP, 2))
            .build()
    }

    fun updateMonitor(context: Context, status: Status, reading: Reading?, station: FoundStation?) {
        if (!canNotify(context)) return
        context.getSystemService(NotificationManager::class.java)
            .notify(MONITOR_ID, monitor(context, status, reading, station))
    }

    fun showBluetoothProblem(context: Context, problem: BluetoothProblem) {
        if (!canNotify(context)) return
        val n = NotificationCompat.Builder(context, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(problem.title)
            .setContentText(problem.advice)
            .setStyle(NotificationCompat.BigTextStyle().bigText(problem.advice))
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        context.getSystemService(NotificationManager::class.java).notify(BLUETOOTH_ID, n)
    }

    fun cancelBluetoothProblem(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(BLUETOOTH_ID)
    }

    private fun canNotify(context: Context) =
        android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** A battery with its fill level, like the desktop tray icon. */
    private fun batteryBitmap(soc: Double?, charging: Boolean): Bitmap {
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val fg = 0xFF5F6368.toInt()
        p.color = fg
        p.style = Paint.Style.STROKE
        p.strokeWidth = 8f
        c.drawRoundRect(RectF(12f, 28f, 104f, 100f), 12f, 12f, p)
        p.style = Paint.Style.FILL
        c.drawRect(RectF(106f, 48f, 118f, 80f), p)
        if (soc != null) {
            p.color = when {
                soc <= 15 -> 0xFFE5534B.toInt()
                charging -> 0xFF3FC463.toInt()
                else -> fg
            }
            val w = maxOf(4f, 72f * (soc / 100).toFloat())
            c.drawRoundRect(RectF(22f, 38f, 22f + w, 90f), 6f, 6f, p)
        }
        return bmp
    }
}
