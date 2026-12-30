package dev.rexile.core

import dev.rexile.term.Links
import dev.rexile.term.NativeTerminal
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** A key or a paste. [plain] is text that stays on the line, where someone can still change it. */
internal class Typed private constructor(
    val sessionId: String, val blockId: String, val method: String, val payload: JsonObject, val text: String?, val plain: Boolean,
) {
    companion object {
        fun key(sessionId: String, blockId: String, e: KeyInput, prefix: List<String>): Typed {
            val chord = e.ctrl || e.alt || e.meta || prefix.isNotEmpty()
            val payload = buildJsonObject {
                put("session_id", sessionId)
                put("block_id", blockId)
                put("key", e.toJson())
                if (prefix.isNotEmpty()) putJsonArray("prefix") { prefix.forEach { add(it) } }
            }
            val text = when {
                // Agents start a line with it, and a draft would run the two lines together.
                e.key == "key_j" && e.ctrl && !e.alt && !e.shift && !e.meta && prefix.isEmpty() -> "\n"
                chord -> null
                e.text.isNotEmpty() -> e.text
                e.key == "enter" -> "\n"
                e.key == "backspace" -> "\b"
                else -> null
            }
            return Typed(sessionId, blockId, "client.key", payload, text, plain = !chord && e.text.isNotEmpty())
        }

        fun paste(sessionId: String, blockId: String, text: String) = Typed(sessionId, blockId, "block.event", buildJsonObject {
            put("session_id", sessionId)
            put("block_id", blockId)
            putJsonObject("event") {
                put("type", "paste")
                putJsonObject("payload") { put("text", text) }
            }
        }, text, plain = false)

        /** What [all] would have written, to keep it for later. Null when there's nothing worth keeping. */
        fun text(all: List<Typed>): String? = buildString {
            for (t in all) when (t.text) {
                null -> {}
                "\b" -> if (isNotEmpty()) setLength(offsetByCodePoints(length, -1))
                else -> append(t.text)
            }
        }.trimEnd('\n').ifBlank { null }
    }
}

/** A terminal's rows and cursor. [secret] means that the program hides what's typed, and then nothing else is known. */
data class Shown(val cols: Int, val rows: List<String>, val x: Int, val y: Int, val secret: Boolean = false) {
    val blank get() = rows.all { it.isEmpty() }

    /** The screen as one line, with a place for every cell. */
    private val flat by lazy { rows.joinToString("") { it.padEnd(cols) } }
    private val cursor get() = (y * cols + x).coerceIn(0, flat.length)

    /**
     * Whether [now] is this same screen, give or take the echo of [unconfirmed] keys. They may have arrived all,
     * in part or not at all, and can have wrapped onto new rows and moved the older ones up.
     */
    fun leadsTo(now: Shown, unconfirmed: String?): Boolean {
        if (rows == now.rows && (now.y < 0 || x == now.x && y == now.y)) return true
        if (unconfirmed.isNullOrEmpty() || rows.size != now.rows.size || y < 0 || now.y < 0) return false
        val before = flat.substring(0, cursor)
        val after = flat.substring(cursor).trimEnd()
        val there = now.flat.substring(0, now.cursor)
        if (now.flat.substring(now.cursor).trimEnd() != after) return false
        return (0..y).any { gone ->
            val kept = before.drop(gone * cols)
            there.length > kept.length && there.startsWith(kept) && there.substring(kept.length) in unconfirmed
        }
    }

    companion object {
        val hidden = Shown(0, emptyList(), -1, -1, secret = true)

        fun of(f: NativeTerminal.Frame, term: NativeTerminal): Shown =
            if (f.passwordInput) hidden else Shown(f.cols, fill(Links.screenText(f, term).split('\n').map { it.trimEnd() }, f.rows), f.cursorX, f.cursorY)

        private fun fill(rows: List<String>, count: Int) = rows + List((count - rows.size).coerceAtLeast(0)) { "" }

        private val place = Regex("\u001b\\[(\\d+);(\\d+)H")
        private val skip = Regex("\u001b\\[(\\d+)C")
        private val sequence = Regex("\u001b(?:\\[[0-?]*[ -/]*[@-~]|[\\]P_^X][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|[ -/]+[0-~]|[0-~])")

        /** The screen at the end of what `format` gives as escape sequences, which has every row, even the empty ones. */
        fun parse(vt: String, cols: Int, rows: Int): Shown? {
            val all = vt.split('\n')
            if (rows <= 0 || all.size < rows) return null
            val at = place.findAll(all.last()).lastOrNull()
            return Shown(
                cols, all.takeLast(rows).map { row -> row.replace(skip) { " ".repeat(it.groupValues[1].toInt().coerceAtMost(cols)) }.replace(sequence, "").trimEnd() },
                at?.let { it.groupValues[2].toInt() - 1 } ?: -1, at?.let { it.groupValues[1].toInt() - 1 } ?: -1,
            )
        }
    }
}

/** Why something that was typed didn't go out. */
enum class Unsent {
    /** It would have answered a question or a password prompt, and those never wait. */
    Asked,

    /** The terminal shows or runs something else by now. */
    Changed,

    /** The connection took too long to come back, or too much was typed in the meantime. */
    Late,

    /** The pane is gone. */
    Closed,

    /** Keys from right before the drop may be missing, so what would act on the line stayed behind. */
    Unsure,
}

/**
 * What someone types at one terminal while its server is away. It goes out in order, once, if the terminal is still as it
 * was, and otherwise not at all: the end of a line can mean something else without its start.
 */
internal class TypeAhead(private val before: BlockInfo?) {
    private class Waiting(val at: Long, val typed: Typed)
    private val waiting = ArrayList<Waiting>()
    private val seen = ArrayList<Shown>()
    private val unconfirmed = ArrayList<Typed>()
    private var spoiled = false

    val isEmpty get() = waiting.isEmpty()
    val sessionId get() = waiting.first().typed.sessionId

    /** The size of the screen that someone typed at. */
    val size get() = seen.lastOrNull()?.let { it.cols to it.rows.size }

    fun add(t: Typed, screen: Shown?, now: Long) {
        if (waiting.size >= LIMIT) spoiled = true
        // Past the limit it won't be sent, but someone gets it back.
        if (waiting.size < LIMIT * 4) waiting += Waiting(now, t)
        if (screen == null || screen == seen.lastOrNull()) return
        // The output can still come in while the control connection is away.
        if (seen.size < 8) seen += screen else spoiled = true
    }

    /** A key in between didn't get in, so the rest can't go out either. */
    fun spoil() { spoiled = true }

    /** Went out on the connection that dropped, without a word from the server. It's never sent again, because it may have arrived. */
    fun lost(t: Typed) { unconfirmed += t }

    class Release(val send: List<Typed>, val held: List<Typed>, val why: Unsent?)

    fun hold(why: Unsent) = Release(emptyList(), waiting.map { it.typed }, why)

    /** Decides with what runs there and what it shows, as the server has them now. */
    fun release(after: BlockInfo, screen: Shown?, now: Long): Release {
        val all = waiting.map { it.typed }
        if (all.isEmpty()) return Release(all, all, null)
        if (spoiled || now - waiting.first().at >= PATIENCE_NS) return hold(Unsent.Late)
        if (screen == null || !same(after, screen)) return hold(Unsent.Changed)
        val sure = if (unconfirmed.isEmpty()) all.size else all.indexOfFirst { !it.plain }.let { if (it < 0) all.size else it }
        return Release(all.take(sure), all.drop(sure), Unsent.Unsure.takeIf { sure < all.size })
    }

    private fun same(after: BlockInfo, screen: Shown): Boolean {
        if (after.exited || asks(after, screen) || seen.isEmpty()) return false
        // Typed before the program had shown a thing, so it can't be for something that's gone.
        if (seen.all { it.blank }) return true
        if (before?.process != null && !before.sameProgram(after.process)) return false
        // An agent redraws all the time, but it says when it asks, and otherwise text goes to its next message.
        if (reports(before) && reports(after)) return true
        val echo = unconfirmed.takeIf { l -> l.all { it.plain } }?.joinToString("") { it.text.orEmpty() }
        return seen.all { it.leadsTo(screen, echo) }
    }

    private fun reports(info: BlockInfo?) = info?.statuses?.get("") != null && Programs.find(info).agent

    companion object {
        private const val LIMIT = 500

        /** How long typing waits out an outage, sleep included. Later than that, what it was meant for may be gone. */
        private const val PATIENCE_NS = 12_000_000_000L

        private val yesOrNo = Regex("""[\[(]\s*y(es)?\s*[/|,]\s*no?\b""", RegexOption.IGNORE_CASE)

        /** Whether what's typed now would answer something, as far as anyone can tell. Few programs say so themselves. */
        fun asks(info: BlockInfo?, screen: Shown?): Boolean =
            info?.status?.state == ActivityState.Blocked || screen != null &&
                (screen.secret || screen.rows.getOrNull(screen.y)?.contains(yesOrNo) == true || Question.read(screen.rows.joinToString("\n")) != null)
    }
}
