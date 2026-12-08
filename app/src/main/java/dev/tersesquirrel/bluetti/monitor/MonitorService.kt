package dev.tersesquirrel.bluetti.monitor

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dev.tersesquirrel.bluetti.app
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the station connection alive while the app is in the background, with
 * an ongoing notification showing battery level and power: the Android
 * counterpart of the desktop app's tray icon.
 */
class MonitorService : LifecycleService() {

    override fun onCreate() {
        super.onCreate()
        val app = this.app
        ServiceCompat.startForeground(
            this,
            Notifications.MONITOR_ID,
            Notifications.monitor(this, app.monitor.status.value, app.monitor.reading.value, app.monitor.station.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        lifecycleScope.launch {
            combine(app.monitor.status, app.monitor.reading, app.monitor.station) { s, r, st -> Triple(s, r, st) }
                .collect { (status, reading, station) ->
                    Notifications.updateMonitor(this@MonitorService, status, reading, station)
                }
        }
        lifecycleScope.launch {
            combine(app.monitor.wantConnected, app.prefs.keepInBackground) { want, bg -> want && bg }
                .collect { keep -> if (!keep) stopSelf() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> app.stopMonitoring()
            ACTION_REFRESH -> app.refresh()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        app.saveHistory()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "dev.tersesquirrel.bluetti.STOP"
        const val ACTION_REFRESH = "dev.tersesquirrel.bluetti.REFRESH"

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
            } catch (e: ForegroundServiceStartNotAllowedException) {
                // Started from the background; the next time the app is opened it starts.
                context.app.monitor.log("Background monitoring could not start: ${e.message}")
            } catch (e: SecurityException) {
                context.app.monitor.log("Background monitoring needs the Nearby devices permission")
            }
        }
    }
}
