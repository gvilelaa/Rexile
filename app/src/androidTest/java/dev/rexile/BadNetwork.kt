package dev.rexile

import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * A slow and unreliable network, for tests: it carries TCP to a server with [delayMs] each way, can cut every
 * connection or let them die without a word, and counts what the app sends. With a [downRate], everything that goes to
 * the app shares one bottleneck.
 */
class BadNetwork(
    private val host: String, private val port: Int, @Volatile var delayMs: Long = 0, @Volatile var downRate: Int = 0,
    /** Also counts both directions by kind of message, which means reading everything that goes to the app. */
    private val tally: WireTally? = null,
) {
    private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${listener.localPort}"
    @Volatile var up = true

    val connections = AtomicInteger()
    val bytesUp = AtomicLong()
    val bytesDown = AtomicLong()
    private val forwardedUp = AtomicLong()

    /** Holds everything back without losing it, as a gap in coverage does. It all arrives once this ends. */
    @Volatile var held = false

    /** Bytes per second that all connections share on the way up, or 0 for no limit. */
    @Volatile var uplink = 0
    /** How long a full uplink keeps data waiting before the sender has to slow down. */
    @Volatile var uplinkQueueMs = 1_000L
    private var uplinkFree = 0L

    @Synchronized private fun passUplink(n: Int): Long {
        uplinkFree = maxOf(uplinkFree, System.nanoTime()) + n * 1_000_000_000L / uplink
        return uplinkFree
    }

    /** Streams that began with a ticket, and those that went on from where they were. */
    val tickets = AtomicInteger()
    val resumes = AtomicInteger()

    /**
     * What waits at the bottleneck, in bytes. Once it's full this stops reading, so the rest backs up in the server's
     * own socket, as it does behind a slow link. An answer to the app goes behind all of that.
     */
    private val downQueue = 64 * 1024
    private val bottleneck = Any()
    private var busyUntil = 0L

    /** Waits until there's room at the bottleneck for [n] bytes, and returns when the last of them will have left it. */
    private fun leavesAt(n: Int): Long {
        while (true) {
            val rate = downRate
            if (rate == 0) {
                // What was in line at the old rate must not count once the link gets slow again.
                synchronized(bottleneck) { busyUntil = 0 }
                return System.nanoTime()
            }
            val full = synchronized(bottleneck) {
                val now = System.nanoTime()
                val start = maxOf(now, busyUntil)
                val over = start - now - downQueue * 1_000_000_000L / rate
                if (over <= 0) {
                    busyUntil = start + n * 1_000_000_000L / rate
                    return busyUntil
                }
                over
            }
            Thread.sleep(full / 1_000_000 + 1)
        }
    }

    /** Each piece of data takes up to this much longer, one way. The order stays, as in TCP, so one that's late holds up the rest. */
    @Volatile var jitterMs = 0L

    /** Called with the name of each message from the app, right after it left the app's socket. */
    @Volatile var onSent: ((String) -> Unit)? = null

    /** Called with what the terminal streams get, right after it was handed to the app's socket. One thread for each stream. */
    @Volatile var onStream: ((ByteArray) -> Unit)? = null

    /** Methods called, and other WebSocket messages by kind, with how many of each. */
    val sent = ConcurrentHashMap<String, AtomicInteger>()

    /** Gets the text of each request, for tests that count more than names. */
    @Volatile var heard: ((String) -> Unit)? = null

    private class Link(val a: Socket, val b: Socket) {
        @Volatile var dead = false
        @Volatile var lostUplink = false
        @Volatile var control = false
        fun blocked(from: Socket) = dead || (lostUplink && from === a)
    }
    private val links = Collections.synchronizedSet(HashSet<Link>())

    init {
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val a = listener.accept()
                    if (!up) { a.close(); continue }
                    connections.incrementAndGet()
                    thread(isDaemon = true) {
                        runCatching {
                            a.tcpNoDelay = true
                            // Loopback connects at once, so the trip that a real handshake takes is added here.
                            Thread.sleep(delayMs * 2)
                            val b = Socket()
                            // The kernel's read-ahead here would be one more queue, which a real path doesn't have.
                            if (downRate > 0) b.receiveBufferSize = 16 * 1024
                            b.connect(InetSocketAddress(host, port))
                            val link = Link(a, b.apply { tcpNoDelay = true })
                            links += link
                            val wire = tally?.Connection()
                            carry(link, a, link.b, bytesUp, Frames(link), wire?.up)
                            carry(link, link.b, a, bytesDown, null, wire?.down)
                        }.onFailure { runCatching { a.close() } }
                    }
                }
            }
        }
    }

    private fun carry(link: Link, from: Socket, to: Socket, count: AtomicLong, frames: Frames?, wire: WireTally.Connection.Side?) {
        val queue = LinkedBlockingQueue<Pair<Long, ByteArray>>()
        thread(isDaemon = true) {
            runCatching {
                val buf = ByteArray(16 * 1024)
                val input = from.getInputStream()
                while (true) {
                    val slow = from === link.b && downRate > 0
                    val n = input.read(buf, 0, if (slow) 1024 else buf.size)
                    if (n < 0) break
                    count.addAndGet(n.toLong())
                    frames?.add(buf, n)
                    wire?.add(buf, n)
                    val sent = when {
                        slow -> leavesAt(n)
                        frames != null && uplink > 0 && !link.blocked(from) -> passUplink(n)
                        else -> System.nanoTime()
                    }
                    if (!link.blocked(from)) queue.put(sent + (delayMs + if (jitterMs > 0) Random.nextLong(jitterMs) else 0) * 1_000_000 to buf.copyOf(n))
                    // On the way down, leavesAt has already waited for room.
                    val full = if (slow) 0L else (sent - System.nanoTime()) / 1_000_000 - uplinkQueueMs
                    if (full > 0) Thread.sleep(full)
                }
            }
            queue.put(System.nanoTime() + delayMs * 1_000_000 to ByteArray(0))
        }
        thread(isDaemon = true) {
            runCatching {
                val out: OutputStream = to.getOutputStream()
                while (true) {
                    val (due, data) = queue.take()
                    val wait = due - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                    while (held && !link.blocked(from)) Thread.sleep(5)
                    if (data.isEmpty()) break
                    if (link.blocked(from)) continue
                    out.write(data)
                    if (from === link.a) forwardedUp.addAndGet(data.size.toLong()) else if (!link.control) onStream?.invoke(data)
                }
            }
            if (!link.dead) { runCatching { from.close() }; runCatching { to.close() }; links -= link }
        }
    }

    /** Reads the app's masked WebSocket frames far enough to name them. */
    private inner class Frames(private val link: Link) {
        private var rest = ByteArray(0)
        private var open = false

        fun add(b: ByteArray, n: Int) {
            rest += b.copyOf(n)
            if (!open) {
                val header = String(rest, Charsets.ISO_8859_1)
                val i = header.indexOf("\r\n\r\n")
                // An SSH login never has one.
                if (i < 0) { if (rest.size > 16 * 1024) rest = ByteArray(0); return }
                link.control = header.startsWith("GET /api/control ")
                open = true
                rest = rest.copyOfRange(i + 4, rest.size)
            }
            while (rest.size >= 6) {
                var at = 2
                var len = (rest[1].toInt() and 127).toLong()
                if (len == 126L) {
                    if (rest.size < 8) return
                    len = ((rest[2].toLong() and 255) shl 8) or (rest[3].toLong() and 255)
                    at = 4
                } else if (len == 127L) {
                    if (rest.size < 14) return
                    len = (2..9).fold(0L) { v, i -> (v shl 8) or (rest[i].toLong() and 255) }
                    at = 10
                }
                val end = at + 4 + len.toInt()
                if (rest.size < end) return
                // An upload ends with an empty message.
                if (len > 0 && rest[0].toInt() and 15 == 2 && !link.control) when (len.toInt() to (rest[at + 4].toInt() xor rest[at].toInt())) {
                    17 to 1 -> tickets.incrementAndGet()
                    25 to 2 -> resumes.incrementAndGet()
                }
                val name = when (rest[0].toInt() and 15) {
                    9 -> "ping"
                    10 -> "pong"
                    8 -> "close"
                    2 -> "data"
                    else -> if (rest[0].toInt() and 0x40 != 0) "deflated" else {
                        val text = String(ByteArray(len.toInt()) { (rest[at + 4 + it].toInt() xor rest[at + (it and 3)].toInt()).toByte() })
                        heard?.invoke(text)
                        Regex("\"method\":\"([^\"]+)\"").find(text)?.groupValues?.get(1)?.substringAfter("superlogical.") ?: "hello"
                    }
                }
                sent.getOrPut(name) { AtomicInteger() }.incrementAndGet()
                onSent?.invoke(name)
                rest = rest.copyOfRange(end, rest.size)
            }
        }
    }

    val messages get() = sent.values.sumOf { it.get() }

    /** Seeing a method in the proxy's input doesn't mean it has left the delay queue yet. */
    fun forwarded(method: String) = sent.containsKey(method) && forwardedUp.get() >= bytesUp.get()

    fun reset() {
        connections.set(0); bytesUp.set(0); bytesDown.set(0); forwardedUp.set(0); sent.clear()
        tickets.set(0); resumes.set(0)
    }

    /** Ends every connection, as a network that's lost does. */
    fun cut() = synchronized(links) { links.toList() }.forEach { l ->
        listOf(l.a, l.b).forEach { s -> runCatching { s.setSoLinger(true, 0) }; runCatching { s.close() } }
        links -= l
    }.also { synchronized(bottleneck) { busyUntil = 0 } }

    /** Lets today's connections go silent without ending them, as a change of network can. New ones work. */
    fun strand() = synchronized(links) { links.forEach { it.dead = true } }

    /** Keep data flowing on the other sockets even though control requests no longer get through. */
    fun strandControl(uplinkOnly: Boolean = false) = synchronized(links) {
        val control = links.single { it.control }
        if (uplinkOnly) control.lostUplink = true else control.dead = true
    }

    /** The other way around: the streams go silent and the control connection goes on. */
    fun strandData() = synchronized(links) { links.forEach { if (!it.control) it.dead = true } }

    fun close() {
        up = false
        cut()
        listener.close()
    }

    override fun toString() = "conns=$connections up=${bytesUp}B down=${bytesDown}B messages=$messages ${sent.entries.sortedByDescending { it.value.get() }.joinToString { "${it.key}×${it.value}" }}"
}
