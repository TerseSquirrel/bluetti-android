package dev.tersesquirrel.bluetti.protocol

import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Register field types, ported from bluetti-bt-lib (MIT).
 *
 * Every register is a big-endian 16-bit word. Parsed values are Kotlin types:
 * Int/Double (numbers), Boolean, String, Long (serial numbers), [EnumValue] and
 * List<Double> (cell voltages). A field may parse to null (an invalid value).
 */
sealed class DeviceField(val name: String, val address: Int, val size: Int) {
    abstract fun parse(data: ByteArray): Any?
    open fun inRange(value: Any?): Boolean = true
    open val writable: Boolean get() = false
    override fun toString() = "${this::class.simpleName}($name, $address)"
}

internal fun ByteArray.word(index: Int): Int =
    ((this[2 * index].toInt() and 0xFF) shl 8) or (this[2 * index + 1].toInt() and 0xFF)

class UIntField(
    name: String,
    address: Int,
    val multiplier: Double = 1.0,
    val min: Double? = null,
    val max: Double? = null,
) : DeviceField(name, address, 1) {
    override fun parse(data: ByteArray): Any {
        val v = data.word(0)
        if (multiplier == 1.0) return v
        return (v * multiplier * 100).roundToLong() / 100.0
    }

    override fun inRange(value: Any?): Boolean {
        val v = (value as? Number)?.toDouble() ?: return true
        if (min != null && min > v) return false
        if (max != null && max < v) return false
        return v >= 0
    }
}

class DecimalField(
    name: String,
    address: Int,
    val scale: Int = 1,
    val multiplier: Double = 1.0,
    val min: Double? = null,
    val max: Double? = null,
) : DeviceField(name, address, 1) {
    override fun parse(data: ByteArray): Any = data.word(0) / 10.0.pow(scale) * multiplier

    override fun inRange(value: Any?): Boolean {
        val v = (value as? Number)?.toDouble() ?: return true
        if (min != null && min > v) return false
        if (max != null && max < v) return false
        return true
    }
}

class DecimalArrayField(name: String, address: Int, size: Int, val scale: Int) :
    DeviceField(name, address, size) {
    override fun parse(data: ByteArray): Any = List(size) { data.word(it) / 10.0.pow(scale) }
}

open class BoolField(name: String, address: Int) : DeviceField(name, address, 1) {
    override fun parse(data: ByteArray): Any? = when (data.word(0)) {
        0 -> false
        1 -> true
        else -> null
    }
}

/** Only 1 means on (the AC2P reports 3 for off). */
class BoolFieldNonZero(name: String, address: Int) : DeviceField(name, address, 1) {
    override fun parse(data: ByteArray): Any = data.word(0) == 1
}

/** A writable on/off register (output switches and similar). */
class SwitchField(name: String, address: Int) : BoolField(name, address) {
    override val writable get() = true
}

/** A named value of one of the register enums in [Enums]. */
data class EnumValue(val def: EnumDef, val value: Int, val name: String) {
    override fun toString() = name
}

class EnumDef(val typeName: String, val values: Map<Int, String>) {
    fun of(value: Int): EnumValue? = values[value]?.let { EnumValue(this, value, it) }
    fun byName(name: String): EnumValue? = values.entries.firstOrNull { it.value == name }?.let { of(it.key) }
}

open class EnumField(name: String, address: Int, val enum: EnumDef) : DeviceField(name, address, 1) {
    override fun parse(data: ByteArray): Any? = enum.of(data.word(0))
}

/** A writable enum register. */
class SelectField(name: String, address: Int, enum: EnumDef) : EnumField(name, address, enum) {
    override val writable get() = true
}

class StringField(name: String, address: Int, size: Int) : DeviceField(name, address, size) {
    override fun parse(data: ByteArray): Any = asciiTrimmed(data)
}

/** A string whose bytes are swapped in each 16-bit word. */
class SwapStringField(name: String, address: Int, size: Int) : DeviceField(name, address, size) {
    override fun parse(data: ByteArray): Any {
        val swapped = data.copyOf()
        var i = 0
        while (i + 1 < swapped.size) {
            val t = swapped[i]; swapped[i] = swapped[i + 1]; swapped[i + 1] = t
            i += 2
        }
        return asciiTrimmed(swapped)
    }
}

class SerialNumberField(name: String, address: Int) : DeviceField(name, address, 4) {
    override fun parse(data: ByteArray): Any? {
        if (data.size != 8) return null
        return data.word(0).toLong() + (data.word(1).toLong() shl 16) +
            (data.word(2).toLong() shl 32) + (data.word(3).toLong() shl 48)
    }
}

class VersionField(name: String, address: Int) : DeviceField(name, address, 2) {
    override fun parse(data: ByteArray): Any? {
        if (data.size != 4) return null
        return (data.word(0).toLong() + (data.word(1).toLong() shl 16)) / 100.0
    }
}

/** Python's ``bytes.rstrip(b"\0").decode("ascii", errors="ignore")``. */
private fun asciiTrimmed(data: ByteArray): String {
    var end = data.size
    while (end > 0 && data[end - 1] == 0.toByte()) end--
    val sb = StringBuilder()
    for (i in 0 until end) {
        val b = data[i].toInt()
        if (b in 0..127) sb.append(b.toChar())
    }
    return sb.toString()
}
