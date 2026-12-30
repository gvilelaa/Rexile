package dev.rexile

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Stands between the app and a server, and keeps terminal streams for a resume. A real server refuses to go on when
 * bytes were in flight, so where a stream breaks there is a matter of luck. Here the test decides how much of a
 * stream arrives and whether it may go on. It can also hold answers back on the control connection, to put events ahead
 * of them. Everything else passes through.
 */
class StreamRelay(private val host: String, private val port: Int) {
    private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${listener.localPort}"

    /** Whether new terminal connections get through. */
    @Volatile var up = true
    @Volatile var refuse = false

    /** How many bytes of each stream may reach the app. */
    @Volatile var limit = Long.MAX_VALUE

    val started = AtomicInteger()
    val resumed = AtomicInteger()

    /** Bytes of the latest stream that were sent to the app. */
    @Volatile var sent = 0L
        private set

    /** Whether the latest stream was closed by the server, and the app has heard so. */
    @Volatile var ended = false
        private set

    /** Picks the control requests, as JSON, whose answers wait until this no longer picks them. Events go on. */
    @Volatile var hold: (String) -> Boolean = { false }

    private class Kept(val server: Socket, val welcome: ByteArray) {
        val bytes = ByteArrayOutputStream()
        @Volatile var ended: ByteArray? = null
    }
    private val kept = Collections.synchronizedMap(HashMap<String, Kept>())
    private val apps = Collections.synchronizedSet(HashSet<Socket>())
    private val others = Collections.synchronizedSet(HashSet<Socket>())

    init {
        thread(isDaemon = true) {
            runCatching { while (true) listener.accept().let { thread(isDaemon = true) { runCatching { serve(it) }; runCatching { it.close() } } } }
        }
    }

    private fun serve(app: Socket) {
        app.tcpNoDelay = true
        val input = DataInputStream(app.getInputStream().buffered())
        val head = head(input)
        if (head.startsWith("GET /api/control ")) return control(app, input, head)
        if (!head.startsWith("GET /api/data ") || TERMINAL !in head) return pass(app, input, head)
        if (!up) return
        apps += app
        val out = app.getOutputStream()
        val key = Regex("(?i)sec-websocket-key: *(\\S+)").find(head)!!.groupValues[1]
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\nSec-WebSocket-Protocol: $TERMINAL\r\n\r\n".toByteArray())
        val first = frame(input).second
        val stream: Kept
        var at = 0L
        if (first[0].toInt() == 1) {
            // A server would have noticed the drop by now. Until then it refuses a second stream.
            synchronized(kept) { kept.values.toList() }.forEach { old ->
                end(old)
                for (i in 1..200) if (old.ended == null) Thread.sleep(5)
            }
            val server = Socket(host, port).apply { tcpNoDelay = true }
            val from = DataInputStream(server.getInputStream().buffered())
            server.getOutputStream().write("GET /api/data HTTP/1.1\r\nHost: $host:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: $TERMINAL\r\n\r\n".toByteArray())
            head(from)
            send(server.getOutputStream(), 2, first, masked = true)
            val welcome = frame(from).second
            stream = Kept(server, welcome)
            if (welcome.size == 32) kept[token(welcome)] = stream else stream.ended = byteArrayOf(3, 0xE8.toByte())
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val (op, data) = frame(from)
                        if (op == 8) { stream.ended = data; break }
                        if (op <= 2) synchronized(stream) { stream.bytes.write(data) }
                    }
                }
            }
            sent = 0
            ended = false
            started.incrementAndGet()
        } else {
            val known = kept[token(first)]
            if (refuse || known == null) {
                send(out, 2, byteArrayOf(0x82.toByte(), 3))
                known?.let { end(it) }
                return
            }
            stream = known
            for (i in 0 until 8) at = at or ((first[17 + i].toLong() and 255) shl (8 * i))
            resumed.incrementAndGet()
        }
        send(out, 2, stream.welcome)
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val (op, data) = frame(input)
                    if (op == 9) synchronized(out) { send(out, 10, data) }
                    if (op == 8) { end(stream); break }
                }
            }
            runCatching { app.close() }
        }
        while (!app.isClosed) {
            val close = stream.ended
            val more = synchronized(stream) { stream.bytes.toByteArray() }
            val to = minOf(more.size.toLong(), limit)
            if (to > at) {
                synchronized(out) { send(out, 2, more.copyOfRange(at.toInt(), to.toInt())) }
                at = to
                sent = at
            } else if (close != null && at == more.size.toLong()) {
                synchronized(out) { send(out, 8, close) }
                ended = true
                Thread.sleep(200)
                return
            } else Thread.sleep(5)
        }
    }

    private fun control(app: Socket, input: DataInputStream, head: String) {
        val server = Socket(host, port).apply { tcpNoDelay = true }
        others += app
        // Without compression the answers can be told apart.
        server.getOutputStream().write(head.replace(Regex("(?i)sec-websocket-extensions:[^\r]*\r\n"), "").toByteArray(Charsets.ISO_8859_1))
        val asked = ConcurrentHashMap<String, String>()
        val out = app.getOutputStream()
        val id = Regex("\"id\":\"([^\"]+)\"")
        thread(isDaemon = true) {
            runCatching {
                val from = DataInputStream(server.getInputStream().buffered())
                out.write(head(from).toByteArray(Charsets.ISO_8859_1))
                while (true) {
                    val (op, data) = frame(from)
                    val request = if (op == 1) String(data).takeIf { it.startsWith("{\"type\":\"response\"") }?.let { asked.remove(id.find(it)!!.groupValues[1]) } else null
                    if (request == null || !hold(request)) synchronized(out) { send(out, op, data) }
                    else thread(isDaemon = true) {
                        while (hold(request)) Thread.sleep(5)
                        runCatching { synchronized(out) { send(out, op, data) } }
                    }
                }
            }
            runCatching { app.close() }
        }
        runCatching {
            while (true) {
                val (op, data) = frame(input)
                if (op == 1) String(data).let { r -> id.find(r)?.let { asked[it.groupValues[1]] = r } }
                send(server.getOutputStream(), op, data, masked = true)
            }
        }
        runCatching { server.close() }
    }

    private fun pass(app: Socket, input: DataInputStream, head: String) {
        val server = Socket(host, port).apply { tcpNoDelay = true }
        others += app
        server.getOutputStream().write(head.toByteArray(Charsets.ISO_8859_1))
        thread(isDaemon = true) {
            runCatching { server.getInputStream().copyTo(app.getOutputStream()) }
            runCatching { app.close() }
        }
        runCatching { input.copyTo(server.getOutputStream()) }
        runCatching { server.close() }
    }

    private fun end(s: Kept) {
        kept.values -= s
        runCatching { send(s.server.getOutputStream(), 8, byteArrayOf(3, 0xE8.toByte()), masked = true) }
    }

    private fun token(message: ByteArray) = message.copyOfRange(1, 17).joinToString("") { "%02x".format(it) }

    private fun head(input: DataInputStream): String {
        val b = StringBuilder()
        while (!b.endsWith("\r\n\r\n")) b.append(input.readUnsignedByte().toChar())
        return b.toString()
    }

    /** Extensions are never agreed on, so nothing is compressed. */
    private fun frame(input: DataInputStream): Pair<Int, ByteArray> {
        val op = input.readUnsignedByte() and 15
        val b = input.readUnsignedByte()
        val size = when (val n = b and 127) { 126 -> input.readUnsignedShort(); 127 -> input.readLong().toInt(); else -> n }
        val mask = if (b and 128 != 0) ByteArray(4).also(input::readFully) else null
        val data = ByteArray(size).also(input::readFully)
        if (mask != null) for (i in data.indices) data[i] = (data[i].toInt() xor mask[i and 3].toInt()).toByte()
        return op to data
    }

    private fun send(out: OutputStream, op: Int, data: ByteArray, masked: Boolean = false) {
        val b = ByteArrayOutputStream(data.size + 14)
        val flag = if (masked) 128 else 0
        b.write(128 or op)
        when {
            data.size < 126 -> b.write(flag or data.size)
            data.size < 65536 -> { b.write(flag or 126); b.write(data.size shr 8); b.write(data.size) }
            else -> { b.write(flag or 127); for (i in 7 downTo 0) b.write((data.size.toLong() shr (8 * i)).toInt()) }
        }
        // A mask of zeros leaves the data as it is.
        if (masked) b.write(ByteArray(4))
        b.write(data)
        out.write(b.toByteArray())
        out.flush()
    }

    /** Drops the terminal connections and keeps their streams. The control connection stays. */
    fun cut() = synchronized(apps) {
        apps.forEach { s -> runCatching { s.setSoLinger(true, 0) }; runCatching { s.close() } }
        apps.clear()
    }

    /** Ends everything but the terminal connections. New ones work. */
    fun cutControl() = synchronized(others) {
        others.forEach { runCatching { it.close() } }
        others.clear()
    }

    fun close() {
        up = false
        listener.close()
        cut()
        cutControl()
        synchronized(kept) { kept.values.toList() }.forEach { runCatching { it.server.close() } }
    }

    private companion object { const val TERMINAL = "rex.data.terminal.v1" }
}
