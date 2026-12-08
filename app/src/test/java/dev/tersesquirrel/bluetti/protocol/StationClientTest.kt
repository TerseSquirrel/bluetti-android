package dev.tersesquirrel.bluetti.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyPair
import java.security.Signature
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** StationClient against simulated plain and encrypted stations (ported from test_client.py). */
class StationClientTest {
    private val registers = mapOf(102 to 87, 140 to 35, 142 to 410, 144 to 220, 146 to 0, 2011 to 0, 2012 to 1)

    private fun modbusReply(request: ByteArray, regs: MutableMap<Int, Int>): ByteArray {
        val fn = request[1].toInt()
        val addr = request.word(1)
        val value = request.word(2)
        val frame = when (fn) {
            3 -> {
                val body = ByteArray(2 * value)
                for (i in 0 until value) {
                    val v = regs[addr + i] ?: 0
                    body[2 * i] = (v shr 8).toByte(); body[2 * i + 1] = v.toByte()
                }
                byteArrayOf(1, 3, body.size.toByte()) + body
            }
            6 -> {
                regs[addr] = value
                request.copyOfRange(0, 6)
            }
            else -> byteArrayOf(1, (fn or 0x80).toByte(), 1)
        }
        val crc = Modbus.crc16(frame)
        return frame + byteArrayOf(crc.toByte(), (crc shr 8).toByte())
    }

    private fun aes(key: ByteArray, iv: ByteArray, data: ByteArray, decrypt: Boolean = false): ByteArray =
        Cipher.getInstance("AES/CBC/NoPadding").run {
            init(if (decrypt) Cipher.DECRYPT_MODE else Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(data)
        }

    private fun frame(plain: ByteArray, key: ByteArray, iv: ByteArray?): ByteArray {
        var header = byteArrayOf((plain.size shr 8).toByte(), plain.size.toByte())
        val realIv = iv ?: run {
            val seed = byteArrayOf(9, 8, 7, 6)
            header += seed
            BluettiEncryption.md5(seed)
        }
        return header + aes(key, realIv, plain + ByteArray((16 - plain.size % 16) % 16))
    }

    private fun unframe(data: ByteArray, key: ByteArray, iv: ByteArray?): ByteArray {
        val length = data.word(0)
        val (realIv, body) = if (iv == null) BluettiEncryption.md5(data.copyOfRange(2, 6)) to data.copyOfRange(6, data.size)
        else iv to data.copyOfRange(2, data.size)
        return aes(key, realIv, body, decrypt = true).copyOf(length)
    }

    private fun kex(kind: Int, data: ByteArray) =
        BluettiEncryption.kexFrame(byteArrayOf(kind.toByte(), data.size.toByte()) + data)

    /** Plays a Bluetti station's side of the GATT link. */
    inner class FakeStation(private val encrypted: Boolean, private val signing: KeyPair? = null) : StationTransport {
        val regs = registers.toMutableMap()
        private var notify: (ByteArray) -> Unit = {}
        private var secureKey: ByteArray? = null
        private val challenge = "a1b2c3d4".hexToBytes()
        private val iv = BluettiEncryption.md5(challenge.reversedArray())
        private val tmpKey = ByteArray(16) { (iv[it].toInt() xor BluettiEncryption.LOCAL_AES_KEY.hexToBytes()[it].toInt()).toByte() }
        private val ecdh = BluettiEncryption.generateKeyPair()
        // Notifications arrive on another thread, like Binder callbacks.
        private val notifier = Executors.newSingleThreadExecutor()
        override var isConnected = false

        private fun send(data: ByteArray) {
            data.toList().chunked(20).forEach { part -> notifier.execute { notify(part.toByteArray()) } }
        }

        override suspend fun open(onNotify: (ByteArray) -> Unit, onDisconnect: () -> Unit) {
            notify = onNotify
            isConnected = true
            if (encrypted) send(kex(1, challenge))
        }

        override suspend fun write(data: ByteArray) {
            if (!encrypted) return send(modbusReply(data, regs))
            if (data[0] == 0x2a.toByte() && data[1] == 0x2a.toByte()) { // challenge reply, plain
                assertEquals(2, data[2].toInt())
                assertTrue(data.copyOfRange(4, 8).contentEquals(iv.copyOfRange(8, 12)))
                send(kex(3, byteArrayOf(0)))
                val pub = BluettiEncryption.pubkeyToBytes(ecdh.public)
                val sig = Signature.getInstance("SHA256withECDSA").run {
                    initSign(signing!!.private); update(pub + iv); BluettiEncryption.derToRaw(sign())
                }
                send(frame(kex(4, pub + sig), tmpKey, iv))
                return
            }
            if (secureKey == null) {
                val msg = unframe(data, tmpKey, iv)
                assertEquals("2a2a0580", msg.copyOfRange(0, 4).toHex(""))
                val peer = BluettiEncryption.pubkeyFromBytes(msg.copyOfRange(4, 68))
                secureKey = KeyAgreement.getInstance("ECDH").run { init(ecdh.private); doPhase(peer, true); generateSecret() }
                send(frame(kex(6, byteArrayOf(0)), tmpKey, iv))
                return
            }
            val request = unframe(data, secureKey!!, null)
            send(frame(modbusReply(request, regs), secureKey!!, null))
        }

        override suspend fun close() {
            isConnected = false
            notifier.shutdown()
        }
    }

    @Test
    fun plainStation() = runBlocking {
        val station = FakeStation(encrypted = false)
        val client = StationClient(station, encryptedHint = null)
        client.connect()
        assertFalse(client.isEncrypted)
        val payload = client.read(140, 7)
        assertEquals(410, payload.word(2)) // register 142
        client.write(2011, 1)
        assertEquals(1, station.regs[2011])
        client.disconnect()
    }

    @Test
    fun encryptedStationHandshakeReadWrite() = runBlocking {
        val signing = BluettiEncryption.generateKeyPair()
        val station = FakeStation(encrypted = true, signing = signing)
        val client = StationClient(
            station, encryptedHint = null, // detect from the challenge
            encryptionFactory = { BluettiEncryption(stationSigningKeyDer = signing.public.encoded) },
        )
        client.connect()
        assertTrue(client.isEncrypted)
        assertEquals(87, client.read(102, 1).word(0))
        client.write(2012, 0)
        assertEquals(0, station.regs[2012])
        // Several reads in a row, responses split over many notifications.
        repeat(5) { assertEquals(35, client.read(140, 7).word(0)) }
        client.disconnect()
    }

    @Test
    fun encryptedStationWithWrongSigningKey() = runBlocking {
        // The real station key (K2) does not match this fake station's signature.
        val station = FakeStation(encrypted = true, signing = BluettiEncryption.generateKeyPair())
        val client = StationClient(station, encryptedHint = true)
        try {
            client.connect()
            fail("connect should fail")
        } catch (e: StationError) {
            assertTrue(e.message, e.message!!.contains("handshake failed"))
        }
    }
}
