package dev.rexile.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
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
    private val eventChannel = Channel<RexEvent>(Channel.UNLIMITED)
    private val welcome = CompletableDeferred<Welcome>()
    private val closedFlag = AtomicBoolean()

    /** Completes with the reason once the socket is gone. */
    val closed = CompletableDeferred<Throwable>()
    val events: ReceiveChannel<RexEvent> = eventChannel
    lateinit var info: Welcome
        private set

    private lateinit var socket: WebSocket
    private val opened = CompletableDeferred<Unit>()

    /** When the oldest request was sent that nothing has followed, by [System.nanoTime], or 0. The server answers every request. */
    @Volatile var askedAt = 0L
        private set

    /** How much has been sent since [askedAt], which takes a while on a slow network. */
    @Volatile var askedBytes = 0L
        private set

    /** Wakes whoever watches over this connection, when a request begins a wait. */
    val asked = Channel<Unit>(Channel.CONFLATED)

    override fun onOpen(webSocket: WebSocket, response: Response) {
        opened.complete(Unit)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        route.heard()
        askedAt = 0
        askedBytes = 0
        val m = RexJson.parseToJsonElement(text) as? JsonObject ?: return
        when (m.str("type")) {
            "welcome" -> {
                if (m.str("protocol") != CONTROL_PROTOCOL) {
                    fail(RexException("protocol", "This server speaks ${m.str("protocol")}, not $CONTROL_PROTOCOL."))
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
                val d = waiting.remove(m.str("id") ?: return) ?: return
                val err = m.obj("error")
                if (err != null) {
                    d.completeExceptionally(
                        RexException(err.str("code") ?: "internal", err.str("message") ?: "The request failed.", err.int("status") ?: 0),
                    )
                } else {
                    d.complete(m["payload"] as? JsonObject ?: JsonObject(emptyMap()))
                }
            }
            "event" -> {
                val p = m.obj("payload") ?: return
                eventChannel.trySend(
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
                403 -> RexException("forbidden", "The server doesn't let this device in. Check who may reach it on your tailnet.", 403)
                else -> RexException("http", "This address answered with HTTP ${response.code}, so it isn't a Rex server.", response.code)
            },
        )
    }

    private fun fail(cause: Throwable) {
        if (!closedFlag.compareAndSet(false, true)) return
        opened.completeExceptionally(cause)
        welcome.completeExceptionally(cause)
        waiting.values.forEach { it.completeExceptionally(IOException("The connection dropped.", cause)) }
        waiting.clear()
        eventChannel.close()
        closed.complete(cause)
    }

    /** Starts the wait before sending, because the answer can be back before this thread goes on. */
    private fun sendTimed(text: String): Boolean {
        askedBytes += text.length
        if (askedAt == 0L) {
            askedAt = System.nanoTime()
            asked.trySend(Unit)
        }
        return socket.send(text)
    }

    /** Queues a request at once, in call order, and returns its pending result. */
    fun send(method: String, payload: JsonObject? = null): CompletableDeferred<JsonObject> {
        val id = nextId.incrementAndGet().toString()
        val result = CompletableDeferred<JsonObject>()
        waiting[id] = result
        result.invokeOnCompletion { if (result.isCancelled) waiting.remove(id, result) }
        val text = buildJsonObject {
            put("type", "request")
            put("id", id)
            put("method", method)
            if (payload != null) put("payload", payload)
        }.toString()
        // Going over the limit closes the whole connection, so fail only this request.
        val max = if (::info.isInitialized) info.maxMessageBytes else 65536
        if (text.length > max || (text.length * 3L > max && text.encodeToByteArray().size > max)) {
            waiting.remove(id)
            result.completeExceptionally(RexException("too_large", "That's too large to send in one message.", 413))
        } else if (closedFlag.get() || !sendTimed(text)) {
            waiting.remove(id)
            result.completeExceptionally(IOException("Not connected."))
        }
        return result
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

fun jsonOrNull(e: JsonElement?): JsonObject? = if (e == null || e is JsonNull) null else e as? JsonObject
