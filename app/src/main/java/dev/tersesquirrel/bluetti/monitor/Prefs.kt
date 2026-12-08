package dev.tersesquirrel.bluetti.monitor

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SavedStation(val address: String, val name: String, val model: String, val encrypted: Boolean?)

/** Settings, kept in SharedPreferences and exposed as flows for the UI. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _station = MutableStateFlow(loadStation())
    val station: StateFlow<SavedStation?> = _station.asStateFlow()

    private val _interval = MutableStateFlow(sp.getInt(K_INTERVAL, 3))
    val interval: StateFlow<Int> = _interval.asStateFlow()

    private val _autoConnect = MutableStateFlow(sp.getBoolean(K_AUTOCONNECT, true))
    val autoConnect: StateFlow<Boolean> = _autoConnect.asStateFlow()

    private val _background = MutableStateFlow(sp.getBoolean(K_BACKGROUND, true))
    val keepInBackground: StateFlow<Boolean> = _background.asStateFlow()

    private val _chartRange = MutableStateFlow(sp.getInt(K_CHART_RANGE, 1))
    val chartRange: StateFlow<Int> = _chartRange.asStateFlow()

    private fun loadStation(): SavedStation? {
        val address = sp.getString(K_ADDRESS, null) ?: return null
        val enc = if (sp.contains(K_ENCRYPTED)) sp.getBoolean(K_ENCRYPTED, false) else null
        return SavedStation(address, sp.getString(K_NAME, "") ?: "", sp.getString(K_MODEL, "") ?: "", enc)
    }

    fun setStation(s: SavedStation?) {
        sp.edit {
            if (s == null) {
                remove(K_ADDRESS); remove(K_NAME); remove(K_MODEL); remove(K_ENCRYPTED)
            } else {
                putString(K_ADDRESS, s.address); putString(K_NAME, s.name); putString(K_MODEL, s.model)
                if (s.encrypted == null) remove(K_ENCRYPTED) else putBoolean(K_ENCRYPTED, s.encrypted)
            }
        }
        _station.value = s
    }

    fun setInterval(seconds: Int) {
        val v = seconds.coerceIn(1, 300)
        sp.edit { putInt(K_INTERVAL, v) }
        _interval.value = v
    }

    fun setAutoConnect(v: Boolean) {
        sp.edit { putBoolean(K_AUTOCONNECT, v) }
        _autoConnect.value = v
    }

    fun setKeepInBackground(v: Boolean) {
        sp.edit { putBoolean(K_BACKGROUND, v) }
        _background.value = v
    }

    fun setChartRange(i: Int) {
        sp.edit { putInt(K_CHART_RANGE, i) }
        _chartRange.value = i
    }

    private companion object {
        const val K_ADDRESS = "station_address"
        const val K_NAME = "station_name"
        const val K_MODEL = "station_model"
        const val K_ENCRYPTED = "station_encrypted"
        const val K_INTERVAL = "poll_interval"
        const val K_AUTOCONNECT = "station_autoconnect"
        const val K_BACKGROUND = "keep_in_background"
        const val K_CHART_RANGE = "chart_range"
    }
}
