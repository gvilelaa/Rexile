package dev.rexile

import dev.rexile.core.*
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

/** Small screens from Codex 0.180 and Pi 1.12 running in Rex, plus the shared UI conventions of other agents. */
class AgentActivityTest {
    private val editor = """

──────────────────────────────────────────
› Ask Codex to do anything
──────────────────────────────────────────
  gpt-5.4 default · ~/work · Print a test
  ← for agents  ⚠ 2 warnings · f2 to view
"""
    private val permission = """
› Print a test

    ▸ Running printf test

  Would you like to run the following
  command?

  Environment: local

  Reason: Print test?

  $ printf test

› 1. Yes, proceed (y)
  2. Yes, and don't ask again for commands
     that start with `printf test` (p)
  3. No, and tell Codex what to do
     differently (esc)

  Press enter to confirm or esc to cancel
"""
    private fun agent(name: String) = BlockInfo(process = ProcessInfo(name, "/usr/bin/$name", name, null, "/tmp", pid = 42))

    @Test fun codexApprovalKeepsTheEnvironmentReasonAndCommand() {
        val q = Question.read(permission)!!
        assertEquals("Would you like to run the following command?", q.ask)
        assertEquals(listOf("Environment: local", "Reason: Print test?", "$ printf test"), q.about)
        assertEquals(listOf("y", "p", "esc"), q.choices.map { it.key })
        assertEquals("Yes, and don't ask again for commands that start with `printf test`", q.choices[1].label)
        val status = AgentActivity.screen("codex", permission)!!
        assertEquals(ActivityState.Blocked, status.state)
        assertEquals("permission", status.kind)
        assertEquals(q.ask, status.message)
        assertTrue(status.inferred)
        assertFalse(q.same(Question.read(permission.replace("(p)", "(a)"))))
        assertFalse(q.same(Question.read(permission.replace("local", "remote"))))
        assertNull(Question.read(permission + "\n• Running printf test"))
        assertNull(Question.read(permission + "\n› Next task"))
    }

    @Test fun codexTurn() {
        fun state(text: String) = AgentActivity.screen("codex", text + editor)?.state
        assertNull(state("  >_ OpenAI Codex (v0.180.0)"))
        assertEquals(ActivityState.Working, state("› Print a test\n• Working (2s • esc to interrupt)"))
        assertEquals(ActivityState.Working, state("• Reconnecting... 5/5 (17s • esc to inter…\n  └ Stream disconnected before completion:"))
        val failure = "■ stream disconnected before completion:\nInvalid request to the fixture."
        assertEquals(ActivityState.Error, state(failure))
        assertEquals("stream disconnected before completion: Invalid request to the fixture.", lastFailure(failure + editor, "codex"))
        assertNull(state("■ Conversation interrupted - use /feedback\nif something went wrong"))
        val done = "• All tests passed.\n  └ Tip: Use /theme to choose a syntax highlighting theme.\n\n  Worked for 18s • 19:43"
        assertEquals(ActivityState.Done, state(done))
        assertEquals("All tests passed.", AgentActivity.screen("codex", done + editor)?.message)
        assertEquals("All tests passed.", lastReply(done + editor))
        assertEquals("All tests passed.", lastReply("• All tests passed.\n\n  Worked for 10s • 19:41" + editor))
        assertNull(lastReply("• Old reply\n\n› New request\n" + editor))
        assertNull(lastReply("• Ran ls\n  └ one.txt\n" + editor))
    }

    @Test fun codexAndGeminiTitleTransitions() {
        val codex = agent("codex")
        val work = codex.observe(AgentActivity.title("codex", "⠸ Print a test | work"))
        assertSame(work, work.observe(AgentActivity.title("codex", "⠼ Print a test | work")))
        val asking = "[ ! ] Action Required | Print a test | work"
        assertEquals("Print a test | work", withoutMark(asking))
        assertEquals(ActivityState.Blocked, AgentActivity.title("codex", asking)?.state)
        assertEquals(ActivityState.Blocked, AgentActivity.title("codex", asking.replace('!', '.'))?.state)
        assertNull(AgentActivity.title("codex", "Print a test | work"))
        assertNull(AgentActivity.title("gemini", "◇ project"))
        assertEquals(ActivityState.Working, AgentActivity.title("gemini", "✦ project")?.state)
        assertEquals(ActivityState.Blocked, AgentActivity.title("gemini", "✋ project")?.state)
        assertEquals(ActivityState.Done, AgentActivity.title("gemini", "◇ project", ActivityState.Working)?.state)
    }

    @Test fun currentTitleAndQuestionRepresentOneTurn() {
        val title = "[ ! ] Action Required | Print a test | work"
        val hint = AgentActivity.title("codex", title)!!.copy(updatedAt = 12_345L)
        val first = agent("codex").copy(title = title).observe(hint)
        assertEquals(ActivityState.Blocked, first.fromScreen("• Previous reply" + editor)?.state)
        val second = first.observe(first.fromScreen(permission))
        assertEquals("Would you like to run the following command?", second.status?.message)
        assertTrue(second.status!!.sameObservation(hint))
        assertSame(second, second.observe(hint))
        assertFalse(second.status.sameObservation(hint.copy(inferred = false)))
        assertFalse(second.status.sameObservation(hint.copy(state = ActivityState.Done)))
        assertFalse(second.status.sameObservation(hint.copy(updatedAt = 12_346)))
    }

    @Test fun piTurn() {
        val before = "\n Show me an example\n\n\n "
        val after = "\n\n───────────────────────────\n\n───────────────────────────\n~/work\n1.0%/128k (auto) fixture"
        assertEquals(ActivityState.Working, AgentActivity.screen("pi", before + "── ⠼ Working ──────────────\n\n──────────────────────\n~/work")?.state)
        assertEquals(ActivityState.Error, AgentActivity.screen("pi", before + "Error: Invalid request." + after)?.state)
        assertEquals("All tests passed.", lastReply(before + "All tests passed." + after, "pi"))
        assertNull(lastReply(before + "Error: Invalid request." + after, "pi"))
        assertNull(lastReply(before + "text entered" + after.replace("\n\n─", "\ndraft\n─"), "pi"))
    }

    /** In OpenCode 2.3 the main record goes back to idle for all three outcomes. */
    @Test fun openCodeRequiresAFinishedTurnAndAnEmptyEditor() {
        val empty = "\n\n  ┃\n  ┃\n  ┃\n  ┃  Build · Fixture Test\n  ╹▀▀▀▀▀▀\n  ~/work   ctrl+p commands"
        val done = "  ┃  hello\n  ┃\n\n     All tests passed.\n\n     Build · Fixture · 2.0s · 2.0s ttft"
        val fail = "     Error: Invalid request.\n\n     Build · Fixture · 2.0s"
        val interrupted = "  ┃  please stop\n  ┃\n\n     Build · Fixture · 439ms · interrupted"
        val status = AgentActivity.openCodeResult(done + empty)!!
        assertTrue(status.inferred)
        assertEquals(ActivityState.Done, status.state)
        assertEquals("All tests passed.", status.message)
        assertEquals(ActivityState.Error, AgentActivity.openCodeResult(done + "\n" + fail + empty)?.state)
        assertNull(AgentActivity.openCodeResult(done + "\n" + interrupted + empty))
        assertNull(AgentActivity.openCodeResult(done + empty.replace("┃\n  ┃\n", "┃\n  ┃  new message\n")))
        for (menu in listOf("Permission required", "Allow once   Always allow   Reject", "Choose\n› 1. Yes\n  2. No")) {
            val screen = done + empty + "\n" + menu
            assertNull(AgentActivity.openCodeResult(screen))
            assertEquals(ActivityState.Blocked, AgentActivity.screen("opencode", screen)?.state)
        }
        val idle = parseProgramStatus(RexJson.parseToJsonElement("""{"state":"idle","app":"opencode"}""").jsonObject)
        val settled = agent("opencode").copy(statuses = mapOf("" to idle)).observe(status)
        assertEquals(idle, settled.statuses[""])
        assertEquals(status, settled.main)
        assertFalse(status.needsAlertAfter(null))
        assertEquals(ActivityState.Working, settled.copy(statuses = mapOf("" to idle.copy(state = ActivityState.Working))).status?.state)
    }

    @Test fun recognizesAgentControlsRatherThanArbitraryProse() {
        assertEquals(ActivityState.Working, AgentActivity.screen("opencode", "  esc interrupt   ctrl+p commands")?.state)
        assertEquals(ActivityState.Blocked, AgentActivity.screen("opencode", "Permission required\n  Allow once   Always allow   Reject")?.state)
        assertEquals(ActivityState.Blocked, AgentActivity.screen("aider", "Run shell command? (Y)es/(N)o [Yes]:")?.state)
        assertEquals(ActivityState.Blocked, AgentActivity.screen("copilot", "Allow command? [y/N]")?.state)
        assertNull(AgentActivity.screen("aider", "Run shell command? (Y)es/(N)o [Yes]: y"))
        assertNull(AgentActivity.screen("copilot", "Allow command? [y/N]\nStarted the command"))
        assertEquals(ActivityState.Working, AgentActivity.screen("codex", "Permission required\n• Working (2s • esc to interrupt)")?.state)
        assertEquals(ActivityState.Done, AgentActivity.screen("codex", "Permission required\n• Finished." + editor)?.state)
        assertEquals("Here is the answer.", lastReply("✦ Here is the answer.\n\n╭─────────────────╮\n│ > Prompt        │", "gemini"))
        assertNull(AgentActivity.screen("codex", "I am working on your request.\n1. Do this\n2. Do that"))
        assertNull(AgentActivity.screen("pi", "Pi can explain its own features.\nPress ctrl+o to show help."))
        assertNull(AgentActivity.screen("codex", "Choose a model\nEsc to cancel"))
    }

    @Test fun explicitReportsAlwaysWinAndScreenHintsStayLocal() {
        val hint = AgentActivity.screen("codex", permission)!!
        val info = agent("codex").observe(hint)
        assertEquals(hint, info.main)
        assertTrue(info.statuses.isEmpty())
        val idle = parseProgramStatus(RexJson.parseToJsonElement("""{"state":"idle","app":"codex"}""").jsonObject)
        val reset = info.copy(statuses = mapOf("" to idle))
        assertNull(reset.status)
        assertFalse(reset.canObserveAgent)
        assertSame(reset, reset.observe(hint))
        assertFalse(agent("bash").canObserveAgent)
        assertFalse(agent("tmux").canObserveAgent)
        assertFalse(agent("vim").canObserveAgent)
        assertFalse(info.copy(exited = true).canObserveAgent)
        assertNull(info.copy(exited = true).status)
        val helper = parseProgramStatus(RexJson.parseToJsonElement("""{"state":"working","effective_app":"claude-code","msg":"1 shell still running"}""").jsonObject, "worker")
        assertEquals(ActivityState.Working, helper.state)
        assertEquals("worker", helper.id)
    }

    @Test fun interpreterSwitchDropsThePreviousAgentsQuestion() {
        val hint = AgentActivity.screen("codex", permission)!!
        for (pid in listOf(null, 123)) {
            val node = ProcessInfo("node", "/usr/bin/node", "node", "/bin/codex.js", "/tmp", pid = pid)
            val info = BlockInfo(process = node, observed = hint, unread = true)
            assertEquals(hint, info.withProcess(node.copy(cwd = "/repo")).status)
            val other = info.withProcess(node.copy(script = "/bin/server.js"))
            assertNull(other.status)
            assertNull(other.observed)
            assertFalse(other.unread)
            assertNull(info.withProcess(null).observed)
        }
    }

    @Test fun pausedProgressStillNeedsAnActualPrompt() {
        val pause = parseProgress(RexJson.parseToJsonElement("""{"state":"pause","progress":42}""").jsonObject)!!
        val info = agent("codex").copy(report = pause)
        assertTrue(pause.paused)
        assertEquals(42, info.status?.progress)
        assertEquals(ActivityState.Working, info.status?.state)
        val asked = info.observe(info.fromScreen(permission))
        assertEquals(ActivityState.Blocked, asked.status?.state)
        assertEquals(ActivityState.Error, asked.copy(report = ProgressReport(ActivityState.Error, null)).status?.state)
    }
}
