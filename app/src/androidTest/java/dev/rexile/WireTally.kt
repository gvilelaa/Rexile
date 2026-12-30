package dev.rexile

import dev.rexile.core.RexJson
import dev.rexile.core.obj
import dev.rexile.core.str
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.Inflater

/**
 * Splits what passes a [BadNetwork] by kind of message, in bytes as they came: compressed, and with the WebSocket's own
 * headers. It keeps names and sizes, and never what a message says. `>` is from the app and `<` to it.
 */
class WireTally {
    class Count(val messages: Int = 0, val bytes: Long = 0) {
        operator fun plus(n: Int) = Count(messages + 1, bytes + n)
    }

    private val counts = HashMap<String, Count>()

    @Synchronized private fun add(kind: String, bytes: Int) { counts[kind] = (counts[kind] ?: Count()) + bytes }

    /** What came by since the last time. */
    @Synchronized fun take(): Map<String, Count> = HashMap(counts).also { counts.clear() }

    inner class Connection {
        private val asked = ConcurrentHashMap<String, String>()
        @Volatile private var control = false
        val up = Side(true)
        val down = Side(false)

        inner class Side(private val fromApp: Boolean) {
            private var rest = ByteArray(0)
            private var open = false
            private var opaque = false
            private val arrow = if (fromApp) ">" else "<"

            // A message can come in several frames, with pings in between.
            private var parts = ByteArray(0)
            private var partsSize = 0
            private var squeezed = false

            fun add(b: ByteArray, n: Int) {
                if (opaque) return add("$arrow encrypted", n)
                rest += b.copyOf(n)
                if (!open) {
                    val head = String(rest, Charsets.ISO_8859_1)
                    if (!(if (fromApp) "GET " else "HTTP/").startsWith(head.take(if (fromApp) 4 else 5))) {
                        opaque = true
                        add("$arrow encrypted", rest.size)
                        rest = ByteArray(0)
                        return
                    }
                    val end = head.indexOf("\r\n\r\n")
                    if (end < 0) return
                    if (fromApp) control = head.startsWith("GET /api/control ")
                    add("$arrow upgrade", end + 4)
                    open = true
                    rest = rest.copyOfRange(end + 4, rest.size)
                }
                var from = 0
                while (true) from += frame(from).also { if (it == 0) { rest = rest.copyOfRange(from, rest.size); return } }
            }

            /** Counts the frame at [from] and returns its size, or 0 when it isn't all there yet. */
            private fun frame(from: Int): Int {
                fun byte(i: Int) = rest[from + i].toInt() and 255
                if (rest.size - from < 2) return 0
                val short = byte(1) and 127
                val lengthBytes = when (short) { 126 -> 2; 127 -> 8; else -> 0 }
                val masked = byte(1) and 128 != 0
                val at = 2 + lengthBytes + if (masked) 4 else 0
                if (rest.size - from < at) return 0
                val length = if (lengthBytes == 0) short else (0 until lengthBytes).fold(0) { v, i -> (v shl 8) or byte(2 + i) }
                if (rest.size - from < at + length) return 0
                val op = byte(0) and 15
                if (op >= 8 || !control) {
                    add("$arrow " + when (op) { 8 -> "close"; 9 -> "ping"; 10 -> "pong"; else -> "stream" }, at + length)
                    return at + length
                }
                if (op != 0) {
                    parts = ByteArray(0)
                    partsSize = 0
                    squeezed = byte(0) and 0x40 != 0
                }
                parts += ByteArray(length) { i -> (byte(at + i) xor if (masked) byte(at - 4 + (i and 3)) else 0).toByte() }
                partsSize += at + length
                if (byte(0) and 128 != 0) {
                    add("$arrow " + runCatching { name(if (squeezed) inflate(parts) else parts) }.getOrDefault("unknown"), partsSize)
                    parts = ByteArray(0)
                }
                return at + length
            }

            private fun name(text: ByteArray): String {
                val m = RexJson.parseToJsonElement(text.decodeToString()) as JsonObject
                fun String.short() = substringAfter("superlogical.")
                return when (val type = m.str("type")) {
                    "request" -> m.str("method")!!.short().also { asked[m.str("id")!!] = it }
                    "response" -> "reply ${asked.remove(m.str("id"))}"
                    "event" -> {
                        val e = m.obj("payload")!!
                        if (e.str("type") != "session_event") return "event ${e.str("type")}"
                        val inner = e.obj("payload")!!.obj("event")!!
                        "event " + if (inner.str("type") == "block_event") inner.obj("payload")!!.str("name") else inner.str("type")
                    }
                    else -> "$type"
                }
            }
        }
    }

    /** Neither side keeps its dictionary between messages. */
    private fun inflate(b: ByteArray): ByteArray {
        val z = Inflater(true)
        z.setInput(b + byteArrayOf(0, 0, -1, -1))
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) z.inflate(buf).let { if (it == 0) { z.end(); return out.toByteArray() } else out.write(buf, 0, it) }
    }
}
