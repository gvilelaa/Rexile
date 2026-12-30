package dev.rexile

import dev.rexile.core.FocusTrail
import dev.rexile.core.Pane
import dev.rexile.core.Rect4
import dev.rexile.core.SessionView
import dev.rexile.core.TERMINAL
import dev.rexile.core.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FocusTrailTest {
    private fun pane(id: String, creator: String = TERMINAL, minimized: Boolean = false) = Pane(
        blockId = id, label = "", creator = creator, owner = null, rect = Rect4.Full, layerId = "", floating = minimized, minimized = minimized,
    )

    private fun tab(id: String, focus: String?, vararg panes: String) = Tab(id, "", focus, null, panes.map { pane(it) })
    private fun views(vararg s: SessionView) = s.associateBy { it.id }
    private fun session(id: String, active: String, vararg tabs: Tab) = SessionView(id, "", 1, active, tabs.toList())
    private val nobody = { _: String -> false }

    private val work = session("s1", "t1", tab("t1", "b", "a", "b"), tab("t2", "c", "c", "d"))
    private val other = session("s2", "t3", tab("t3", "e", "e", "f"))

    private fun FocusTrail.at(views: Map<String, SessionView>, block: String, wide: Boolean = false) = target(views, block, wide)?.blockId

    @Test fun staysInItsTabUnlessToldOtherwise() {
        val elsewhere = views(work.copy(activeTab = "t2"), other)
        assertEquals("b", FocusTrail().at(elsewhere, "a"))
        assertEquals("c", FocusTrail().at(elsewhere, "a", wide = true))
    }

    @Test fun aMoveInAnotherSessionCountsOnlyWithPermission() {
        val trail = FocusTrail()
        val before = views(work, other)
        val after = views(work, session("s2", "t3", tab("t3", "f", "e", "f")))
        assertEquals("b", trail.at(before, "b", wide = true))
        trail.moved(before, after, nobody)
        assertEquals("f", trail.at(after, "b", wide = true))
        assertEquals("b", trail.at(after, "b"))
        // The session closed since.
        assertEquals("b", trail.at(views(work), "b", wide = true))
    }

    @Test fun onlySomeonesMoveCounts() {
        val before = views(work, other)
        fun session(after: Map<String, SessionView>, own: (String) -> Boolean = nobody) = FocusTrail().apply { moved(before, after, own) }.session
        val moved = session("s2", "t3", tab("t3", "f", "e", "f"))
        assertEquals("s2", session(views(work, moved)))
        assertNull("The app's own", session(views(work, moved)) { it == "f" })
        assertNull("The focused pane closed", session(views(work, session("s2", "t3", tab("t3", "f", "f")))))
        assertNull("A new session", session(views(work, other, session("s3", "t4", tab("t4", "g", "g")))))
        assertNull("The same focus after a change of owner", session(views(work, other.copy(revision = 2))))
        assertNull("Two at once", session(views(work.copy(activeTab = "t2"), moved)))
    }

    @Test fun aClosedPaneLeavesItsTabBehind() {
        val trail = FocusTrail()
        assertEquals("b", trail.at(views(work), "b"))
        assertEquals("a", trail.at(views(session("s1", "t2", tab("t1", "a", "a"), tab("t2", "c", "c"))), "b"))
        assertNull("The tab closed too", trail.at(views(session("s1", "t2", tab("t2", "c", "c"))), "b"))
        assertNull("Never seen", FocusTrail().at(views(work), "z"))
    }

    @Test fun nobodyIsTakenToWhatCannotBeShown() {
        val files = Tab("t1", "", "x", null, listOf(pane("a"), pane("x", creator = "com.superlogical.viewer.file")))
        assertNull(FocusTrail().at(views(session("s1", "t1", files)), "a"))
        val hidden = Tab("t1", "", "x", null, listOf(pane("a"), pane("x", minimized = true)))
        assertNull(FocusTrail().at(views(session("s1", "t1", hidden)), "a"))
        assertNull(FocusTrail().at(views(session("s1", "t1", tab("t1", null, "a"))), "a"))
    }
}
