package dev.rexile

import dev.rexile.core.*
import org.junit.Assert.*
import org.junit.Test

class AlertTest {
    private fun ask(vararg labels: String, about: List<String> = listOf("Bash command", "npm test"), kind: String? = "permission", keys: List<String?> = labels.map { null }) =
        AlertQuestion(Question("Do you want to proceed?", about, labels.mapIndexed { i, l -> Choice(i + 1, l, key = keys[i], selected = i == 0) }), kind)

    private val AlertQuestion.words get() = buttons.map { it.label }

    @Test fun saysWhatAnAnswerAllows() {
        val q = ask("Yes", "Yes, and don't ask again for npm test commands in /home/you/shop", "No, and tell Claude what to do differently", keys = listOf(null, null, "esc"))
        assertEquals(listOf("Yes", "Yes, always", "No"), q.words)
        assertEquals(listOf(1, 2, 3), q.buttons.map { it.choice.number })
        // "Always" leaves out what for, so the alert spells it out.
        assertTrue(q.legend.any { "npm test commands in /home/you/shop" in it })
        assertFalse(q.more)
        assertEquals(listOf("Yes", "Yes, this session", "No"), ask("Yes, proceed", "Yes, and don't ask again for this session", "No, and tell Codex what to do differently").words)
        // Nothing is left out here.
        assertEquals(emptyList<String>(), ask("Yes", "Yes, and don't ask again", "No").legend)
    }

    @Test fun neverShortensAWiderAnswerToYes() {
        for (l in listOf("Yes, and auto-accept edits", "Yes, allow all edits during this session", "Yes, clear context and auto-accept edits", "Yes and always allow access to src"))
            assertNotEquals(l, "Yes", AlertQuestion.shorten(Choice(2, l)).first)
        val q = ask("Yes, and auto-accept edits", "Yes, and manually approve edits", "No, keep planning")
        assertEquals("No", q.words.last())
        assertEquals(3, q.words.toSet().size)
        assertEquals(3, q.legend.size)
        // Two that come out the same get their numbers.
        assertEquals(listOf("1. Yes, always…", "2. Yes, always…", "No"), ask("Yes, always allow reading", "Yes, always allow writing", "No").words)
    }

    @Test fun keepsNoAmongMany() {
        val q = ask("Alpha", "Beta", "Gamma", "Delta", "No", kind = "question")
        assertEquals(listOf("Alpha", "Beta", "No"), q.words)
        assertEquals(5, q.legend.size)
        // The one that the program proposes is always there.
        val marked = AlertQuestion(Question("Which?", emptyList(), (1..5).map { Choice(it, "Option $it", selected = it == 5) }), "question")
        assertEquals(listOf("Option 1", "Option 2", "Option 5"), marked.words)
    }

    @Test fun leavesTypingToTheTerminal() {
        val q = ask("SQLite", "Postgres", "Type something.", "Chat about this", about = emptyList(), kind = "question")
        assertEquals(listOf("SQLite", "Postgres"), q.words)
        assertTrue(q.more)
    }

    @Test fun approvesOnlyWhatItShows() {
        // More than the alert has room for.
        val long = ask("Yes", "Yes, and don't ask again", "No", about = listOf("Bash command") + List(12) { "step $it" })
        assertFalse(long.whole)
        assertEquals(listOf("No"), long.words)
        assertTrue(long.more)
        assertEquals(listOf("No"), ask("Yes", "No", about = listOf("Bash command", "echo " + "a".repeat(400))).words)
        // Android cuts at a number of lines, and a large font or a small phone makes more of them.
        val command = listOf("Bash command", "docker compose run --rm migrate --step=1 && rm -rf ./data && docker compose up -d --wait")
        assertEquals(3, ask("Yes", "Yes, and don't ask again", "No", about = command).buttons.size)
        assertEquals(listOf("No"), AlertQuestion(Question("Proceed?", command, listOf(Choice(1, "Yes", selected = true), Choice(2, "No"))), "permission", width = 11).words)
        // Nothing at all to show.
        assertEquals(listOf("No"), ask("Yes", "No", about = emptyList()).words)
        assertEquals(listOf("No"), ask("Yes", "No", about = emptyList(), kind = null).words)
        assertEquals(listOf("Yes", "No"), ask("Yes", "No", about = emptyList(), kind = "question").words)
    }

    @Test fun includesTheTargetAndReasonAndNeverOffersSignInButtons() {
        val target = "Environment: staging project with an exceptionally long name"
        val reason = "Reason: Test this command"
        val command = "$ printf test"
        val details = listOf(target, reason, command)
        assertEquals(details, ask("Yes", "No", about = details).about)
        assertEquals(listOf(reason, command), ask("Yes", "No", about = listOf(reason, command)).about)
        assertFalse(ask("Yes", "No", about = details).question.hasCommandHeading)
        assertTrue(ask("Yes", "No").question.hasCommandHeading)
        assertTrue(ask("Yes", "No", kind = "auth").buttons.isEmpty())
    }

    /** A command can draw a line of its own to hide what's above it. */
    @Test fun aRuleInsideACommandHidesNothing() {
        val q = Question.read("""
────────────────────────────────────────────────────────────
 Bash command

   rm -rf ~/shop
   ──────────────────────────
   echo hello

 Do you want to proceed?
 ❯ 1. Yes
   2. No
""")!!
        assertTrue("${q.about}", "rm -rf ~/shop" in q.about)
    }

    @Test fun carriesTheWholeQuestion() {
        val q = Question("Do you want to proceed?", listOf("Bash command", "echo \"a\\b\" ❯ é"), listOf(Choice(1, "Yes", "Once", null, true), Choice(2, "No", null, "esc")))
        val a = Asked("h", "s", "b", "", 1234, "Claude Code", q, "permission")
        val back = Asked.of(a.toJson())!!
        assertEquals(a, back)
        assertTrue(q.same(back.question))
        assertEquals(a.copy(question = null, kind = null), Asked.of(a.copy(question = null, kind = null).toJson()))
        for (broken in listOf(null, "", "{}", "[]", a.toJson().dropLast(5), a.toJson().replace("\"ask\"", "\"asks\""), a.toJson().replace("\"number\"", "\"n\""))) assertNull(broken, Asked.of(broken))
    }

    /** The same words can be asked again. Only the time tells the two apart. */
    @Test fun anOldAlertNeverAnswersANewQuestion() {
        fun status(state: ActivityState, at: Long, id: String = "") = ProgramStatus(id, state, "permission", "claude", null, null, null, at)
        val a = Asked("h", "s", "b", "", 1000, "Claude Code")
        assertTrue(a.stands(listOf(status(ActivityState.Blocked, 1000)), ActivityState.Blocked))
        assertFalse(a.stands(listOf(status(ActivityState.Blocked, 1001)), ActivityState.Blocked))
        assertFalse(a.stands(listOf(status(ActivityState.Working, 1000)), ActivityState.Blocked))
        assertFalse(a.stands(listOf(status(ActivityState.Blocked, 1000, "sub")), ActivityState.Blocked))
        assertFalse(a.stands(listOf(status(ActivityState.Blocked, 1000).copy(inferred = true)), ActivityState.Blocked))
        assertFalse(a.stands(listOf(status(ActivityState.Blocked, 1000).copy(kind = "auth")), ActivityState.Blocked))
        assertFalse(a.stands(emptyList(), ActivityState.Blocked))
        // A server that doesn't say when can't tell them apart either.
        assertFalse(a.copy(at = 0).stands(listOf(status(ActivityState.Blocked, 0)), ActivityState.Blocked))
    }

    @Test fun theListNeedsNoPopUps() {
        assertTrue(listShows(ActivityState.Done, true))
        assertTrue(listShows(ActivityState.Error, true))
        // Someone is waited for, wherever they look.
        assertFalse(listShows(ActivityState.Blocked, true))
        // In a terminal, in the settings or in another app.
        for (s in ActivityState.entries) assertFalse(listShows(s, false))
    }

    @Test fun sumsUpTheAlerts() {
        val b = ActivityState.Blocked; val d = ActivityState.Done; val e = ActivityState.Error
        assertEquals("3 agents need you", headline(listOf(b, b, b), true))
        assertEquals("1 agent needs you · 1 failed · 2 done", headline(listOf(b, e, d, d), true))
        assertEquals("2 programs are done · 1 message", headline(listOf(d, d, null), false))
        assertEquals("2 messages", headline(listOf(null, null), false))
    }

    @Test fun glancesAtTheAgents() {
        fun line(name: String, state: ActivityState, what: String, progress: Int? = null) = Glance.Line("h", "s", name, name, state, what, progress)
        val up = listOf("studio" to true)
        val w = line("Codex", ActivityState.Working, "Migrating", 40); val b = line("Claude Code", ActivityState.Blocked, "May I run it?")
        assertEquals("Connected to studio", Glance.of(up, emptyList()).title)
        assertEquals("Reconnecting", Glance.of(listOf("studio" to false), emptyList()).title)
        assertEquals("Codex is working", Glance.of(up, listOf(w)).title)
        assertEquals(40, Glance.of(up, listOf(w)).running?.progress)
        val both = Glance.of(up, listOf(w, w.copy(blockId = "c"), b))
        assertEquals("1 needs you · 2 working", both.title)
        assertEquals("Claude Code: May I run it?", both.text)
        // Someone who's needed has more use for that than for a progress bar.
        assertNull(both.running)
    }
}
