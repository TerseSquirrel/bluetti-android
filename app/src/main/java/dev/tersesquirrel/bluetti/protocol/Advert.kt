package dev.tersesquirrel.bluetti.protocol

/**
 * Bluetti advertises "BLUETTI" (plain) or "BLUETTE"/"BLUETTF" (encrypted) in its
 * manufacturer data. Android splits off the 2-byte company id, which may itself
 * hold the first letters of the marker, so search the reassembled bytes.
 */
fun encryptedFromAdvert(manufacturerData: Map<Int, ByteArray>): Boolean? {
    val marker = "BLUETT".toByteArray()
    for ((company, payload) in manufacturerData) {
        val data = byteArrayOf(company.toByte(), (company shr 8).toByte()) + payload
        var index = indexOf(data, marker, 0)
        while (index != -1 && index + marker.size < data.size) {
            when (data[index + marker.size].toInt().toChar()) {
                'I' -> return false
                'E', 'F' -> return true
            }
            index = indexOf(data, marker, index + 1)
        }
    }
    return null
}

private fun indexOf(data: ByteArray, needle: ByteArray, from: Int): Int {
    outer@ for (i in from..data.size - needle.size) {
        for (j in needle.indices) if (data[i + j] != needle[j]) continue@outer
        return i
    }
    return -1
}
