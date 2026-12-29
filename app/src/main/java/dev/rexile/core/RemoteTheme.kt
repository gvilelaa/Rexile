package dev.rexile.core

import dev.rexile.term.TermTheme
import dev.rexile.term.blend
import dev.rexile.term.parseHex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8

/**
 * Reads the colors of a terminal without claiming it or replaying its scrollback. With an [owner], only if the
 * terminal is still theirs, because the colors are always the owner's.
 */
internal suspend fun HostHub.readTheme(sessionId: String, blockId: String, owner: String? = null): TermTheme? = withTimeoutOrNull(5_000) {
    ensureAttached(sessionId)
    val route = route()
    val ticket = ticket(sessionId, blockId, "terminal", TERMINAL_PROTOCOL)
    val (stream, welcome) = DataChannel.open(route, TERMINAL_PROTOCOL, Handshake.hello(ticket))
    try {
        val reader = ThemeReader(welcome.nonce)
        for (chunk in stream.incoming) {
            reader.feed(chunk)?.let { return@withTimeoutOrNull it }
            if (reader.resized && owner != null && reader.owner != owner) return@withTimeoutOrNull null
            // Built-in colors have no theme message. Allow a split message to arrive.
            if (reader.resized) {
                return@withTimeoutOrNull withTimeoutOrNull(500) tailRead@{
                    for (tail in stream.incoming) reader.feed(tail)?.let { return@tailRead it }
                    null
                }
            }
        }
        null
    } finally {
        stream.finish()
    }
}

internal class ThemeReader(nonce: ULong) {
    private val prefix = "\u001b_rex1;$nonce;".encodeUtf8()
    private val end = "\u001b\\".encodeUtf8()
    private val buffer = Buffer()
    var resized = false
        private set

    /** The client that decides the terminal's size and colors. */
    var owner: String? = null
        private set

    fun feed(chunk: ByteString): TermTheme? {
        buffer.write(chunk)
        while (true) {
            val start = buffer.indexOf(prefix)
            if (start < 0) {
                buffer.skip((buffer.size - prefix.size + 1).coerceAtLeast(0))
                return null
            }
            buffer.skip(start)
            val stop = buffer.indexOf(end, prefix.size.toLong())
            if (stop < 0) {
                if (buffer.size > 16_384) buffer.clear()
                return null
            }
            buffer.skip(prefix.size.toLong())
            val json = buffer.readUtf8(stop - prefix.size)
            buffer.skip(end.size.toLong())
            val message = runCatching { RexJson.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: continue
            when (message.str("type")) {
                "resize" -> {
                    resized = true
                    owner = message.str("owner")
                }
                "theme" -> if (resized) return parseTheme(message)
            }
        }
    }

    private fun parseTheme(o: JsonObject): TermTheme? {
        val bg = o.str("background")?.let(::parseHex) ?: return null
        val fg = o.str("foreground")?.let(::parseHex) ?: return null
        val cursor = o.str("cursor")?.let(::parseHex) ?: fg
        // Rex lists only changes from Ghostty's palette, even for ANSI 0–15.
        val ansi = ("1d1f21 cc6666 b5bd68 f0c674 81a2be b294bb 8abeb7 c5c8c6 " +
            "666666 d54e53 b9ca4a e7c547 7aa6da c397d8 70c0b1 eaeaea").split(' ').map { parseHex(it)!! }.toMutableList()
        val extended = HashMap<Int, Int>()
        for (entry in o.arr("palette")) {
            val pair = (entry as? JsonPrimitive)?.content ?: continue
            val index = pair.substringBefore('=').toIntOrNull() ?: continue
            val color = parseHex(pair.substringAfter('=')) ?: continue
            if (index in ansi.indices) ansi[index] = color else if (index in 16..255) extended[index] = color
        }
        return TermTheme("Rex", bg, fg, cursor, blend(bg, fg, 0.25), ansi, custom = true, extended = extended)
    }
}
