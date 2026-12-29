package dev.rexile

import dev.rexile.core.Question
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuestionTest {
    private val boxed = """
● Update(src/cart.ts)
  ⎿  Updated with 3 additions and 1 removal

╭──────────────────────────────────────────────╮
│ Bash command                                 │
│                                              │
│   npm test -- cart                           │
│   Run the cart tests                         │
│                                              │
│ Do you want to proceed?                      │
│ ❯ 1. Yes                                     │
│   2. Yes, and don't ask again for npm test   │
│      commands in /home/you/shop              │
│   3. No, and tell Claude what to do          │
│      differently (esc)                       │
╰──────────────────────────────────────────────╯
"""

    @Test fun readsABox() {
        val q = Question.read(boxed)!!
        assertEquals("Do you want to proceed?", q.ask)
        assertEquals(listOf("Bash command", "npm test -- cart", "Run the cart tests"), q.about)
        assertEquals(listOf("Yes", "Yes, and don't ask again for npm test commands in /home/you/shop", "No, and tell Claude what to do differently"), q.choices.map { it.label })
        assertEquals(listOf(null, null, "esc"), q.choices.map { it.key })
        assertEquals(listOf(true, false, false), q.choices.map { it.selected })
        assertEquals(listOf(false, false, true), q.choices.map { it.writes })
    }

    @Test fun readsUnderARule() {
        val q = Question.read("""
● I can do it in two ways.
────────────────────────────────────────────────────────────
 ☐ Storage

Which database should the queue use?

❯ 1. SQLite
     One file, nothing to install
  2. Postgres
     Survives several workers
  3. Type something.
────────────────────────────────────────────────────────────
  4. Chat about this

Enter to select · ↑/↓ to navigate · Esc to cancel
""")!!
        assertEquals("Which database should the queue use?", q.ask)
        assertEquals(listOf("SQLite" to "One file, nothing to install", "Postgres" to "Survives several workers", "Type something." to null, "Chat about this" to null), q.choices.map { it.label to it.detail })
        assertTrue(q.choices[2].writes)
    }

    @Test fun readsLetters() {
        val q = Question.read("""
  Would you like to run the following command?

  ${'$'} cargo test

› 1. Yes, proceed (y)
  2. Yes, and don't ask again for this session (a)
  3. No, and tell Codex what to do differently (esc)

  Press enter to confirm or esc to cancel
""")!!
        assertEquals("Would you like to run the following command?", q.ask)
        assertEquals(listOf("${'$'} cargo test"), q.about)
        assertEquals(listOf("y", "a", "esc"), q.choices.map { it.key })
        assertEquals("Yes, proceed", q.choices[0].label)
    }

    @Test fun leavesOtherListsAlone() {
        // A list in an answer has no mark on it.
        assertNull(Question.read("● Next steps:\n\n  1. Run the tests\n  2. Ship it\n"))
        // The menu was answered, and the work went on.
        assertNull(Question.read(boxed + "\n● Running\n  a\n  b\n  c\n  d\n  e\n"))
        // Ticking several takes more than one key.
        assertNull(Question.read("Which ones?\n\n❯ 1. [ ] One\n  2. [x] Two\n"))
        assertNull(Question.read("Pick\n❯ 2. Two\n  3. Three\n"))
        assertNull(Question.read(""))
    }

    @Test fun incompleteOrInvisibleQuestionsHaveNoActions() {
        for (hidden in listOf("\u200B", "\u200c", "\u200d", "\u202e", "\ufeff", "\u0000", "\u2800", "\ufe0f", " ")) {
            val text = "$hidden\n› 1. Sim\n  2. Não"
            assertNull(Question.read(text))
            assertNull(Question.read("Prosseguir?\n› 1. $hidden\n  2. Não"))
            assertNull(dev.rexile.core.AgentActivity.screen("codex", text))
        }
        assertEquals("👩‍💻", Question.read("Choose a role\n› 1. 👩‍💻\n  2. 🧑‍🎨")!!.choices.first().label)
        assertNull(Question.read(boxed.replace("npm test -- cart", "npm test\u200B -- cart")))
        assertNull(Question.read(boxed.replace("npm test -- cart", "… +14 more lines")))
        assertNull(Question.read("Proceed?\n› 1. Yes (y)\n  2. No (y)"))
    }

    @Test fun knowsWhenItChanged() {
        val q = Question.read(boxed)!!
        // The arrow keys only move the mark.
        assertTrue(q.same(Question.read(boxed.replace("❯ 1.", "  1.").replace("  2.", "❯ 2."))))
        assertFalse(q.same(Question.read(boxed.replace("npm test -- cart", "rm -rf ./cart  "))))
        assertFalse(q.same(null))
    }

    @Test fun preservesPipesAndRejectsNewerIndentedOutput() {
        val plain = "Would you like to run the following command?\n\n$ printf x\n\n› 1. Sim\n  2. Não"
        val q = Question.read(plain)!!
        for (command in listOf("$ printf x |", "$ printf x\n  | sort", "$ printf x |\n  sort")) {
            val changed = Question.read(plain.replace("$ printf x", command))!!
            assertTrue(changed.about.any { '|' in it })
            assertFalse(q.same(changed))
        }
        assertNull(Question.read("Prosseguir?\n› 1. Sim\n  2. Não\n    Working…"))
        assertNull(Question.read("$plain\n    • Reconnecting…"))
    }

    @Test fun leavesOutOtherKeys() = assertEquals(
        listOf("Yes" to null, "Yes, allow all edits this session" to null, "No" to "esc"),
        Question.read("Make this edit?\n❯ 1. Yes\n  2. Yes, allow all edits this session (shift+tab)\n  3. No (esc)\n")!!.choices.map { it.label to it.key },
    )
}
