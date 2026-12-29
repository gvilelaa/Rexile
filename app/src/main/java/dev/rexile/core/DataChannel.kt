package dev.rexile.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.withTimeout
import dev.rexile.net.Route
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
            0x03 -> "The stream isn’t available any more."
            0x04 -> "The server is at its connection limit."
            else -> "The server refused the stream (reason $reason)."
        },
    )
}

/** One data WebSocket after its handshake. Bytes arrive in order through [incoming]. */
class DataChannel private constructor(private val route: Route) : WebSocketListener() {
    private lateinit var socket: WebSocket
    private val opened = CompletableDeferred<Unit>()

    /** When anything last arrived, by [System.nanoTime]. */
    @Volatile var heardAt = System.nanoTime()
        private set
    private val handshake = CompletableDeferred<Handshake.DataWelcome>()

    // OkHttp delivers messages on its reader thread. Slow consumers apply TCP
    // backpressure instead of buffering an entire transfer in the Java heap.
    val incoming = Channel<ByteString>(16)

    /** The close status, or -1 when the connection dropped without one. */
    val closed = CompletableDeferred<Int>()

    override fun onOpen(webSocket: WebSocket, response: Response) {
        opened.complete(Unit)
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        heardAt = System.nanoTime()
        route.heard()
        if (!handshake.isCompleted) {
            try {
                handshake.complete(Handshake.parse(bytes.toByteArray()))
            } catch (e: Exception) {
                handshake.completeExceptionally(e)
            }
            return
        }
        // Keep OkHttp's immutable segments. Only empty messages have a boundary (tunnel EOF).
        // Splitting large messages bounds the queued payload at 1 MiB, plus the current frame.
        val limit = 64 * 1024
        if (bytes.size <= limit) {
            incoming.trySendBlocking(bytes)
            return
        }
        var start = 0
        while (start < bytes.size) {
            val end = start + minOf(limit, bytes.size - start)
            if (incoming.trySendBlocking(bytes.substring(start, end)).isFailure) return
            start = end
        }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        end(code, reason)
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = end(-1, t.message)

    private fun end(code: Int, reason: String?) {
        val why = RexException("closed", reason ?: "The data connection closed.", code)
        opened.completeExceptionally(why)
        handshake.completeExceptionally(why)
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

    /** Gives up on a connection that went silent. What has arrived can still be read. */
    fun abort() = socket.cancel()

    /** Drops the connection and leaves the stream waiting for a resume. */
    fun drop() {
        incoming.cancel()
        socket.cancel()
    }

    val isOpen get() = opened.isCompleted

    /** Whether the connection ended, or never came to be. */
    val gone get() = closed.isCompleted

    /** Sends the first message, which the server waits 5 seconds for after [dial]. */
    suspend fun greet(firstMessage: ByteArray): Handshake.DataWelcome = try {
        withTimeout(25_000) {
            opened.await()
            socket.send(firstMessage.toByteString())
            handshake.await()
        }
    } catch (e: Throwable) {
        drop()
        throw e
    }

    companion object {
        /** Starts to open a socket and returns at once, so that the way is ready by the time there's a ticket. */
        fun dial(route: Route, protocol: String): DataChannel {
            val c = DataChannel(route)
            c.socket = route.data.newWebSocket(
                Request.Builder()
                    .url(route.url.newBuilder().encodedPath("/api/data").build())
                    .header("Sec-WebSocket-Protocol", protocol)
                    .build(),
                c,
            )
            return c
        }

        suspend fun open(route: Route, protocol: String, firstMessage: ByteArray): Pair<DataChannel, Handshake.DataWelcome> =
            dial(route, protocol).let { it to it.greet(firstMessage) }
    }
}
