package dev.rexile

import dev.rexile.core.lastReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Screens as Claude Code 2.1.358 and Codex 0.180.0 draw them. */
class LastReplyTest {
    @Test fun readsClaude() = assertEquals(
        "I changed add in m.py from a-b to a+b, since it was subtracting instead of adding.\n- Bug: add returned a-b.\n- Fix: changed the operator to +.",
        lastReply("""
❯ Fix it

● Update(m.py)
  ⎿  Added 1 line, removed 1 line

● I changed add in m.py from a-b to a+b, since it was subtracting instead of
  adding.

  - Bug: add returned a-b.
  - Fix: changed the operator to +.

✻ Cogitated for 4s · done 6:36 PM

────────────────────
❯ run the file with the test
────────────────────
  Haiku 5.5 medium
"""),
    )

    @Test fun readsCodex() = assertEquals(
        "The file defines a function called add. It returns the result.\n• Adds numbers.\n• Concatenates strings.",
        lastReply("""
› Run cat m.py

▸ Worked for 5s • 18:36

• The file defines a function called add. It
  returns the result.

  • Adds numbers.
  • Concatenates strings.


────────────────────
› Ask Codex to do anything
"""),
    )

    @Test fun neverRepeatsAnOlderAnswer() {
        assertNull(lastReply("● Old answer\n\n❯ Next\n\n● Bash(ls)\n  ⎿  a.txt\n\n❯ \n"))
        assertNull(lastReply("$ make\nok\n"))
    }
}
