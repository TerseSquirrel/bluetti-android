package dev.tersesquirrel.bluetti.protocol

import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/** Read once on connect, not on every poll. */
val STATIC_FIELDS = setOf("device_type", "device_sn", "wifi_name", "version_bms", "version_arm", "version_dsp")

/** Fields shown in the dashboard. Everything else lands in [Reading.extra]. */
private val CORE = setOf(
    "total_battery_percent", "ac_input_power", "dc_input_power",
    "ac_output_power", "dc_output_power", "ctrl_ac", "ctrl_dc",
    "ac_output_on", "dc_output_on", "ac_input_voltage", "time_remaining",
    "device_type", "device_sn",
)

/**
 * Merge nearby fields into as few (start, count) reads as possible.
 *
 * bluetti-bt-lib reads every field on its own; merging cuts a poll from ~10
 * round trips to ~3. Static fields (type, serial, versions) are left out.
 */
fun planReads(device: DeviceProfile, maxGap: Int = 8, maxCount: Int = 32): List<Pair<Int, Int>> {
    val groups = mutableListOf<IntArray>() // [start, count]
    for (f in device.fields.filter { it.name !in STATIC_FIELDS }.sortedBy { it.address }) {
        val end = f.address + f.size
        val last = groups.lastOrNull()
        if (last != null && f.address - (last[0] + last[1]) <= maxGap && end - last[0] <= maxCount) {
            last[1] = maxOf(last[1], end - last[0])
        } else {
            groups += intArrayOf(f.address, f.size)
        }
    }
    return groups.map { it[0] to it[1] }
}

sealed class Eta {
    data object Charged : Eta()
    data class ToFull(val minutes: Int) : Eta()
    data class ToEmpty(val minutes: Int) : Eta()
}

/** A snapshot of the station's state, built from parsed register values. */
data class Reading(
    val model: String,
    val updated: Long = System.currentTimeMillis(),
    val soc: Double? = null,
    val acIn: Double? = null,
    val dcIn: Double? = null,
    val acOut: Double? = null,
    val dcOut: Double? = null,
    val acOn: Boolean? = null,
    val dcOn: Boolean? = null,
    val gridVoltage: Double? = null,
    val reportedMinutes: Double? = null,
    val extra: Map<String, Any?> = emptyMap(),
) {
    val totalIn: Double get() = (acIn ?: 0.0) + (dcIn ?: 0.0)
    val totalOut: Double get() = (acOut ?: 0.0) + (dcOut ?: 0.0)
    val isCharging: Boolean get() = totalIn > totalOut + 30

    /** Every value, core fields under their register names, for the details list. */
    fun values(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "total_battery_percent" to soc, "ac_input_power" to acIn, "dc_input_power" to dcIn,
        "ac_output_power" to acOut, "dc_output_power" to dcOut, "ctrl_ac" to acOn,
        "ctrl_dc" to dcOn, "ac_input_voltage" to gridVoltage,
    ) + extra

    /**
     * Time to full/empty: a rough estimate from capacity and net power that ignores
     * inverter losses and charge tapering. Small net values are noise or passthrough.
     */
    fun eta(): Eta? {
        val cap = Devices.capacityWh(model) ?: return null
        val soc = soc ?: return null
        val net = totalIn - totalOut
        if (soc >= 100 && totalIn > 0) return Eta.Charged
        if (net > 30 && soc < 100) {
            val minutes = (100 - soc) / 100 * cap / net * 60
            return if (minutes <= 99 * 60) Eta.ToFull(round(minutes).toInt()) else null
        }
        if (net < -30 && soc > 0) {
            val minutes = soc / 100 * cap / -net * 60
            return if (minutes <= 99 * 60) Eta.ToEmpty(round(minutes).toInt()) else null
        }
        return null
    }

    /** One line for the notification: "Elite 200 V2 87%  in 220 W  out 410 W  (2 h to empty)". */
    fun summary(): String {
        val socText = soc?.let { "${it.toInt()}%" } ?: "—"
        var text = "${Devices.displayName(model)} $socText  in ${formatPower(totalIn)}  out ${formatPower(totalOut)}"
        when (val e = eta()) {
            is Eta.ToFull -> text += "  (${formatMinutes(e.minutes)} to full)"
            is Eta.ToEmpty -> text += "  (${formatMinutes(e.minutes)} to empty)"
            else -> {}
        }
        return text
    }

    companion object {
        fun fromValues(model: String, values: Map<String, Any?>): Reading {
            val voltage = num(values["ac_input_voltage"])?.takeIf { it in 0.0..300.0 }
            return Reading(
                model = model,
                soc = num(values["total_battery_percent"]),
                acIn = num(values["ac_input_power"]),
                dcIn = num(values["dc_input_power"]),
                acOut = num(values["ac_output_power"]),
                dcOut = num(values["dc_output_power"]),
                acOn = flag(if ("ctrl_ac" in values) values["ctrl_ac"] else values["ac_output_on"]),
                dcOn = flag(if ("ctrl_dc" in values) values["ctrl_dc"] else values["dc_output_on"]),
                gridVoltage = voltage,
                reportedMinutes = minutes(values["time_remaining"]),
                extra = values.filterKeys { it !in CORE },
            )
        }

        private fun num(v: Any?): Double? = if (v is Number) v.toDouble() else null
        private fun flag(v: Any?): Boolean? = v as? Boolean

        /** time_remaining is in hours (minutes / 60); 99.9 h means "idle". */
        private fun minutes(v: Any?): Double? {
            val hours = num(v) ?: return null
            if (hours <= 0 || hours >= 99.8) return null
            return hours * 60
        }
    }
}

fun formatMinutes(minutes: Int): String {
    if (minutes < 60) return "$minutes min"
    val h = minutes / 60
    val m = minutes % 60
    return if (m != 0) "$h h $m min" else "$h h"
}

fun formatPower(w: Double?): String {
    if (w == null) return "—"
    if (abs(w) >= 1000) return String.format(Locale.getDefault(), "%.1f kW", w / 1000)
    return "${round(w).toLong()} W"
}

/** A value from a field, for the details list ("on", "Inverter Output", "12.5"). */
fun formatValue(v: Any?): String = when (v) {
    null -> "—"
    is EnumValue -> enumText(v.name)
    is Boolean -> if (v) "on" else "off"
    is Double -> String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    is Long -> v.toULong().toString()
    is List<*> -> v.joinToString(", ") { formatValue(it) }
    else -> v.toString()
}

/** Python's ``name.replace("_", " ").title()``. */
fun enumText(name: String): String {
    val sb = StringBuilder()
    var prevLetter = false
    for (c in name.replace('_', ' ')) {
        sb.append(if (prevLetter) c.lowercaseChar() else c.uppercaseChar())
        prevLetter = c.isLetter()
    }
    return sb.toString()
}
