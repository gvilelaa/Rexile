package dev.rexile

import dev.rexile.core.*
import dev.rexile.data.Settings
import dev.rexile.data.decodeSettings
import dev.rexile.data.encodeSettings
import dev.rexile.ui.Show
import dev.rexile.ui.TabRow
import dev.rexile.ui.searchWords
import org.junit.Assert.*
import org.junit.Test

class SessionSearchTest {
    private fun pane(id: String, label: String = "shell") = Pane(id, label, TERMINAL, null, Rect4.Full, "base", false, false)
    private fun info(name: String, folder: String, state: ActivityState? = null) = BlockInfo(
        process = ProcessInfo(name, "/bin/$name", null, null, folder),
        statuses = if (state == null) emptyMap() else mapOf("" to ProgramStatus("", state, null, name, null, null, null, 100)),
    )
    private val tab = Tab("tab", "Window 1234abcd", "a", null, listOf(pane("a", "Build logs"), pane("b")))
    private val state = HostState(blocks = mapOf(
        "a" to info("codex", "/srv/mobile", ActivityState.Working).copy(unread = true),
        "b" to info("claude", "/srv/backend", ActivityState.Blocked),
    ))
    private val row = TabRow(tab, state, generated = true)
    private fun hit(query: String, show: Show = Show.All, pinned: Boolean = false) =
        row.matchingPane(state, searchWords(query), "Platform", "Studio", show, pinned)

    @Test fun searchCombinesHostSessionLabelProgramAndDirectoryOnOnePane() {
        assertEquals("b", row.pane?.blockId)
        assertEquals("a", hit(" Mobile  studio  CODEX platform logs ")?.pane?.blockId)
        assertNull(hit("mobile claude"))
        assertNull(hit("backend build"))
        assertEquals(tab, hit("build")?.tab)
        assertEquals("Build logs", hit("codex")?.title)
    }

    @Test fun searchFindsUnreadAndWorkingSplitsBehindAWaitingAgent() {
        assertEquals("a", hit("", Show.Unread)?.pane?.blockId)
        assertEquals("a", hit("", Show.Working)?.pane?.blockId)
        assertEquals("b", hit("", Show.Waiting)?.pane?.blockId)
        assertNull(hit("backend", Show.Unread))
        assertNull(hit("", Show.Failed))
        assertNull(hit("", Show.Pinned))
        assertEquals("a", hit("codex", Show.Pinned, true)?.pane?.blockId)
    }

    @Test fun atRestIsDistinctFromDoneAndDoesNotListAnIdleShellAsAnAgent() {
        fun one(info: BlockInfo) = TabRow(tab.copy(panes = listOf(pane("a"))), HostState(blocks = mapOf("a" to info)), true)
        val idle = one(info("codex", "/src"))
        assertTrue(Show.Idle.accepts(idle, false))
        assertFalse(Show.Done.accepts(idle, false))
        assertFalse(Show.Idle.accepts(one(info("bash", "/src")), false))
        assertFalse(Show.Idle.accepts(one(info("codex", "/src").copy(exited = true)), false))
        val done = one(info("codex", "/src", ActivityState.Done))
        assertTrue(Show.Done.accepts(done, false))
        assertFalse(Show.Idle.accepts(done, false))
    }

    @Test fun oneTabCanStayPinnedOnTwoHostsAndSurviveSettingsReload() {
        val pinned = Settings().pin("a", "one", true).pin("b", "one", true).pin("a", "one", true)
        assertEquals(listOf("a/one", "b/one"), decodeSettings(encodeSettings(pinned)).pinnedTabs)
        assertEquals(listOf("b/one"), pinned.pin("a", "one", false).pinnedTabs)
        val many = (0..110).fold(Settings()) { s, index -> s.pin("studio", "$index", true) }
        assertEquals(100, many.pinnedTabs.size)
        assertTrue(many.isPinned("studio", "110"))
        assertFalse(many.isPinned("studio", "1"))
        assertTrue(decodeSettings("{}").pinnedTabs.isEmpty())
    }
}
