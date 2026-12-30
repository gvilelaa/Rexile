package dev.rexile.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import dev.rexile.net.Route
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

const val API_REVISION = 69
const val CONTROL_PROTOCOL = "rex.control.v1"

class RexException(val code: String, message: String, val status: Int = 0) : Exception(message)

data class RexEvent(val seq: Long, val type: String, val payload: JsonObject)

data class ClientInfo(val name: String, val version: String, val label: String)

data class Welcome(
    val clientId: String?,
    val reconnectToken: String?,
    val resumed: Boolean,
    val apiRevision: Int,
    val maxMessageBytes: Int,
)

/**
 * One control WebSocket to a Rex server, speaking rex.control.v1.
 *
 * It lives as long as the socket does. [HostHub] owns reconnecting, because a
 * new socket needs a fresh read of the server's state anyway.
 */
class ControlConnection private constructor(
    private val route: Route,
) : WebSocketListener() {
    private val nextId = AtomicLong()
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    // The consumer never awaits RPCs in the event loop. Slow observers therefore backpressure the
    // socket without dropping ordered events. Cancel (rather than close) to release a blocked sender.
    private val eventChannel = Channel<RexEvent>(256)
    private val welcome = CompletableDeferred<Welcome>()
    private val closedFlag = AtomicBoolean()

    /** Completes with the reason once the socket is gone. */
    val closed = CompletableDeferred<Throwable>()

    /** Typing that the server hasn't answered. After a drop nobody can tell how much of it arrived. */
    private val unconfirmed = LinkedHashMap<String, Typed>()
    internal fun unconfirmed(): List<Typed> = synchronized(unconfirmed) { unconfirmed.values.toList() }

    val events: ReceiveChannel<RexEvent> = eventChannel
    lateinit var info: Welcome
        private set

    private lateinit var socket: WebSocket
    private val opened = CompletableDeferred<Unit>()

    private var latest: String? = null
    private var latestBytes = 0L

    /** Start of the current wait for a reply, by [System.nanoTime], or 0. */
    @Volatile var askedAt = 0L
        private set

    /** How much has been sent since [askedAt], which takes a while on a slow network. */
    @Volatile var askedBytes = 0L
        private set

    /** Wakes whoever watches over this connection, when a request begins a wait. */
    val asked = Channel<Unit>(Channel.CONFLATED)

    /** Includes time asleep, unlike the monotonic clock used for in-process request deadlines. */
    @Volatile var lastMessageMs = 0L
        private set

    override fun onOpen(webSocket: WebSocket, response: Response) {
        opened.complete(Unit)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        route.heard()
        lastMessageMs = android.os.SystemClock.elapsedRealtime()
        val m = RexJson.parseToJsonElement(text) as? JsonObject ?: return
        when (m.str("type")) {
            "welcome" -> {
                if (m.str("protocol") != CONTROL_PROTOCOL) {
                    fail(RexException("protocol", "This server uses ${m.str("protocol")}, but Rexile needs $CONTROL_PROTOCOL."))
                    webSocket.cancel()
                    return
                }
                val client = m.obj("client")
                info = Welcome(
                    clientId = client?.str("id"),
                    reconnectToken = client?.str("reconnect_token"),
                    resumed = client?.bool("resumed") ?: false,
                    apiRevision = m.int("api_revision") ?: 0,
                    maxMessageBytes = m.obj("limits")?.int("max_message_bytes") ?: 65536,
                )
                welcome.complete(info)
            }
            "response" -> {
                // Events can keep arriving after the uplink has failed. Only a reply proves
                // that a request reached Rex, including a key with no waiting coroutine.
                val id = m.str("id") ?: return
                replied(id)
                synchronized(unconfirmed) { unconfirmed.remove(id) }
                val d = waiting.remove(id) ?: return
                val err = m.obj("error")
                if (err != null) {
                    d.completeExceptionally(
                        RexException(err.str("code") ?: "internal", err.str("message") ?: "The server couldn’t complete the request.", err.int("status") ?: 0),
                    )
                } else {
                    d.complete(m["payload"] as? JsonObject ?: JsonObject(emptyMap()))
                }
            }
            "event" -> {
                val p = m.obj("payload") ?: return
                eventChannel.trySendBlocking(
                    RexEvent(m.long("seq") ?: 0, p.str("type").orEmpty(), p.obj("payload") ?: JsonObject(emptyMap())),
                )
            }
        }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(code.takeIf { it in 1000..4999 && it != 1005 && it != 1006 } ?: 1000, null)
        fail(RexException("closed", reason.ifEmpty { "The server closed the connection ($code)." }, code))
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        fail(
            when (response?.code) {
                null -> t
                403 -> RexException("forbidden", "The server doesn’t let this device in. Check who may reach it on your tailnet.", 403)
                else -> RexException("http", "This address answered with HTTP ${response.code}, so it isn’t a Rex server.", response.code)
            },
        )
    }

    private fun fail(cause: Throwable) {
        if (!closedFlag.compareAndSet(false, true)) return
        opened.completeExceptionally(cause)
        welcome.completeExceptionally(cause)
        waiting.values.forEach { it.completeExceptionally(IOException("The connection dropped.", cause)) }
        waiting.clear()
        eventChannel.cancel()
        closed.complete(cause)
    }

    /** Starts the wait before sending, because the answer can be back before this thread goes on. */
    @Synchronized private fun sendTimed(id: String, text: String): Boolean {
        latest = id
        latestBytes = text.length.toLong()
        askedBytes += text.length
        if (askedAt == 0L) {
            askedAt = System.nanoTime()
            asked.trySend(Unit)
        }
        return socket.send(text)
    }

    // An earlier reply proves progress, but may already have been in flight when the uplink
    // failed. Keep watching until a response covers the last write. No queue of key IDs needed.
    @Synchronized private fun replied(id: String) {
        if (latest == null) return
        if (id == latest) {
            latest = null
            askedBytes = 0
            askedAt = 0
        } else {
            askedBytes = maxOf(latestBytes, socket.queueSize())
            askedAt = System.nanoTime()
        }
    }

    /** Queues a request at once, in call order, and returns its pending result. */
    fun send(method: String, payload: JsonObject? = null): CompletableDeferred<JsonObject> =
        CompletableDeferred<JsonObject>().also { enqueue(method, payload, it) }

    /** Keys and resizes still get normal request IDs, but need no retained job per keystroke. */
    fun post(method: String, payload: JsonObject): Boolean = enqueue(method, payload, null)

    /** The same for what someone typed. False when it has to wait for another connection. */
    internal fun type(t: Typed): Boolean = enqueue(t.method, t.payload, null, t)

    private fun enqueue(method: String, payload: JsonObject?, result: CompletableDeferred<JsonObject>?, typed: Typed? = null): Boolean {
        val id = nextId.incrementAndGet().toString()
        val text = buildJsonObject {
            put("type", "request")
            put("id", id)
            put("method", method)
            if (payload != null) put("payload", payload)
        }.toString()
        // Going over the limit closes the whole connection, so fail only this request.
        val max = if (::info.isInitialized) info.maxMessageBytes else 65536
        if (text.length > max || (text.length * 3L > max && text.encodeToByteArray().size > max)) {
            result?.completeExceptionally(RexException("too_large", "That’s too large to send in one message.", 413))
            // Another connection wouldn't take it either.
            return typed != null
        }
        if (result != null) {
            waiting[id] = result
            result.invokeOnCompletion { if (result.isCancelled) waiting.remove(id, result) }
        }
        if (typed != null) synchronized(unconfirmed) { unconfirmed[id] = typed }
        if (!closedFlag.get() && sendTimed(id, text)) return true
        if (typed != null) synchronized(unconfirmed) { unconfirmed.remove(id) }
        if (result != null) {
            waiting.remove(id)
            result.completeExceptionally(IOException("Not connected."))
        }
        return false
    }

    suspend fun call(method: String, timeoutMs: Long = 15_000, build: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        call(method, buildJsonObject(build), timeoutMs)

    suspend fun call(method: String, payload: JsonObject, timeoutMs: Long = 15_000): JsonObject =
        withTimeout(timeoutMs) {
            val request = send(method, payload)
            try {
                request.await()
            } finally {
                if (!request.isCompleted) request.cancel()
            }
        }

    /** [clean] ends the client on the server now. Otherwise the server holds it for a resume. */
    fun close(clean: Boolean) {
        if (clean) socket.close(1000, null) else socket.cancel()
        fail(CancellationException("Closed by the app."))
    }

    /** Drops a connection that went silent. The server holds the client for a resume. */
    fun giveUp() {
        socket.cancel()
        fail(java.net.SocketTimeoutException("The server stopped answering."))
    }

    /** Introduces this app. The server waits 5 seconds for it after [dial]. */
    suspend fun greet(client: ClientInfo, reconnectToken: String?, timeoutMs: Long = 20_000) {
        // OkHttp leaves messages under 1 KiB uncompressed, as the protocol asks for a hello.
        socket.send(buildJsonObject {
            put("type", "hello")
            put("api_revision", API_REVISION)
            if (reconnectToken != null) put("reconnect_token", reconnectToken)
            putJsonObject("client") {
                put("kind", "app")
                put("platform", "other")
                put("name", client.name)
                put("version", client.version)
                put("label", client.label.take(40))
            }
        }.toString())
        try {
            withTimeout(timeoutMs) { welcome.await() }
        } catch (e: Throwable) {
            socket.cancel()
            throw e
        }
    }

    companion object {
        /** Opens the socket and says nothing yet, so that several addresses can be tried side by side. */
        suspend fun dial(route: Route, timeoutMs: Long = 25_000): ControlConnection {
            val c = ControlConnection(route)
            val request = Request.Builder()
                .url(route.url.newBuilder().encodedPath("/api/control").build())
                .header("Sec-WebSocket-Protocol", CONTROL_PROTOCOL)
                .build()
            c.socket = route.http.newWebSocket(request, c)
            try {
                withTimeout(timeoutMs) { c.opened.await() }
            } catch (e: Throwable) {
                c.socket.cancel()
                throw e
            }
            return c
        }
    }
}
