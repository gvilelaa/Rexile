package dev.rexile

import dev.rexile.core.*
import org.junit.Assert.*
import org.junit.Test

class TypeAheadTest {
    private val second = 1_000_000_000L
    private val shell = BlockInfo(process = ProcessInfo("bash", "/bin/bash", "-bash", null, "/home/me", pid = 7))
    private fun text(s: String) = Typed.key("s", "b", KeyInput.text(s), emptyList())
    private fun press(k: String) = Typed.key("s", "b", KeyInput.parse(k)!!, emptyList())
    private fun screen(vararg rows: String, x: Int = rows.last().length, height: Int = 5, cols: Int = 20) =
        Shown(cols, (rows.toList() + List(height - rows.size) { "" }).map { it.trimEnd() }, x, rows.size - 1)
    private fun said(state: ActivityState, at: Long, kind: String? = null) = mapOf("" to ProgramStatus("", state, kind, "claude", null, null, null, at))

    private fun queue(seen: Shown?, vararg typed: Typed, before: BlockInfo? = shell, lost: String = "") = TypeAhead(before).apply {
        lost.forEach { lost(text("$it")) }
        typed.forEach { add(it, seen, 0) }
    }
    private fun TypeAhead.Release.check(sent: Int, held: Int, reason: Unsent?) {
        assertEquals("$why", sent to held, send.size to this.held.size)
        assertEquals(reason, why)
    }

    @Test fun allOfItGoesOutToTheSameScreen() {
        val at = screen("$ ", x = 2)
        queue(at, text("ls"), press("enter"), Typed.paste("s", "b", "a\nb")).release(shell, at, second).check(3, 0, null)
        // Where a shell is counts as little as who asks.
        queue(at, text("ls")).release(shell.copy(process = shell.process!!.copy(cwd = "/")), at, second).check(1, 0, null)
    }

    @Test fun nothingGoesOutToAnother() {
        val at = screen("Publish 1? ", x = 11)
        queue(at, text("y")).release(shell, screen("Publish 2? ", x = 11), second).check(0, 1, Unsent.Changed)
        // The same words one row further down.
        queue(at, text("y")).release(shell, screen("", "Publish 1? ", x = 11), second).check(0, 1, Unsent.Changed)
        queue(at, text("y")).release(shell.copy(process = shell.process!!.copy(pid = 8)), at, second).check(0, 1, Unsent.Changed)
        queue(at, text("y")).release(shell.copy(exited = true), at, second).check(0, 1, Unsent.Changed)
        queue(at, text("y")).release(shell, null, second).check(0, 1, Unsent.Changed)
        queue(null, text("y")).release(shell, at, second).check(0, 1, Unsent.Changed)
    }

    @Test fun aQuestionThatCameUpGetsNothing() {
        val at = screen("$ ", x = 2)
        queue(at, text("y")).release(shell.copy(statuses = said(ActivityState.Blocked, 1)), at, second).check(0, 1, Unsent.Changed)
        // Someone who typed before anything was on screen can't have meant something that has gone since.
        queue(screen(""), text("ls")).release(shell, at, second).check(1, 0, null)
        queue(screen(""), text("y")).release(shell, screen("Sure? [y/N] "), second).check(0, 1, Unsent.Changed)
    }

    @Test fun answersAreKnown() {
        fun asks(row: String) = TypeAhead.asks(shell, screen("Before", row))
        for (q in listOf("Delete? [y/N] ", "Go on? (yes/no) ", "Trust it (yes/no/[fingerprint])? ", "Apply [Y]? (Y,n) y")) assertTrue(q, asks(q))
        for (q in listOf("$ ", "$ cat src/y/notes", "> ", ":")) assertFalse(q, asks(q))
        assertFalse(TypeAhead.asks(shell, screen("Delete? [y/N] n", "$ ")))
        assertTrue(TypeAhead.asks(shell, Shown.hidden))
        assertTrue(TypeAhead.asks(shell.copy(statuses = said(ActivityState.Blocked, 1)), null))
    }

    @Test fun anAgentRedrawsWithoutLosingItsNextMessage() {
        val claude = BlockInfo(process = ProcessInfo("claude", "/bin/claude", "claude", null, null, pid = 9), statuses = said(ActivityState.Working, 1))
        val message = arrayOf(text("then the docs"), press("enter"))
        queue(screen("Working 1s"), *message, before = claude).release(claude.copy(statuses = said(ActivityState.Done, 2)), screen("Done"), second).check(2, 0, null)
        queue(screen("Working 1s"), *message, before = claude).release(claude.copy(statuses = said(ActivityState.Blocked, 2)), screen("Working 1s"), second).check(0, 2, Unsent.Changed)
        // One that says nothing about itself could be asking.
        val quiet = claude.copy(statuses = emptyMap())
        queue(screen("Working 1s"), *message, before = quiet).release(quiet, screen("Working 2s"), second).check(0, 2, Unsent.Changed)
    }

    /** A line's end without its start is another line. */
    @Test fun aPartNeverGoesOut() {
        val at = screen("$ ", x = 2)
        val late = queue(at, text("rm -r "))
        late.add(text("old"), at, 11 * second)
        late.release(shell, at, 12 * second).check(0, 2, Unsent.Late)
        val full = queue(at)
        repeat(501) { full.add(text("a"), at, 0) }
        val r = full.release(shell, at, second)
        r.check(0, 501, Unsent.Late)
        assertEquals("a".repeat(501), Typed.text(r.held))
        val answered = queue(at, text("a")).apply { spoil() }
        answered.release(shell, at, second).check(0, 1, Unsent.Late)
    }

    @Test fun whatActsOnALineStaysBehindWhenKeysMayBeMissing() {
        val at = screen("$ rm a", x = 6)
        val typed = arrayOf(text("c"), text("d"), press("enter"), text("ls"))
        for (now in listOf(at, screen("$ rm ab", x = 7), screen("$ rm abb", x = 8))) queue(at, *typed, lost = "bb").release(shell, now, second).check(2, 2, Unsent.Unsure)
        // Something else than an echo.
        queue(at, *typed, lost = "bb").release(shell, screen("$ rm axyz", x = 9), second).check(0, 4, Unsent.Changed)
        queue(at, *typed, lost = "bb").release(shell, screen("$ rm ab", "$ ", x = 2), second).check(0, 4, Unsent.Changed)
        queue(at, text("c"), lost = "bb").release(shell, at, second).check(1, 0, null)
    }

    @Test fun anEchoMayWrapAndScroll() {
        val from = Shown(6, listOf("one", "two", "$ abc"), 5, 2)
        assertTrue(from.leadsTo(Shown(6, listOf("two", "$ abcd", "ef gh"), 5, 2), "def ghi"))
        assertFalse(from.leadsTo(Shown(6, listOf("two", "$ abcd", "xx"), 2, 2), "def ghi"))
        assertFalse(from.leadsTo(Shown(6, listOf("two", "$ abc"), 5, 1), ""))
    }

    @Test fun readsAScreenFromEscapeSequences() {
        val vt = "old\r\n\u001b[0m\u001b[1mR\u001b[0m \u001b[4Cx  \r\n\u001b]8;;http://a.b\u001b\\link\u001b]8;;\u001b\\\r\n字\r\n\u001b[2;3H"
        assertEquals(Shown(20, listOf("R     x", "link", "字", ""), 2, 1), Shown.parse(vt, 20, 4))
        assertNull(Shown.parse(vt, 20, 9))
    }

    @Test fun aDraftReadsAsItWasTyped() {
        assertEquals("ls -l", Typed.text(listOf(text("ls -a👩"), press("backspace"), press("backspace"), text("l"), press("left"), press("enter"))))
        assertEquals("one\ntwo", Typed.text(listOf(text("one"), press("enter"), Typed.paste("s", "b", "two\n"))))
        assertEquals("one\ntwo", Typed.text(listOf(text("one"), press("ctrl+j"), text("two"))))
        assertNull(Typed.text(listOf(press("enter"), press("ctrl+c"))))
        assertFalse(press("ctrl+c").plain || press("enter").plain || Typed.paste("s", "b", "a").plain)
        assertTrue(text("é").plain && text(" ").plain)
    }
}
