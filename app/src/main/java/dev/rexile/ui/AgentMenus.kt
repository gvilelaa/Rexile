package dev.rexile.ui

import dev.rexile.core.ActivityState
import dev.rexile.core.AgentMenu
import dev.rexile.core.AgentOption
import dev.rexile.core.BlockInfo
import dev.rexile.core.HostHub
import dev.rexile.core.KeyInput
import dev.rexile.core.LinkState
import dev.rexile.core.PromptRows
import dev.rexile.core.RexException
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Why the menu can't go on from here. Nothing is sent after any of these. */
internal enum class Halt {
    /** The connection dropped or is another one. */
    Away,

    /** Another pane or program is in front, or this one isn't live. */
    Elsewhere,

    /** The program is working. */
    Busy,

    /** Something is written in a prompt that has to be empty. */
    Draft,

    /** There's no prompt to start from. */
    NoPrompt,

    /** The program didn't open its menu, or opened one that can't be read. */
    Unread,

    /** The menu isn't what was read any more: someone else uses it, or something else came up. */
    Changed,

    /** The program took the choice but didn't say what it made of it. */
    Unconfirmed,
}

internal class Halted(val why: Halt) : Exception(why.name)

/**
 * Works an agent's own menu for its model and effort, one key at a time. The screen is read before each key, and a key only
 * goes out if it shows what was read last. It's read again after it, until it shows what that key does. Whatever else
 * turns up ends it, and the menu stays as it is, for someone to finish in the terminal.
 */
internal class AgentMenus(private val logo: String, private val io: Io, private val patience: Long = 4_000) {
    interface Io {
        /** The screen as escape sequences. Throws [Halted] if this is no longer the pane, program and connection it began with. */
        suspend fun look(): String

        /** Sends one key over the connection it began with, or throws [Halted]. */
        suspend fun press(key: KeyInput)
    }

    /** [options] is every line that was seen so far, up to the [first] and [last] of the list, and [menu] is the part in view. */
    data class View(val menu: AgentMenu, val options: List<AgentOption>, val first: Boolean, val last: Boolean) {
        val whole get() = first && last
    }

    private val turn = Mutex()
    private val shown = MutableStateFlow<View?>(null)
    val view get() = shown.value

    private var said = emptyList<String>()

    private suspend fun rows() = PromptRows(io.look())
    private suspend fun menu() = AgentMenu.read(logo, rows().text)

    /** Reads until [pick] finds something and finds the same again, since a program can be halfway through drawing. */
    private suspend fun <T : Any> await(ms: Long, pick: (PromptRows) -> T?): T? = withTimeoutOrNull(ms) {
        var last: T? = null
        while (true) {
            val now = pick(rows())
            if (now != null && now == last) return@withTimeoutOrNull now
            last = now
            delay(STEP)
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    /** Puts the part in view where it overlaps with the lines that are known already. */
    private fun show(m: AgentMenu): View {
        val was = view?.takeIf { it.menu.title == m.title && it.menu.step == m.step }?.options.orEmpty()
        val seen = m.options
        val from = was.indexOfFirst { it.label == seen.first().label }
        val until = seen.indexOfFirst { it.label == was.firstOrNull()?.label }
        val (before, after) = when {
            from >= 0 -> was.take(from) to was.drop(from + seen.size)
            until >= 0 -> emptyList<AgentOption>() to was.drop(seen.size - until)
            else -> emptyList<AgentOption>() to emptyList()
        }
        val known = view.takeIf { from >= 0 || until >= 0 }
        return View(m, before + seen + after, first = !m.above || known?.first == true, last = !m.below || known?.last == true).also { shown.value = it }
    }

    /** Opens the menu, unless it's open already. */
    suspend fun open(): View = turn.withLock {
        val before = await(patience) { r -> AgentMenu.read(logo, r.text)?.let { Start(it, null, r) } ?: r.prompt(logo)?.let { Start(null, it, r) } } ?: throw Halted(Halt.NoPrompt)
        said = AgentMenu.confirmations(logo, before.rows.text)
        if (before.menu != null) return@withLock show(before.menu)
        if (before.prompt == PromptRows.Prompt.Busy) throw Halted(Halt.Busy)
        if (logo == "codex") {
            // It has no key for this. The command needs a prompt of its own, or it would become part of what's there.
            if (before.prompt != PromptRows.Prompt.Empty) throw Halted(Halt.Draft)
            io.press(KeyInput.text(COMMAND))
            // Return only follows a prompt that has the command and nothing else, or it would send what someone typed.
            await(patience) { r -> true.takeIf { r.offers(COMMAND) } } ?: throw Halted(Halt.Changed)
            if (!rows().offers(COMMAND)) throw Halted(Halt.Changed)
            io.press(KeyInput("enter"))
        } else io.press(KeyInput.parse("alt+p")!!)
        show(await(patience) { AgentMenu.read(logo, it.text) } ?: throw Halted(Halt.Unread))
    }

    private class Start(val menu: AgentMenu?, val prompt: PromptRows.Prompt?, val rows: PromptRows) {
        override fun equals(other: Any?) = other is Start && other.menu == menu && other.prompt == prompt
        override fun hashCode() = 31 * menu.hashCode() + prompt.hashCode()
    }

    /** Follows what someone does to the menu in the terminal or on another device. */
    suspend fun refresh(): View? = if (turn.isLocked) view else turn.withLock {
        if (view == null) return@withLock null
        show(await(QUICK) { AgentMenu.read(logo, it.text) } ?: throw Halted(Halt.Changed))
    }

    /** Whether the menu is still as it was read. A program can be caught halfway through drawing it again. */
    private suspend fun still(now: AgentMenu): Boolean {
        repeat(3) {
            if (now.same(menu())) return true
            delay(STEP)
        }
        return false
    }

    /** Sends [key] if the menu is still as shown, and returns the one that it leads to, or null if there was no change that [fits]. */
    private suspend fun press(key: KeyInput, ms: Long, fits: (AgentMenu) -> Boolean): AgentMenu? {
        val now = view!!.menu
        if (!still(now)) throw Halted(Halt.Changed)
        io.press(key)
        return await(ms) { r ->
            AgentMenu.read(logo, r.text)?.takeIf { !it.same(now) }
        }?.also { if (!fits(it)) throw Halted(Halt.Changed) }
    }

    private suspend fun step(down: Boolean) {
        val now = view!!
        val to = now.options.getOrNull(now.options.indexOfFirst { it.label == now.menu.highlighted.label } + if (down) 1 else -1)?.label
        // Without a neighbour on record it's one that comes into view, next to the one that was highlighted.
        val next = press(KeyInput(if (down) "arrow_down" else "arrow_up"), patience) { m ->
            m.title == now.menu.title && if (to != null) m.highlighted.label == to
            else m.options.getOrNull(m.at + if (down) -1 else 1)?.label == now.menu.highlighted.label
        } ?: throw Halted(Halt.Changed)
        show(next)
    }

    /** Goes through the lines that aren't in view, because a menu only shows as many as fit. */
    suspend fun all(): View = turn.withLock {
        var steps = 0
        while (!view!!.whole) {
            if (steps++ == LIMIT) throw Halted(Halt.Unread)
            step(down = !view!!.last)
        }
        view!!
    }

    /** Highlights the option called [label]. */
    suspend fun move(label: String): View = turn.withLock { moveTo(label) }

    private suspend fun moveTo(label: String): View {
        repeat(LIMIT) {
            val v = view!!
            val from = v.options.indexOfFirst { it.label == v.menu.highlighted.label }
            val to = v.options.indexOfFirst { it.label == label }
            if (to < 0 || from < 0) throw Halted(Halt.Changed)
            if (from == to) return v
            step(down = to > from)
        }
        throw Halted(Halt.Changed)
    }

    /** One level less or more. At the end of the scale nothing changes. */
    suspend fun adjust(more: Boolean): View = turn.withLock {
        val now = view!!.menu
        press(KeyInput(if (more) "arrow_right" else "arrow_left"), QUICK) { it.title == now.title && it.highlighted.label == now.highlighted.label }?.let(::show) ?: view!!
    }

    /** What came of a choice: another menu to go on with, or what the program says it changed to. */
    sealed interface Result {
        data class Next(val view: View) : Result
        data class Done(val said: String, val effort: String?) : Result
    }

    /** Takes the option called [label] with the key that the program names for this session. */
    suspend fun take(label: String): Result = turn.withLock {
        moveTo(label)
        val now = view!!.menu
        if (now.accept == AgentMenu.Accept.Next) {
            val next = press(now.accept.key, patience) { it.title != now.title && it.step == AgentMenu.Step.Effort } ?: throw Halted(Halt.Changed)
            return@withLock Result.Next(show(next))
        }
        if (!still(now)) throw Halted(Halt.Changed)
        io.press(now.accept.key)
        shown.value = null
        // An older message can still be on screen, so it has to be one more than there were.
        await(patience) { r ->
            val all = AgentMenu.confirmations(logo, r.text)
            val fresh = all.size > said.size || all.lastOrNull() != said.lastOrNull()
            if (AgentMenu.read(logo, r.text) == null && all.isNotEmpty() && fresh) Result.Done(all.last(), AgentMenu.effortNow(logo, r.text)) else null
        } ?: throw Halted(Halt.Unconfirmed)
    }

    /** Leaves the menu without choosing. Escape would do something else anywhere but in the menu that was read. */
    suspend fun close() = turn.withLock {
        repeat(4) {
            val now = view?.menu ?: return@withLock
            if (!still(now)) return@withLock
            io.press(KeyInput("escape"))
            val after = await(patience) { r -> Left(AgentMenu.read(logo, r.text)).takeIf { it.menu?.same(now) != true } } ?: return@withLock
            shown.value = null
            if (after.menu == null) return@withLock
            show(after.menu)
        }
    }

    private data class Left(val menu: AgentMenu?)

    companion object {
        const val COMMAND = "/model"
        private const val STEP = 60L
        private const val QUICK = 900L
        private const val LIMIT = 60

        /** Whether there's a menu to offer for [info]. A program that's busy or asking isn't at its prompt. */
        fun offered(info: BlockInfo?) = info != null && !info.exited && info.process != null && info.program.logo in AgentMenu.programs &&
            info.status.let { it?.state != ActivityState.Working && it?.kind != "auth" && !(it?.state == ActivityState.Blocked && !it.inferred) }
    }
}

/** The program in the pane of [session], as it is when this is made. [here] says whether that pane is still in front. */
internal class PaneMenuIo(private val session: TerminalSession, private val here: () -> Boolean) : AgentMenus.Io {
    private val hub: HostHub = session.hub
    private val link = hub.currentLink()
    private val began = hub.state.value

    private fun check() {
        val now = hub.state.value
        if (link == null || hub.currentLink() !== link || now.link != LinkState.Online || now.connectedAt != began.connectedAt) throw Halted(Halt.Away)
        val before = began.blocks[session.blockId]
        val info = now.blocks[session.blockId]
        if (!here() || session.state.value != StreamState.Live || session.blockId !in hub.visibleBlocks.value || now.findBlock(session.blockId)?.first?.id != session.sessionId ||
            before?.process == null || !before.sameProgram(info?.process) || info?.exited != false) throw Halted(Halt.Elsewhere)
        // What Rexile infers can come from the menu itself. What the program reports can't.
        val status = info.status
        if (status != null && !status.inferred) when (status.state) {
            ActivityState.Working -> throw Halted(Halt.Busy)
            ActivityState.Blocked -> throw Halted(Halt.Changed)
            else -> {}
        }
    }

    override suspend fun look(): String {
        check()
        val screen = withTimeoutOrNull(5_000) { hub.previewEnd(session.sessionId, session.blockId, 48_000, "vt") }
        check()
        return screen ?: throw Halted(Halt.Away)
    }

    override suspend fun press(key: KeyInput) {
        check()
        // Keys that wait for the connection would arrive after this one, whatever they were meant for.
        if (hub.hasTypedAhead(session.blockId)) throw Halted(Halt.Away)
        val payload = buildJsonObject {
            put("session_id", session.sessionId)
            put("block_id", session.blockId)
            put("key", key.toJson())
        }
        val sent = try {
            hub.callNow(listOf("client.key" to payload), link = link)
        } catch (_: TimeoutCancellationException) {
            false
        } catch (_: RexException) {
            false
        }
        if (!sent) throw Halted(Halt.Away)
    }
}
