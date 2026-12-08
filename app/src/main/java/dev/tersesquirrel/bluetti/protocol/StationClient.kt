package dev.tersesquirrel.bluetti.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** A user-presentable failure talking to the station. */
open class StationError(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The GATT link: FF02 to write requests, FF01 notifications for responses. */
interface StationTransport {
    val isConnected: Boolean

    /** Connect, find the characteristics and subscribe; notifications go to [onNotify]. */
    suspend fun open(onNotify: (ByteArray) -> Unit, onDisconnect: () -> Unit)

    /** Write with response. */
    suspend fun write(data: ByteArray)

    suspend fun close()
}

/**
 * One persistent connection to a Bluetti power station (Modbus over GATT).
 *
 * Responses may arrive split over several notifications. Encrypted stations
 * start a key exchange right after we subscribe; every frame is then wrapped in
 * AES. All state lives on one single-threaded dispatcher, so notifications from
 * Binder threads and requests from the monitor never race.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StationClient(
    private val transport: StationTransport,
    private val encryptedHint: Boolean?,
    private val onDisconnect: () -> Unit = {},
    private val log: (String) -> Unit = {},
    private val encryptionFactory: () -> BluettiEncryption = { BluettiEncryption() },
) {
    private val confined = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + confined)
    private val notifications = Channel<ByteArray>(Channel.UNLIMITED)
    private var processor: Job? = null
    private val lock = Mutex()

    private var encryption: BluettiEncryption? = null
    private var encBuffer = ByteArray(0)
    private var handshakeDone = CompletableDeferred<Unit>()
    private var challengeSeen = CompletableDeferred<Unit>()
    private var handshakeError: String? = null

    private var pendingCmd: ModbusCommand? = null
    private var pendingResult: CompletableDeferred<ByteArray>? = null
    private var response = ByteArray(0)

    @Volatile private var closing = false

    val isConnected: Boolean get() = transport.isConnected
    @Volatile var isEncrypted: Boolean = false; private set

    // ------------------------------------------------------------ connection

    suspend fun connect() = withContext(confined) {
        closing = false
        encryption = if (encryptedHint == true) encryptionFactory() else null
        isEncrypted = encryption != null
        processor = scope.launch { for (data in notifications) onNotified(data) }

        log("Connecting…")
        try {
            transport.open(
                onNotify = { notifications.trySend(it) },
                onDisconnect = { scope.launch { disconnected() } },
            )
        } catch (e: StationError) {
            safeClose()
            throw e
        } catch (e: Exception) {
            safeClose()
            throw StationError("Cannot connect: ${e.message ?: e::class.simpleName}", e)
        }
        log("Subscribed to notifications")

        // Encrypted stations send their challenge right after we subscribe. If the
        // scan did not tell us, give it a moment to show up.
        if (encryptedHint == null) {
            if (withTimeoutOrNull(2500) { challengeSeen.await() } == null) {
                log("No key-exchange challenge: plain (unencrypted) protocol")
            }
        }

        if (encryption != null) {
            if (withTimeoutOrNull(15_000) { handshakeDone.await() } == null) {
                safeClose()
                throw StationError(
                    "Encryption handshake did not finish. Close the BLUETTI app " +
                        "(the station accepts one connection at a time) and try again."
                )
            }
            handshakeError?.let {
                safeClose()
                throw StationError("Encryption handshake failed: $it")
            }
            log("Encryption handshake complete")
        }
    }

    suspend fun disconnect() {
        closing = true
        withContext(confined) { safeClose() }
        scope.cancel()
    }

    private suspend fun safeClose() {
        failPending(StationError("Disconnected"))
        try {
            transport.close()
        } catch (e: Exception) {
            log("Disconnect error (ignored): ${e.message}")
        }
    }

    private fun disconnected() {
        log(if (closing) "Connection closed" else "Connection lost")
        failPending(StationError("Connection lost"))
        if (!handshakeDone.isCompleted) {
            handshakeError = "connection lost"
            handshakeDone.complete(Unit)
        }
        if (!closing) onDisconnect()
    }

    // --------------------------------------------------------------- requests

    /** Read [count] 16-bit registers from [address]; returns the raw payload. */
    suspend fun read(address: Int, count: Int, timeoutMs: Long = 5000): ByteArray {
        val cmd = ReadCommand(address, count)
        return cmd.parseResponse(request(cmd, timeoutMs))
    }

    /** Write one 16-bit register (Modbus function 6). */
    suspend fun write(address: Int, value: Int, timeoutMs: Long = 5000) {
        request(WriteCommand(address, value), timeoutMs)
    }

    private suspend fun request(cmd: ModbusCommand, timeoutMs: Long): ByteArray = lock.withLock {
        val (data, result) = withContext(confined) {
            if (!transport.isConnected) throw StationError("Not connected")
            var data = cmd.bytes
            encryption?.let { enc ->
                if (!enc.isReadyForCommands) throw StationError("Encryption handshake not finished")
                data = enc.aesEncrypt(data, enc.secureAesKey!!, null)
            }
            val result = CompletableDeferred<ByteArray>()
            pendingCmd = cmd
            pendingResult = result
            response = ByteArray(0)
            data to result
        }
        val resp = try {
            log("TX ${cmd.bytes.toHex()}")
            writeRaw(data)
            withTimeout(timeoutMs) { result.await() }
        } catch (e: TimeoutCancellationException) {
            throw StationError("No response from the power station")
        } finally {
            withContext(confined) {
                if (pendingResult === result) {
                    pendingCmd = null
                    pendingResult = null
                }
            }
        }
        if (!cmd.isValidResponse(resp)) throw StationError("Bad checksum in response")
        if (cmd.isExceptionResponse(resp)) {
            throw StationError("Station refused the request (Modbus code ${resp[2].toInt() and 0xFF})")
        }
        resp
    }

    private suspend fun writeRaw(data: ByteArray) {
        try {
            transport.write(data)
        } catch (e: StationError) {
            throw e
        } catch (e: Exception) {
            throw StationError("Write failed: ${e.message ?: e::class.simpleName}", e)
        }
    }

    private fun failPending(err: Exception) {
        pendingResult?.let { if (!it.isCompleted) it.completeExceptionally(err) }
    }

    // ---------------------------------------------------------- notifications

    private fun onNotified(data: ByteArray) {
        if (encryption == null && encryptedHint != false && response.isEmpty() && isChallenge(data)) {
            log("Station uses BLE encryption; starting key exchange")
            encryption = encryptionFactory()
            isEncrypted = true
        }
        if (encryption == null) {
            deliver(data)
            return
        }
        try {
            handleEncrypted(data)
        } catch (e: Exception) { // crypto/protocol errors end the session
            val reason = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "error"
            log("Encryption error: $reason")
            handshakeError = reason
            handshakeDone.complete(Unit)
            failPending(StationError("Encryption error: $reason"))
        }
    }

    private fun handleEncrypted(data: ByteArray) {
        val enc = encryption!!

        if (encBuffer.isEmpty() && data.size >= 5 && data.startsWith(BluettiEncryption.KEX_MAGIC)) {
            val msg = KexMessage(data)
            when (msg.type) {
                BluettiEncryption.CHALLENGE -> {
                    if (enc.isReadyForCommands) throw IllegalStateException("station restarted the key exchange")
                    challengeSeen.complete(Unit)
                    val reply = enc.msgChallenge(msg) ?: throw IllegalStateException("bad challenge")
                    sendSoon(reply)
                }
                BluettiEncryption.CHALLENGE_ACCEPTED -> log("Challenge accepted")
            }
            return
        }

        if (enc.unsecureAesKey == null) return // encrypted data before a challenge: not for us

        encBuffer += data
        while (true) {
            val length = encryptedFrameLength(encBuffer, enc.secureAesKey != null) ?: return
            if (encBuffer.size < length) return
            val frame = encBuffer.copyOfRange(0, length)
            encBuffer = encBuffer.copyOfRange(length, encBuffer.size)
            val (key, iv) = enc.keyIv()
            val plain = enc.aesDecrypt(frame, key, iv)

            if (plain.size >= 5 && plain.startsWith(BluettiEncryption.KEX_MAGIC)) {
                val msg = KexMessage(plain)
                when (msg.type) {
                    BluettiEncryption.PEER_PUBKEY -> sendSoon(enc.msgPeerPubkey(msg))
                    BluettiEncryption.PUBKEY_ACCEPTED -> {
                        enc.msgKeyAccepted(msg)
                        handshakeDone.complete(Unit)
                    }
                }
                continue
            }
            deliver(plain)
        }
    }

    private fun sendSoon(data: ByteArray) {
        scope.launch {
            try {
                writeRaw(data)
            } catch (e: StationError) {
                handshakeError = e.message ?: "write failed"
                handshakeDone.complete(Unit)
            }
        }
    }

    /** Collect a (decrypted) Modbus response. */
    private fun deliver(data: ByteArray) {
        val cmd = pendingCmd ?: return
        val result = pendingResult ?: return
        if (result.isCompleted) return
        response += data
        val size = cmd.expectedSize(response)
        if (response.size >= size) {
            val resp = response.copyOfRange(0, size)
            log("RX ${resp.toHex()}")
            result.complete(resp)
        }
    }

    companion object {
        /** The station's plain key-exchange challenge: ``2a 2a 01 04 <4 bytes> <sum>``. */
        fun isChallenge(data: ByteArray): Boolean =
            data.size == 10 &&
                data[0] == 0x2a.toByte() && data[1] == 0x2a.toByte() &&
                data[2] == 0x01.toByte() && data[3] == 0x04.toByte() &&
                BluettiEncryption.hexsum(data.copyOfRange(2, 8)).contentEquals(data.copyOfRange(8, 10))

        /** Total length of the encrypted frame at the start of [buffer]. */
        fun encryptedFrameLength(buffer: ByteArray, secure: Boolean): Int? {
            if (buffer.size < 2) return null
            val length = ((buffer[0].toInt() and 0xFF) shl 8) or (buffer[1].toInt() and 0xFF)
            val header = if (secure) 6 else 2
            val block = BluettiEncryption.AES_BLOCK_SIZE
            return header + (length + block - 1) / block * block
        }
    }
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
