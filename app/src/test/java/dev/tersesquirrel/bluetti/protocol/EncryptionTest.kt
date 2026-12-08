package dev.tersesquirrel.bluetti.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Checks against vectors from the Python implementation (tools/gen_vectors.py),
 * so the port is compatible with what real stations expect, not just with itself.
 */
class EncryptionTest {
    private val challengeMsg = "2a2a0104a1b2c3d402ef".hexToBytes()

    @Test
    fun challengeDerivesTheSameKeysAsPython() {
        val enc = BluettiEncryption()
        val reply = enc.msgChallenge(KexMessage(challengeMsg))!!
        assertEquals("2a2a020405a255130115", reply.toHex(""))
        assertEquals("1327c87827aa44d57533b58aecdb0e37", enc.unsecureAesKey!!.toHex(""))
        assertEquals("56b80d4da723052405a25513d238e70a", enc.unsecureAesIv!!.toHex(""))
    }

    @Test
    fun aesFramesMatchPython() {
        val enc = BluettiEncryption()
        enc.msgChallenge(KexMessage(challengeMsg))
        val frame = enc.aesEncrypt("0103006600016415".hexToBytes(), enc.unsecureAesKey!!, enc.unsecureAesIv)
        assertEquals("0008ae6260bb3a2de6090cebae51f9a7a7d4", frame.toHex(""))

        // Python encrypted this with a random IV seed; we decrypt it.
        val key = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f".hexToBytes()
        val plain = enc.aesDecrypt("0007830371a217e760901b7ae8252497634afdb313b7".hexToBytes(), key, null)
        assertEquals("010302005779ba", plain.toHex(""))

        // And our seeded frames round-trip.
        val ours = enc.aesEncrypt("010302005779ba".hexToBytes(), key, null)
        assertEquals(2 + 4 + 16, ours.size)
        assertEquals("010302005779ba", enc.aesDecrypt(ours, key, null).toHex(""))
    }

    @Test
    fun peerPubkeySignedByPythonVerifiesAndOurReplyIsSignedWithL1() {
        val testK2 = ("3059301306072a8648ce3d020106082a8648ce3d03010703420004f9ebe464147cc102d92324d099d927c1" +
            "a50e42d57a08a116ffec0a29819d8c6570baf7d12888902a6a0c1d67add103123c859ab69bf8e9431c9384930d4b7eee").hexToBytes()
        val peerMsg = ("2a2a048035a4be82a7fa78707d129ded7452922c40f9c37f1d2031cef901def15259456c0dca54c5dd91f8051311" +
            "31bf50bb1327795fae9199393f6f82cedfddfc247faa5c8476eab034e044f6ebb9adcdcf0ec03de1c46338f53ab6fa6f636cb97065" +
            "36c46a30766d2e195103050231c03ef38e1d65ff2eff2db154f7ced159b6dabd0b4150").hexToBytes()
        val enc = BluettiEncryption(stationSigningKeyDer = testK2)
        enc.msgChallenge(KexMessage(challengeMsg))
        val encrypted = enc.msgPeerPubkey(KexMessage(peerMsg)) // throws if the signature doesn't verify

        val plain = enc.aesDecrypt(encrypted, enc.unsecureAesKey!!, enc.unsecureAesIv)
        assertEquals("2a2a0580", plain.copyOfRange(0, 4).toHex(""))
        assertEquals(4 + 128 + 2, plain.size)
        val body = plain.copyOfRange(2, plain.size - 2)
        assertArrayEquals(BluettiEncryption.hexsum(body), plain.copyOfRange(plain.size - 2, plain.size))

        val l1Public = ("3059301306072a8648ce3d020106082a8648ce3d030107034200043f29e1b8b29d8422bbb0e0f09000cf2ee293" +
            "1da13cdac8129f8c09deac07f519b5ac5509ca3f3f59b234b7777a231ae595ca5aa1745fd7a62bc4d02037117dd1").hexToBytes()
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(l1Public)))
        verifier.update(plain.copyOfRange(4, 68) + enc.unsecureAesIv!!)
        assertTrue(verifier.verify(BluettiEncryption.rawToDer(plain.copyOfRange(68, 132))))
    }

    @Test
    fun derConversionRoundTrips() {
        val raw = ByteArray(64) { (it * 7 + 0x80).toByte() } // high bits set: needs sign bytes in DER
        assertArrayEquals(raw, BluettiEncryption.derToRaw(BluettiEncryption.rawToDer(raw)))
        val small = ByteArray(64).also { it[31] = 5; it[63] = 9 } // tiny r and s
        assertArrayEquals(small, BluettiEncryption.derToRaw(BluettiEncryption.rawToDer(small)))
    }
}
