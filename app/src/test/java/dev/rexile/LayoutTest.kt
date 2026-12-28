package dev.rexile

import dev.rexile.core.LayoutNode
import dev.rexile.core.Layouts
import dev.rexile.core.RexJson
import dev.rexile.core.Side
import dev.rexile.core.leaves
import dev.rexile.core.parseSessionView
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {
    private fun leaf(id: String, r: String) = """{"rect":$r,"block_id":"$id"}"""

    /** A on the left, and B over C on the right. */
    private val tab = parseSessionView(
        RexJson.parseToJsonElement(
            """{"session_id":"s","label":"x","revision":1,"windows":[{"window_id":"w","label":"","focused_block_id":"a","layers":[{"layer_id":"l","kind":"tiled","bounds":[0,0,1,1],
            "layout":{"rect":[0,0,1,1],"split":{"split_id":"p","direction":"horizontal","ratio":0.6,"before":${leaf("a", "[0,0,0.6,1]")},"after":{"rect":[0.6,0,0.4,1],"split":{"split_id":"q","direction":"vertical","ratio":0.25,
            "before":${leaf("b", "[0.6,0,0.4,0.25]")},"after":${leaf("c", "[0.6,0.25,0.4,0.75]")}}}}},
            "blocks":[{"block_id":"a","creator_name":"com.superlogical.terminal"},{"block_id":"b","creator_name":"com.superlogical.terminal"},{"block_id":"c","creator_name":"com.superlogical.terminal"}]}]}]}""",
        ) as JsonObject,
    ).tabs.single()
    private val root = tab.layout!!
    private fun pane(id: String) = tab.panes.first { it.blockId == id }

    @Test fun readsTheTree() {
        assertEquals(listOf("a", "b", "c"), root.leaves())
        assertTrue((root as LayoutNode.Split).horizontal)
        assertEquals(0.25f, pane("b").rect.h, 0.001f)
    }

    @Test fun balancesByColumnsAndRows() {
        val moves = Layouts.balance(root)
        assertEquals(listOf(0.5f, 0.5f), moves.map { it.ratio })
        assertEquals("a" to "b", moves[0].before to moves[0].after)
        assertEquals(false, moves[1].horizontal)
    }

    @Test fun findsNeighbours() {
        assertEquals("c", Layouts.neighbour(tab.panes, pane("a"), Side.Right)?.blockId)
        assertEquals("a", Layouts.neighbour(tab.panes, pane("b"), Side.Left)?.blockId)
        assertEquals("c", Layouts.neighbour(tab.panes, pane("b"), Side.Down)?.blockId)
        assertNull(Layouts.neighbour(tab.panes, pane("a"), Side.Up))
    }

    @Test fun resizesTheNearestDivider() {
        val r = Layouts.resize(root, "c", Side.Up, 0.05f)!!
        assertEquals(0.2f, r.ratio, 0.001f)
        assertEquals("b" to "c", r.before to r.after)
        assertEquals(0.65f, Layouts.resize(root, "c", Side.Right, 0.05f)!!.ratio, 0.001f)
        assertNull(Layouts.resize(root, "a", Side.Up, 0.05f))
    }

    @Test fun laysOutWithMovedDividers() {
        val r = Layouts.rects(root, mapOf("p" to 0.5f))
        assertEquals(0.5f, r.getValue("a").w, 0.001f)
        assertEquals(0.5f, r.getValue("c").x, 0.001f)
        assertEquals(0.75f, r.getValue("c").h, 0.001f)
        assertEquals(0.5f, Layouts.frames(root, mapOf("p" to 0.5f)).getValue("q").w, 0.001f)
    }
}
