package dev.rexile

import dev.rexile.core.ActivityState
import dev.rexile.core.BlockInfo
import dev.rexile.core.EnterRole
import dev.rexile.core.HostState
import dev.rexile.core.KeyInput
import dev.rexile.core.LinkState
import dev.rexile.core.ProcessInfo
import dev.rexile.core.ProgramStatus
import dev.rexile.core.Programs
import dev.rexile.core.ServerOs
import dev.rexile.core.StreamState
import dev.rexile.data.EVERY_PROGRAM
import dev.rexile.data.ShortcutItem
import dev.rexile.ui.Suggestion
import dev.rexile.ui.Suggestions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionTest {
    private fun pane(name: String, script: String? = null, argv0: String? = null, state: ActivityState? = null) = BlockInfo(
        process = ProcessInfo(name, name, argv0, script, null),
        statuses = state?.let { mapOf("" to ProgramStatus("", it, null, null, null, null, null, 0)) }.orEmpty(),
    )

    private fun row(name: String, script: String? = null, argv0: String? = null, state: ActivityState? = null, os: ServerOs = ServerOs.Mac) =
        Suggestions.of(pane(name, script, argv0, state), os).map { it.label }

    @Test fun programsThatShareANameKeepTheirOwnKeys() {
        assertTrue("^B c" in row("tmux"))
        assertTrue("^A c" in row("screen"))
        assertTrue("^P" in row("zellij"))
        assertTrue("P" in row("lazygit"))
        assertFalse("P" in row("git"))
        assertTrue("y" in row("git"))
    }

    @Test fun agentsFollowWhatTheyAreDoing() {
        assertEquals(listOf("esc", "^J"), row("claude", state = ActivityState.Working).take(2))
        assertEquals("^C", row("grok", state = ActivityState.Working).first())
        assertEquals(listOf("^J", "⇧⇥", "/", "@"), row("claude").take(4))
        assertEquals(listOf("y", "esc", "a"), row("codex", state = ActivityState.Blocked).take(3))
        assertEquals(listOf("1", "2", "3"), row("claude", state = ActivityState.Blocked).take(3))
    }

    @Test fun inferredAndAuthenticationPromptsHaveNoFallbackAnswerKeys() {
        val own = mapOf(EVERY_PROGRAM to listOf(ShortcutItem("Always", "2", text = true)))
        for (name in listOf("codex", "claude", "zsh")) {
            val verified = pane(name, state = ActivityState.Blocked)
            val prompt = verified.status!!
            val inferred = verified.copy(statuses = emptyMap(), observed = prompt.copy(inferred = true))
            val auth = verified.copy(statuses = mapOf("" to prompt.copy(kind = "auth")))
            for (info in listOf(inferred, auth)) {
                assertTrue(Suggestions.of(info).isEmpty())
                assertTrue(Suggestions.of(info, ServerOs.Linux, own).isEmpty())
                assertFalse(Suggestions.current(info, info))
                assertFalse(Suggestions.current(verified, info))
            }
        }
    }

    @Test fun aChangingPromptOrProcessInvalidatesAPendingTap() {
        val seen = pane("claude", state = ActivityState.Blocked)
        assertTrue(Suggestions.current(seen, seen))
        assertFalse(Suggestions.current(seen, seen.copy(exited = true)))
        assertFalse(Suggestions.current(seen, seen.copy(process = seen.process!!.copy(pid = 11))))
        assertFalse(Suggestions.current(seen, seen.copy(statuses = mapOf("" to seen.status!!.copy(updatedAt = 1)))))
        assertFalse(Suggestions.current(seen, null))
    }

    @Test fun anAnswerCannotSurviveAReconnectionEvenIfThePromptLooksTheSame() {
        val seen = pane("codex", state = ActivityState.Blocked)
        val now = HostState(link = LinkState.Online, blocks = mapOf("pane" to seen), connectedAt = 24)
        fun allowed(state: HostState, stream: StreamState = StreamState.Live) =
            Suggestions.canAnswer(seen, "pane", 24, state, stream)
        assertTrue(allowed(now))
        assertFalse(allowed(now, StreamState.Reconnecting))
        assertFalse(allowed(now.copy(link = LinkState.Reconnecting)))
        assertFalse(allowed(now.copy(connectedAt = 25)))
    }

    /** Writing a longer message is common, so its key shows without scrolling. */
    @Test fun everyAgentOffersANewLineFirst() {
        val agents = listOf("claude", "codex", "gemini", "qwen", "agy", "copilot", "opencode", "cursor-agent", "amp", "grok", "crush", "droid", "devin", "goose", "aider", "hermes", "pi", "omp", "cline", "kiro-cli", "junie", "vibe", "mastracode", "pool", "prime-agent", "openclaw")
        for (name in agents) assertEquals(name, "new line", Suggestions.of(pane(name)).first().note)
    }

    /** Return and the suggested key can't disagree about what starts a line. */
    @Test fun returnStartsALineWithTheSuggestedKey() {
        for (name in listOf("codex", "claude", "opencode", "pi")) for (state in listOf(null, ActivityState.Idle, ActivityState.Working, ActivityState.Done)) {
            val info = pane(name, state = state)
            val suggested = Suggestions.of(info).first { it.note == "new line" }.steps.single() as Suggestion.Press
            assertEquals("$name $state", KeyInput.parse(suggested.key), EnterRole.lineKey(info))
        }
    }

    @Test fun returnStaysAsItIsAnywhereElse() {
        for (name in listOf("zsh", "vim", "python3", "tmux", "ssh", "unheard-of", "gemini", "aider", "copilot", "grok")) assertEquals(name, null, EnterRole.lineKey(pane(name)))
        assertEquals(null, EnterRole.lineKey(null))
        for (name in listOf("codex", "claude", "opencode", "pi")) {
            val asks = pane(name, state = ActivityState.Blocked)
            val status = asks.status!!
            for (info in listOf(
                asks, asks.copy(statuses = emptyMap(), observed = status.copy(inferred = true)),
                asks.copy(statuses = mapOf("" to status.copy(state = ActivityState.Working, kind = "auth"))),
            )) assertEquals(name, null, EnterRole.lineKey(info))
        }
    }

    @Test fun modelAndEffortAreNearTheFront() {
        assertEquals(listOf("⌥P", "⇧↓", "⇧↑"), row("claude").subList(4, 7))
        assertEquals(listOf("/model", "⇧↓", "⇧↑"), row("codex").subList(4, 7))
    }

    @Test fun replsAndScriptsDiffer() {
        assertTrue("⇥4" in row("python3"))
        assertFalse("⇥4" in row("python3", script = "/srv/app.py"))
    }

    @Test fun devServersAndTestsFromThePackageScript() {
        assertEquals("^C", row("node", argv0 = "npm run dev").first())
        assertEquals("a", row("node", argv0 = "npm test").first())
    }

    @Test fun onlyAShellAtItsPromptOffersToRunAgain() {
        assertTrue("↑↵" in row("zsh"))
        assertFalse("↑↵" in row("bash", script = "/tmp/build.sh"))
        assertFalse("↑↵" in row("ssh"))
    }

    /** Every key in every row has to be one that the terminal can be sent. */
    @Test fun everyKeyParses() {
        val names = listOf(
                "claude", "codex", "gemini", "qwen", "agy", "copilot", "opencode", "cursor-agent", "amp", "grok", "crush", "droid", "devin", "goose", "aider", "hermes",
                "pi", "omp", "cline", "kiro-cli", "junie", "vibe", "mastracode", "pool", "prime-agent", "openclaw", "zsh", "git", "lazygit", "tig", "gitui", "gh", "vim", "hx", "nano", "emacs",
                "micro", "less", "yazi", "ranger", "nnn", "htop", "btop", "top", "nvtop", "k9s", "docker", "lazydocker", "tmux", "screen", "zellij", "ssh", "psql", "sqlite3", "mysql",
                "redis-cli", "mongosh", "python3", "ipython", "node", "irb", "iex", "ghci", "julia", "ollama", "vite", "jest", "flutter", "expo", "wrangler", "npm", "terraform", "sleep",
        )
        for (name in names) {
            assertNotNull(name, Programs.find(pane(name)))
            for (os in ServerOs.entries) for (state in listOf(null, ActivityState.Working, ActivityState.Blocked)) {
                val keys = Suggestions.of(pane(name, state = state), os)
                assertTrue(name, keys.isNotEmpty())
                keys.flatMap { it.steps }.filterIsInstance<Suggestion.Press>().forEach { assertNotNull("$name: ${it.key}", KeyInput.parse(it.key)) }
            }
        }
    }

    @Test fun readsOwnKeys() {
        assertEquals("ctrl+x m", ShortcutItem.parse("ctrl+x  m")?.send)
        assertEquals("Model", ShortcutItem.parse("alt+p", "Model")?.label)
        assertEquals(ShortcutItem("yes", "yes", text = true), ShortcutItem.parse("\"yes\""))
        assertEquals(ShortcutItem("/model", "/model", text = true, enter = true), ShortcutItem.parse("/model"))
        assertEquals("/", ShortcutItem.parse("/")?.send)
        assertEquals(null, ShortcutItem.parse("hello"))
    }

    @Test fun ownKeysGoInFrontButNotAheadOfStopOrAnswers() {
        val own = mapOf("claude" to listOf(ShortcutItem("Mine", "f2")), EVERY_PROGRAM to listOf(ShortcutItem("All", "f3")))
        fun row(state: ActivityState?) = Suggestions.of(pane("claude", state = state), ServerOs.Mac, own).map { it.label }
        assertEquals(listOf("Mine", "All"), row(null).take(2))
        assertEquals(listOf("esc", "Mine", "All"), row(ActivityState.Working).take(3))
        assertEquals(listOf("Mine", "All"), row(ActivityState.Blocked).takeLast(2))
        assertEquals("All", Suggestions.of(pane("zsh"), ServerOs.Mac, own).first().label)
    }
}
