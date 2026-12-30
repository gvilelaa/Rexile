package dev.rexile

import dev.rexile.core.*
import dev.rexile.core.AgentMenu.Accept
import dev.rexile.core.AgentMenu.Step
import dev.rexile.ui.AgentMenus
import dev.rexile.ui.Halt
import dev.rexile.ui.Halted
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** The screens are laid out as Claude Code 2.1.358 and Codex 0.180.0 draw them, with models that don't exist. */
class AgentMenuTest {
    private val line = "─".repeat(60)
    private fun claude(s: String) = AgentMenu.read("claude", s.trimIndent().lines())
    private fun codex(s: String) = AgentMenu.read("codex", s.trimIndent().lines())

    private val claudeWide = """
        ● REPLIED

        $line
          Select model
          Your pick is the default for new sessions. For other models, use --model.

            1. Default (recommended)  Use the default model (currently Alder 5) · ${'$'}4/${'$'}20 per Mtok
          ❯ 2. Alder ✔                Alder 5 · For complex work and everyday tasks · ${'$'}4/${'$'}20 per Mtok
            3. Birch                  Birch 5 · Fastest for quick answers · ${'$'}0.10/${'$'}0.50 per Mtok
                                      (${'$'}0.50/${'$'}2.50 for prompts over 100k)

          ◉ xHigh effort ←/→ to adjust

          ↑/↓ to navigate · s to use this session only · enter to save · esc to cancel
    """

    @Test fun readsModelAndEffortOnOnePage() {
        val m = claude(claudeWide)!!
        assertEquals(Step.Model, m.step)
        assertEquals(listOf("Default (recommended)", "Alder", "Birch"), m.options.map { it.label })
        assertEquals("Alder", m.highlighted.label)
        assertEquals(listOf(false, true, false), m.options.map { it.current })
        assertEquals("Birch 5 · Fastest for quick answers · \$0.10/\$0.50 per Mtok (\$0.50/\$2.50 for prompts over 100k)", m.options[2].detail)
        assertEquals("xHigh", m.effort)
        assertTrue(m.adjusts)
        assertEquals(Accept.Session, m.accept)
        assertFalse(m.above || m.below)
    }

    @Test fun readsNarrowColumns() {
        val m = claude("""
            ${"─".repeat(44)}
              Select model
              Your pick is the default for new
              sessions. For other models, use --model.

              ❯ 1. Default             ✔  Use the
                   (recommended)          default
                                          model
                2. Alder                  Alder 5
                3. Birch                  Birch 5

              For complex work ·
              4/20 per Mtok

              ◐ Medium effort (default) ←/→ to
              adjust

              s to use this session only · enter to
              save · esc to cancel
        """)!!
        assertEquals(AgentOption("Default (recommended)", "Use the default model", current = true), m.highlighted)
        assertEquals(listOf(true, false, false), m.options.map { it.current })
        assertEquals("Medium", m.effort)
        // Names break as well, and descriptions inside their words.
        val tiny = claude("""
            ${"─".repeat(30)}
              Select model
              Your pick is the default
              for new sessions.

                1. Default        Use
                   (recommended)  the de
                                  fault
              ❯ 2. Alder ✔        Alder
                                  5

              ● High effort ←/→ to
              adjust

              s to use this session only
              · enter to save · esc to
              cancel
        """)!!
        assertEquals(listOf(AgentOption("Default (recommended)"), AgentOption("Alder", current = true)), tiny.options)
    }

    private val codexWide = """
          Worked for 25s • 06:48

          Select Model and Effort

          1. Ash 6 (current)  Our most capable model.
        › 2. Elm 6            Fast, go-to model for coding.
          3. Oak 5            Previous generation model.
        ↓
          enter select · esc back
    """

    @Test fun readsTheTwoSteps() {
        val m = codex(codexWide)!!
        assertEquals(Step.Model, m.step)
        assertEquals(listOf("Ash 6", "Elm 6", "Oak 5"), m.options.map { it.label })
        assertTrue(m.options[0].current && m.at == 1 && m.below && !m.above)
        assertEquals(Accept.Next, m.accept)
        assertNull(m.effort)
        val e = codex("""
              Select Reasoning Level for
              Elm 6

            › 1. Low (default)
              2. Medium
              3. More reasoning… (current)

              enter default · s session · esc back
        """)!!
        assertEquals("Select Reasoning Level for Elm 6", e.title)
        assertEquals(Step.Effort, e.step)
        assertEquals(listOf("Low (default)", "Medium", "More reasoning…"), e.options.map { it.label })
        assertEquals(Accept.Session, e.accept)
        val more = codex("""
              Advanced Reasoning
              ⚠ Consumes usage limits faster

            › 1. Max (current)  For difficult problems
              2. Ultra          For demanding work

              enter session · esc back
        """)!!
        assertEquals("Consumes usage limits faster", more.note)
        assertEquals(Accept.Keep, more.accept)
    }

    @Test fun readsTheEndOfAScrolledList() {
        val m = codex("""
              Select Model and Effort

            ↑
              8. Oak 4                 Fast and affordable model
                                       for easier tasks.
              9. Oak 3 Sol             Legacy model for coding.
                  Oak 3 Terra          Legacy balanced model.
            ›     Oak 2                Legacy coding model.

              enter select · esc back
        """)!!
        assertEquals(listOf("Oak 4", "Oak 3 Sol", "Oak 3 Terra", "Oak 2"), m.options.map { it.label })
        assertEquals("Fast and affordable model for easier tasks.", m.options[0].detail)
        assertTrue(m.above && !m.below && m.at == 3)
        // Only the ones after 9 have no number. Before that it's the rest of a name.
        assertEquals(listOf("Ash 6 Astra", "Elm"), AgentMenu.read("codex", "  Select Model and Effort\n\n  1. Ash 6\n      Astra\n› 2. Elm\n\n  enter select · esc back".lines())!!.options.map { it.label })
    }

    @Test fun refusesWhatItDoesntKnow() {
        assertNull(AgentMenu.read("gemini", codexWide.trimIndent().lines()))
        assertNull(claude(codexWide))
        assertNull(codex(claudeWide))
        // Other keys, no keys in view, no mark, two marks, something over it, and a menu that's further up.
        assertNull(codex(codexWide.replace("enter select", "enter apply")))
        assertNull(claude(claudeWide.replace("s to use this session only · ", "")))
        assertNull(claude(claudeWide.replace("s to use", "ctrl+s to use")))
        assertNull(claude(claudeWide.substringBefore("↑/↓ to nav")))
        assertNull(codex(codexWide.replace("› 2.", "  2.")))
        assertNull(codex(codexWide.replace("  3.", "› 3.")))
        assertNull(codex(codexWide.trimEnd() + "\n\n  Would you like to run the following command?"))
        assertNull(codex(codexWide.trimEnd() + "\n\n        $line\n        › \n        $line"))
        assertNull(codex(codexWide.replace("3. Oak 5", "4. Oak 5")))
        assertNull(codex(codexWide.replace("Oak 5 ", "Elm 6 ")))
    }

    @Test fun readsWhatTheProgramConfirms() {
        assertEquals(listOf("alder (claude-alder-5)"), AgentMenu.confirmations("claude", listOf("∷ Model set to alder", "  (claude-alder-5) for this", "  session only")))
        assertEquals(listOf("oak-6.3-astra persistent", "elm-6 low"), AgentMenu.confirmations("codex", listOf("• Model changed to oak-6.3-", "astra persistent", "", "• Model changed to elm-6 low for", "this session only")))
        assertEquals("xhigh", AgentMenu.effortNow("claude", listOf("        ◉ xhigh · /effort", line, "❯ ", line) + List(12) { "" }))
        assertEquals(emptyList<String>(), AgentMenu.confirmations("claude", listOf("Model set to alder")))
    }

    @Test fun tellsAHintFromADraft() {
        fun prompt(logo: String, row: String, under: String = "  model · ~/work", above: String = "") = PromptRows("$above\n$line\n$row\n$line\n$under").prompt(logo)
        assertEquals(PromptRows.Prompt.Empty, prompt("codex", "\u001b[1m›\u001b[0m \u001b[2mAsk Codex to do anything\u001b[0m"))
        assertEquals(PromptRows.Prompt.Draft, prompt("codex", "\u001b[1m›\u001b[0m Ask Codex to do anything"))
        // A color can have a 2 in it.
        assertEquals(PromptRows.Prompt.Draft, prompt("codex", "› \u001b[38;2;2;2;2mhi"))
        assertEquals(PromptRows.Prompt.Draft, prompt("codex", "› one\n  two"))
        assertEquals(PromptRows.Prompt.Draft, prompt("claude", "❯\u00a0hello"))
        assertEquals(PromptRows.Prompt.Empty, prompt("claude", "❯\u00a0"))
        // On a tint, where the rows around it are blank and a draft can have blank lines too.
        fun tinted(row: String) = PromptRows("› an older message\n\n• REPLIED\n\u001b[48;2;44;48;51m\n\u001b[1m›\u001b[0m\u001b[48;2;44;48;51m $row\n\n\u001b[49m  model · ~/work\n  ? for shortcuts\n\n").prompt("codex")
        assertEquals(PromptRows.Prompt.Empty, tinted("\u001b[2mAsk Codex to do anything\u001b[0m"))
        assertEquals(PromptRows.Prompt.Empty, tinted("⠁\u001b[2mAsk Codex to do anything\u001b[0m⡀  ⠈\n  ⠄ ⠠"))
        assertEquals(PromptRows.Prompt.Draft, tinted("⠁one"))
        assertEquals(PromptRows.Prompt.Draft, tinted("⠓⠊"))
        assertEquals(PromptRows.Prompt.Draft, tinted("one"))
        assertEquals(PromptRows.Prompt.Draft, tinted("\n\n  two"))
        assertEquals(PromptRows.Prompt.Busy, prompt("claude", "❯ ", "  ⏵⏵ auto mode on · esc to interrupt"))
        assertEquals(PromptRows.Prompt.Busy, prompt("codex", "› \u001b[2mAsk", above = "• Working (2s • esc to interrupt)"))
        assertNull(prompt("codex", "› ", "  Browsing transcript · ↵ rewind · esc back"))
        assertNull(prompt("opencode", "› "))
        assertNull(PromptRows("Allow this?\n\n› 1. Yes\n  2. No").prompt("codex"))
        assertTrue(PromptRows("› /model  Ash 6 · choose model\n$line\n› /model\n$line").offers("/model"))
        assertFalse(PromptRows("› /model  Ash 6 · choose model\n$line\n› /model x\n$line").offers("/model"))
        assertFalse(PromptRows("$line\n› /model\n$line").offers("/model"))
        assertTrue(PromptRows("› /model  Ash 6 · choose model and\n          effort\n\n› /model\n\n  model").offers("/model"))
        assertFalse(PromptRows("› /model  Ash 6 · choose model\n\n› /model\n  x\n").offers("/model"))
    }

    @Test fun offersItToAgentsAtRest() {
        fun info(name: String, vararg s: ProgramStatus) = BlockInfo(process = ProcessInfo(name, "/bin/$name", name, null, null), statuses = s.associateBy { it.id })
        fun status(state: ActivityState, kind: String? = null) = ProgramStatus("", state, kind, null, null, null, null, 1)
        assertTrue(AgentMenus.offered(info("codex")))
        assertTrue(AgentMenus.offered(info("claude", status(ActivityState.Done))))
        assertFalse(AgentMenus.offered(info("claude", status(ActivityState.Working))))
        assertFalse(AgentMenus.offered(info("claude", status(ActivityState.Blocked))))
        assertFalse(AgentMenus.offered(info("opencode")))
        assertFalse(AgentMenus.offered(info("bash")))
        assertFalse(AgentMenus.offered(info("codex").copy(exited = true)))
        assertFalse(AgentMenus.offered(null))
    }

    /** Draws the menus and records the keys. [before] runs ahead of each one, as another client or a slow network would. */
    private class Program(val logo: String, val names: List<String>, val room: Int = 20, var draft: String = "") : AgentMenus.Io {
        val keys = ArrayList<String>()
        var before: Program.(Int) -> Unit = {}
        var gone: Halt? = null
        var page = 0
        var at = 0
        var picked = 0
        var effort = 1
        var current = 0 to 1
        var said = ""
        var over: String? = null
        val levels = listOf("Low", "Medium", "High", "More reasoning…")
        private val list get() = if (page == 1) names else levels

        fun key(k: String) {
            when {
                page == 0 -> when (k) {
                    "/model" -> draft += k
                    "alt+p" -> { page = 1; at = current.first; effort = current.second }
                    "enter" -> if (draft == "/model") { draft = ""; page = 1; at = current.first } else { said = "SENT $draft"; draft = "" }
                    "escape" -> said = "INTERRUPTED"
                    else -> draft += k
                }
                k == "arrow_down" -> at = (at + 1) % list.size
                k == "arrow_up" -> at = (at + list.size - 1) % list.size
                k == "arrow_left" -> effort = maxOf(0, effort - 1)
                k == "arrow_right" -> effort = minOf(2, effort + 1)
                k == "escape" -> if (page == 2) { page = 1; at = picked } else page = 0
                logo == "claude" && k == "s" -> { current = at to effort; page = 0; said = "∷ Model set to ${names[at].lowercase()} for this session only" }
                logo == "codex" && page == 1 && k == "enter" -> { picked = at; at = 0; page = 2 }
                logo == "codex" && page == 2 && k == "s" -> { current = picked to at; page = 0; said = "• Model changed to ${names[picked].lowercase()} ${levels[at].lowercase()} for this session only" }
                else -> said = "SAVED AS DEFAULT with $k"
            }
        }

        private fun screen(): String {
            over?.let { return it }
            val rule = "─".repeat(50)
            val mark = if (logo == "claude") "❯" else "›"
            if (page == 0) return "$said\n\n${if (draft == "/model") "› /model  choose model\n" else ""}$rule\n$mark ${draft.ifEmpty { "\u001b[2mAsk\u001b[0m" }}\n$rule\n  ~/work"
            val from = (at - room + 1).coerceAtLeast(0)
            val rows = list.withIndex().drop(from).take(room).map { (i, n) ->
                val used = if (page == 1) i == current.first else picked == current.first && i == current.second
                if (logo == "claude") "  ${if (i == at) mark else " "} ${i + 1}. $n${if (used) " ✔" else ""}"
                else "${if (i == at) mark else " "} ${if (i < 9) "${i + 1}." else "   "} $n${if (used) " (current)" else ""}"
            }
            val up = if (from > 0) if (logo == "claude") "    ↑ $from more\n" else "↑\n" else ""
            val down = if (from + room < list.size) if (logo == "claude") "    ↓ ${list.size - from - room} more\n" else "↓\n" else "\n"
            return if (logo == "claude") "$rule\n  Select model\n  Your pick is the default.\n\n$up${rows.joinToString("\n")}\n$down\n  ● ${levels[effort]} effort ←/→ to adjust\n\n  s to use this session only · enter to save · esc to cancel"
            else "  ${if (page == 1) "Select Model and Effort" else "Select Reasoning Level for ${names[picked]}"}\n\n$up${rows.joinToString("\n")}\n$down  ${if (page == 1) "enter select" else "enter default · s session"} · esc back"
        }

        override suspend fun look(): String { gone?.let { throw Halted(it) }; return screen() }
        override suspend fun press(key: KeyInput) {
            before(keys.size)
            gone?.let { throw Halted(it) }
            val k = when { key.alt -> "alt+${key.key.removePrefix("key_")}"; key.text.isNotEmpty() -> key.text; else -> key.key }
            keys += k
            key(k)
        }
    }

    private val trees = listOf("Ash-6", "Elm-6", "Oak-5", "Fir-4")
    private fun halts(why: Halt, f: suspend () -> Unit) = assertEquals(why, assertThrows(Halted::class.java) { runBlocking { f() } }.why)

    @Test fun choosesInClaudeAndKeepsTheDraft() = runBlocking {
        val p = Program("claude", trees, draft = "half a thought")
        val m = AgentMenus("claude", p, 700)
        assertEquals("Ash-6", m.open().menu.highlighted.label)
        assertEquals("Oak-5", m.move("Oak-5").menu.highlighted.label)
        assertEquals("High", m.adjust(true).menu.effort)
        // The end of the scale.
        assertEquals("High", m.adjust(true).menu.effort)
        assertEquals(AgentMenus.Result.Done("oak-5", null), m.take("Oak-5"))
        assertEquals(listOf("alt+p", "arrow_down", "arrow_down", "arrow_right", "arrow_right", "s"), p.keys)
        assertEquals("half a thought", p.draft)
        assertEquals(2 to 2, p.current)
    }

    @Test fun choosesInCodexInTwoSteps() = runBlocking {
        val p = Program("codex", trees)
        val m = AgentMenus("codex", p, 700)
        m.open()
        val next = m.take("Elm-6") as AgentMenus.Result.Next
        assertEquals(Step.Effort, next.view.menu.step)
        assertEquals(AgentMenus.Result.Done("elm-6 high", null), m.take("High"))
        assertEquals(listOf("/model", "enter", "arrow_down", "enter", "arrow_down", "arrow_down", "s"), p.keys)
        // The same choice again says the same, which has to count as an answer all the same.
        m.open()
        assertTrue(m.view!!.options[1].current)
        m.close()
        assertEquals(0, p.page)
    }

    @Test fun findsWhatIsntInView() = runBlocking {
        val names = List(12) { "Tree-$it" }
        for (start in listOf(0, 6, 11)) for (logo in listOf("claude", "codex")) {
            val p = Program(logo, names, room = 4).apply { current = start to 1 }
            val m = AgentMenus(logo, p, 700)
            assertFalse(m.open().whole)
            assertEquals("$logo $start", names, m.all().options.map { it.label })
            assertEquals("Tree-2", m.move("Tree-2").menu.highlighted.label)
            assertEquals(names, m.view!!.options.map { it.label })
            m.close()
            assertEquals("", p.said)
        }
    }

    @Test fun doesntStartOverADraftOrWork() {
        val draft = Program("codex", trees, draft = "hello")
        halts(Halt.Draft) { AgentMenus("codex", draft, 700).open() }
        val busy = Program("claude", trees).apply { over = "${"─".repeat(20)}\n❯ \n${"─".repeat(20)}\n  esc to interrupt" }
        halts(Halt.Busy) { AgentMenus("claude", busy, 700).open() }
        val asks = Program("codex", trees).apply { over = "Allow this?\n\n› 1. Yes\n  2. No\n\n  enter to confirm" }
        halts(Halt.NoPrompt) { AgentMenus("codex", asks, 700).open() }
        assertEquals(emptyList<String>(), draft.keys + busy.keys + asks.keys)
    }

    @Test fun someoneTypingStopsTheCommand() {
        // Another client types right after the command, so that Return would send both.
        val p = Program("codex", trees)
        p.before = { if (it == 0) draft = "x" }
        halts(Halt.Changed) { AgentMenus("codex", p, 700).open() }
        assertEquals(listOf("/model"), p.keys)
        assertEquals("x/model", p.draft)
        assertEquals("", p.said)
    }

    @Test fun aMenuThatDoesntOpenGetsNoKeys() {
        val p = Program("claude", trees)
        p.before = { over = "Something new" }
        halts(Halt.Unread) { AgentMenus("claude", p, 700).open() }
        assertEquals(listOf("alt+p"), p.keys)
    }

    @Test fun anotherClientsKeyStopsTheChoice() {
        for (then in listOf<Program.() -> Unit>({ key("arrow_up") }, { key("escape") }, { over = "Would you like to run this?\n\n› 1. Yes\n  2. No" })) {
            val p = Program("claude", trees)
            val m = AgentMenus("claude", p, 700)
            runBlocking { m.open() }
            p.then()
            halts(Halt.Changed) { m.take("Oak-5") }
            // On the way there as well.
            assertEquals(listOf("alt+p"), p.keys)
            p.over = null
            runBlocking { m.close() }
            assertEquals("Nothing but the menu gets an Escape", "", p.said)
        }
        val p = Program("claude", trees)
        val m = AgentMenus("claude", p, 700)
        runBlocking { m.open() }
        p.before = { if (it == 2) key("arrow_down") }
        halts(Halt.Changed) { m.take("Fir-4") }
        assertEquals(listOf("alt+p", "arrow_down", "arrow_down"), p.keys)
        assertEquals("", p.said)
    }

    @Test fun followsAnotherClient() = runBlocking {
        val p = Program("claude", trees)
        val m = AgentMenus("claude", p, 700)
        m.open()
        p.key("arrow_down")
        assertEquals("Elm-6", m.refresh()!!.menu.highlighted.label)
        m.take("Oak-5")
        assertEquals(listOf("alt+p", "arrow_down", "s"), p.keys)
        assertNull(m.refresh())
    }

    @Test fun aLostConnectionStopsItWhereItIs() {
        val p = Program("codex", trees)
        val m = AgentMenus("codex", p, 700)
        runBlocking { m.open() }
        p.before = { if (it == 3) gone = Halt.Away }
        halts(Halt.Away) { m.take("Fir-4") }
        assertEquals(listOf("/model", "enter", "arrow_down"), p.keys)
        halts(Halt.Away) { m.close() }
        assertEquals(3, p.keys.size)
        assertEquals(1, p.page)
    }

    @Test fun saysWhenTheProgramDoesntConfirm() {
        val p = Program("claude", trees).apply { said = "∷ Model set to elm-6 for this session only" }
        val m = AgentMenus("claude", p, 700)
        runBlocking { m.open() }
        p.before = { over = "∷ Model set to elm-6 for this session only\n\nSwitch model?\n\n❯ 1. Yes\n  2. No" }
        halts(Halt.Unconfirmed) { m.take("Ash-6") }
        assertEquals(listOf("alt+p", "s"), p.keys)
    }
}
