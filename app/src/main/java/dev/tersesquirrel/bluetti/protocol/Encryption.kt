package dev.tersesquirrel.bluetti.protocol

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPrivateKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The BLE encryption newer Bluetti firmware uses, ported from bluetti-bt-lib (MIT),
 * which builds on bluetti_mqtt (MIT).
 *
 * 1. The station sends a plain challenge (4 random bytes). Both sides derive a
 *    temporary AES key and IV from it and a static key.
 * 2. The station sends its P-256 public key, signed with a well-known key (K2),
 *    encrypted with the temporary key. We answer with our own public key, signed
 *    with another well-known key (L1).
 * 3. After the station accepts it, ECDH gives the session key. Each frame then
 *    carries a 4-byte seed whose MD5 is that frame's IV.
 */
class BluettiEncryption(
    private val stationSigningKeyDer: ByteArray = PUBLIC_KEY_K2.hexToBytes(),
    private val random: SecureRandom = SecureRandom(),
) {
    /** Temporary key and IV from the challenge, used for the key exchange. */
    var unsecureAesKey: ByteArray? = null; private set
    var unsecureAesIv: ByteArray? = null; private set

    /** Session key from ECDH; every frame has its own IV. */
    var secureAesKey: ByteArray? = null; private set

    private var peerPubkey: PublicKey? = null
    private var myKeyPair: KeyPair? = null

    val isReadyForCommands: Boolean get() = secureAesKey != null && peerPubkey != null

    /** Key and IV for the next frame from the station (IV null: taken from the frame). */
    fun keyIv(): Pair<ByteArray, ByteArray?> {
        val secure = secureAesKey
        return if (secure != null) secure to null
        else requireNotNull(unsecureAesKey) { "no key yet" } to unsecureAesIv
    }

    fun aesDecrypt(data: ByteArray, key: ByteArray, iv: ByteArray?): ByteArray {
        val length = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
        val (realIv, encrypted) = if (iv == null) {
            md5(data.copyOfRange(2, 6)) to data.copyOfRange(6, data.size)
        } else {
            iv to data.copyOfRange(2, data.size)
        }
        require(encrypted.size % AES_BLOCK_SIZE == 0) { "Data not aligned on AES block size" }
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(realIv))
        val plain = cipher.doFinal(encrypted)
        return plain.copyOf(minOf(length, plain.size))
    }

    fun aesEncrypt(data: ByteArray, key: ByteArray, iv: ByteArray?): ByteArray {
        var header = byteArrayOf((data.size shr 8).toByte(), data.size.toByte())
        val realIv = if (iv == null) {
            val seed = ByteArray(4).also(random::nextBytes)
            header += seed
            md5(seed)
        } else iv
        val padding = (AES_BLOCK_SIZE - data.size % AES_BLOCK_SIZE) % AES_BLOCK_SIZE
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(realIv))
        return header + cipher.doFinal(data + ByteArray(padding))
    }

    /** Step 1: derive the temporary key from the challenge; returns the plain reply. */
    fun msgChallenge(message: KexMessage): ByteArray? {
        val data = message.data
        if (data.size != 4) return null
        val iv = md5(data.reversedArray())
        unsecureAesIv = iv
        unsecureAesKey = xor(iv, LOCAL_AES_KEY.hexToBytes())
        return kexFrame(byteArrayOf(0x02, 0x04) + iv.copyOfRange(8, 12))
    }

    /** Step 2: check the station's signed public key; returns our encrypted, signed key. */
    fun msgPeerPubkey(message: KexMessage): ByteArray {
        val iv = requireNotNull(unsecureAesIv) { "public key before challenge" }
        val data = message.data
        require(data.size == 128) { "Unexpected message length" }
        val key = data.copyOfRange(0, 64)
        val sig = data.copyOfRange(64, 128)
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(stationSigningKeyDer)))
        verifier.update(key + iv)
        if (!verifier.verify(rawToDer(sig))) throw SecurityException("InvalidSignature")
        peerPubkey = pubkeyFromBytes(key)

        val pair = generateKeyPair().also { myKeyPair = it }
        val myBytes = pubkeyToBytes(pair.public)
        val params = (pair.public as ECPublicKey).params
        val signingKey = KeyFactory.getInstance("EC")
            .generatePrivate(ECPrivateKeySpec(BigInteger(1, PRIVATE_KEY_L1.hexToBytes()), params))
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(signingKey, random)
        signer.update(myBytes + iv)
        val rawSig = derToRaw(signer.sign())

        val msg = kexFrame(byteArrayOf(0x05, 0x80.toByte()) + myBytes + rawSig)
        return aesEncrypt(msg, requireNotNull(unsecureAesKey), iv)
    }

    /** Step 3: the station accepted our key; compute the session key. */
    fun msgKeyAccepted(message: KexMessage) {
        val data = message.data
        require(data.size == 1) { "Unexpected message length" }
        require(data[0].toInt() == 0) { "Key acceptance response is not 0" }
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(requireNotNull(myKeyPair).private)
        ka.doPhase(requireNotNull(peerPubkey), true)
        secureAesKey = ka.generateSecret()
    }

    companion object {
        const val AES_BLOCK_SIZE = 16
        const val LOCAL_AES_KEY = "459FC535808941F17091E0993EE3E93D"
        const val PRIVATE_KEY_L1 = "4F19A16E3E87BDD9BD24D3E5495B88041511943CBC8B969ADE9641D0F56AF337"
        const val SECP_256R1_PUBLIC_PREFIX =
            "3059301306072a8648ce3d020106082a8648ce3d03010703420004"
        const val PUBLIC_KEY_K2 = SECP_256R1_PUBLIC_PREFIX +
            "A73ABF5D2232C8C1C72E68304343C272495E3A8FD6F30EA96DE2F4B3CE60B251" +
            "EE21AC667CF8A71E18B46B664EAEFFE3C489F24F695B6411DB7E22CCC85A8594"

        val KEX_MAGIC = byteArrayOf(0x2a, 0x2a)

        const val CHALLENGE = 1
        const val CHALLENGE_ACCEPTED = 3
        const val PEER_PUBKEY = 4
        const val PUBKEY_ACCEPTED = 6

        fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)

        /** 16-bit big-endian byte sum. */
        fun hexsum(body: ByteArray): ByteArray {
            var sum = 0
            for (b in body) sum += b.toInt() and 0xFF
            return byteArrayOf((sum shr 8).toByte(), sum.toByte())
        }

        /** ``** <body> <sum>`` */
        fun kexFrame(body: ByteArray): ByteArray = KEX_MAGIC + body + hexsum(body)

        fun generateKeyPair(): KeyPair =
            KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
                .generateKeyPair()

        fun pubkeyFromBytes(data: ByteArray): PublicKey =
            KeyFactory.getInstance("EC")
                .generatePublic(X509EncodedKeySpec(SECP_256R1_PUBLIC_PREFIX.hexToBytes() + data))

        /** The 64-byte X || Y of an uncompressed P-256 point. */
        fun pubkeyToBytes(key: PublicKey): ByteArray {
            val w = (key as ECPublicKey).w
            return unsigned32(w.affineX) + unsigned32(w.affineY)
        }

        private fun unsigned32(n: BigInteger): ByteArray {
            val b = n.toByteArray()
            return when {
                b.size == 32 -> b
                b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
                else -> ByteArray(32 - b.size) + b
            }
        }

        private fun xor(a: ByteArray, b: ByteArray): ByteArray {
            require(a.size == b.size)
            return ByteArray(a.size) { (a[it].toInt() xor b[it].toInt()).toByte() }
        }

        /** ``r[32] s[32]`` to a DER ``SEQUENCE { INTEGER r, INTEGER s }``. */
        fun rawToDer(sig: ByteArray): ByteArray {
            require(sig.size == 64) { "ecdsa signature is the wrong size" }
            fun integer(bytes: ByteArray): ByteArray {
                val v = BigInteger(1, bytes).toByteArray() // minimal, with a sign byte if needed
                return byteArrayOf(0x02, v.size.toByte()) + v
            }
            val body = integer(sig.copyOfRange(0, 32)) + integer(sig.copyOfRange(32, 64))
            return byteArrayOf(0x30, body.size.toByte()) + body
        }

        /** A DER ECDSA signature to ``r[32] s[32]``. */
        fun derToRaw(der: ByteArray): ByteArray {
            var i = 0
            require(der[i++].toInt() == 0x30) { "not a DER sequence" }
            var len = der[i++].toInt() and 0xFF
            if (len and 0x80 != 0) i += len and 0x7F // long form (not expected for P-256)
            fun integer(): ByteArray {
                require(der[i++].toInt() == 0x02) { "not a DER integer" }
                len = der[i++].toInt() and 0xFF
                val v = der.copyOfRange(i, i + len)
                i += len
                return unsigned32(BigInteger(1, v))
            }
            val r = integer()
            val s = integer()
            require(i == der.size) { "Found trailing data" }
            return r + s
        }
    }
}

/** A key-exchange message: ``2a 2a <body> <checksum[2]>``; body = type, length, data. */
class KexMessage(val buffer: ByteArray) {
    val body: ByteArray get() = buffer.copyOfRange(2, buffer.size - 2)
    val type: Int get() = buffer[2].toInt() and 0xFF
    val data: ByteArray get() = buffer.copyOfRange(4, buffer.size - 2)
}
