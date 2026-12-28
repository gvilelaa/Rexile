package dev.rexile.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val TERMINAL_PROTOCOL = "rex.data.terminal.v1"
const val BYTES_PROTOCOL = "rex.data.bytes.v1"

object Handshake {
    data class DataWelcome(val token: ByteArray, val retainMs: Long, val nonce: ULong)

    fun hello(ticket: String): ByteArray {
        val raw = java.util.Base64.getUrlDecoder().decode(ticket)
        require(raw.size == 16) { "A ticket is 16 bytes, not ${raw.size}." }
        return byteArrayOf(0x01) + raw
    }

    fun resume(token: ByteArray, received: Long): ByteArray =
        ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN).put(0x02).put(token).putLong(received).array()

    /** Returns the welcome, or throws with the server's reason. */
    fun parse(m: ByteArray): DataWelcome {
        if (m.size == 2 && m[0] == 0x82.toByte()) throw Rejected(m[1].toInt() and 0xff)
        if (m.size != 32 || m[0] != 0x81.toByte()) throw RexException("handshake", "The server sent a malformed handshake.")
        val b = ByteBuffer.wrap(m).order(ByteOrder.LITTLE_ENDIAN)
        return DataWelcome(
            token = m.copyOfRange(1, 17),
            retainMs = b.getInt(20).toLong() and 0xffffffffL,
            nonce = b.getLong(24).toULong(),
        )
    }

    class Rejected(val reason: Int) : Exception(
        when (reason) {
            0x01 -> "The ticket expired or was already used."
            0x02 -> "This device already shows that terminal."
            0x03 -> "The stream isn't available any more."
            0x04 -> "The server is at its connection limit."
            else -> "The server refused the stream (reason $reason)."
        },
    )
}

/** One data WebSocket after its handshake. Bytes arrive in order through [incoming]. */
class DataChannel private constructor() : WebSocketListener() {
    private lateinit var first: ByteArray
    private lateinit var socket: WebSocket
    private val handshake = CompletableDeferred<Handshake.DataWelcome>()

    // OkHttp delivers messages on its reader thread. Slow consumers apply TCP
    // backpressure instead of buffering an entire transfer in the Java heap.
    val incoming = Channel<ByteArray>(16)

    /** The close status, or -1 when the connection dropped without one. */
    val closed = CompletableDeferred<Int>()

    override fun onOpen(webSocket: WebSocket, response: Response) {
        webSocket.send(first.toByteString())
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        if (!handshake.isCompleted) {
            try {
                handshake.complete(Handshake.parse(bytes.toByteArray()))
            } catch (e: Exception) {
                handshake.completeExceptionally(e)
            }
            return
        }
        incoming.trySendBlocking(bytes.toByteArray())
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        end(code, reason)
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = end(-1, t.message)

    private fun end(code: Int, reason: String?) {
        handshake.completeExceptionally(RexException("closed", reason ?: "The data connection closed.", code))
        incoming.close()
        closed.complete(code)
    }

    fun send(data: ByteString): Boolean = socket.send(data)
    val queued: Long get() = socket.queueSize()

    /** Ends the stream on the server. */
    fun finish() {
        incoming.cancel()
        socket.close(1000, null)
    }

    /** Drops the connection and leaves the stream waiting for a resume. */
    fun drop() {
        incoming.cancel()
        socket.cancel()
    }

    companion object {
        suspend fun open(
            url: HttpUrl,
            http: OkHttpClient,
            protocol: String,
            firstMessage: ByteArray,
        ): Pair<DataChannel, Handshake.DataWelcome> {
            val c = DataChannel()
            c.first = firstMessage
            c.socket = http.newWebSocket(
                Request.Builder()
                    .url(url.newBuilder().encodedPath("/api/data").build())
                    .header("Sec-WebSocket-Protocol", protocol)
                    .build(),
                c,
            )
            return try {
                c to withTimeout(12_000) { c.handshake.await() }
            } catch (e: Throwable) {
                c.drop()
                throw e
            }
        }
    }
}
