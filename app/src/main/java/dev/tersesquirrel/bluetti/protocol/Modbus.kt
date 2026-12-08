package dev.tersesquirrel.bluetti.protocol

/** Modbus RTU frames as Bluetti stations use them (unit id 1). */
object Modbus {
    const val READ = 3
    const val WRITE = 6

    fun crc16(data: ByteArray, length: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in 0 until length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc
    }
}

/** A request: read registers (function 3) or write one register (function 6). */
sealed class ModbusCommand(val function: Int, a: Int, b: Int) {
    val bytes: ByteArray = ByteArray(8).also {
        it[0] = 1
        it[1] = function.toByte()
        it[2] = (a shr 8).toByte(); it[3] = a.toByte()
        it[4] = (b shr 8).toByte(); it[5] = b.toByte()
        val crc = Modbus.crc16(it, 6)
        it[6] = crc.toByte(); it[7] = (crc shr 8).toByte()
    }

    /** Expected response length in bytes. */
    abstract fun responseSize(): Int

    fun isExceptionResponse(response: ByteArray): Boolean =
        response.size >= 2 && (response[1].toInt() and 0xFF) == function + 0x80

    fun isValidResponse(response: ByteArray): Boolean {
        if (response.size < 3) return false
        val crc = Modbus.crc16(response, response.size - 2)
        return (response[response.size - 2].toInt() and 0xFF) == (crc and 0xFF) &&
            (response[response.size - 1].toInt() and 0xFF) == (crc shr 8)
    }

    /** Size of the response that starts with [buffer] (an exception reply is shorter). */
    fun expectedSize(buffer: ByteArray): Int = if (isExceptionResponse(buffer)) 5 else responseSize()
}

class ReadCommand(val address: Int, val count: Int) : ModbusCommand(Modbus.READ, address, count) {
    override fun responseSize() = 2 * count + 5

    /** The register payload: 2 bytes per register. */
    fun parseResponse(response: ByteArray): ByteArray = response.copyOfRange(3, response.size - 2)
}

class WriteCommand(val address: Int, val value: Int) : ModbusCommand(Modbus.WRITE, address, value) {
    override fun responseSize() = 8
}

fun ByteArray.toHex(separator: String = " "): String =
    joinToString(separator) { "%02x".format(it.toInt() and 0xFF) }

fun String.hexToBytes(): ByteArray {
    val s = filterNot { it.isWhitespace() }
    require(s.length % 2 == 0) { "odd hex length" }
    return ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
