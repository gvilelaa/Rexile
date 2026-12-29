package dev.rexile

import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.rexile.core.*
import dev.rexile.ui.*
import org.junit.Assert.*
import org.junit.Test

class OverviewGesturesTest {
    private val ids = listOf("one", "two", "three", "four")

    @Test fun movingToASlotLeavesAllOtherTabsInOrder() {
        for (id in ids) for (slot in ids.indices) {
            val moved = moveTabTo(ids, id, slot)
            assertEquals(id, moved[slot])
            assertEquals(ids - id, moved - id)
            // Rex receives the next tab as the anchor, or no anchor for the last slot.
            val before = moved.getOrNull(slot + 1)
            val server = (ids - id).toMutableList()
            server.add(before?.let(server::indexOf) ?: server.size, id)
            assertEquals(moved, server)
        }
    }

    @Test fun staleOrOutOfBoundsMovesDoNothing() {
        assertSame(ids, moveTabTo(ids, "missing", 0))
        assertSame(ids, moveTabTo(ids, "one", -1))
        assertSame(ids, moveTabTo(ids, "two", ids.size))
        assertSame(ids, moveTabTo(ids, "three", 2))
    }

    @Test fun edgeScrollingIsSymmetricAndBoundedEvenInShortWindows() {
        for (height in listOf(120f, 900f)) {
            assertEquals(0f, edgeSpeed(height / 2, height, 72f), 0f)
            assertEquals(-1f, edgeSpeed(-100f, height, 72f), 0f)
            assertEquals(1f, edgeSpeed(height + 100f, height, 72f), 0f)
            val near = edgeSpeed(12f, height, 72f)
            assertTrue(near < edgeSpeed(25f, height, 72f))
            assertEquals(-near, edgeSpeed(height - 12f, height, 72f), 0.0001f)
        }
        assertEquals(0f, edgeSpeed(0f, 0f, 0f), 0f)
    }

    @Test fun closeNeedsAnUpwardFlickOrACommittedPull() {
        assertFalse(shouldCloseTab(4f, 5000f, 300f))
        assertFalse(shouldCloseTab(60f, -1000f, 300f))
        assertFalse(shouldCloseTab(100f, 0f, 300f))
        assertTrue(shouldCloseTab(120f, 0f, 300f))
        assertTrue(shouldCloseTab(60f, 700f, 300f))
        assertFalse(shouldCloseTab(60f, 700f, 600f))
        assertFalse(shouldCloseTab(60f, 700f, 0f))
    }

    private val left = Rect4(0f, 0f, 0.5f, 1f)
    private val right = Rect4(0.5f, 0f, 0.5f, 1f)
    private val rects = mapOf("a" to left, "b" to right)

    @Test fun asymmetricPanesKeepTheirPhysicalDropTargetsInBothDirections() {
        val columns = mapOf(
            "a" to Rect4(0f, 0f, 0.125f, 1f),
            "b" to Rect4(0.125f, 0f, 0.625f, 1f),
            "c" to Rect4(0.75f, 0f, 0.25f, 1f),
        )
        val target = columns.getValue("c")
        for (direction in LayoutDirection.entries) {
            assertEquals(IntOffset.Zero, paneOrigin.align(IntSize(100, 160), IntSize(400, 160), direction))
        }
        assertEquals(Modifier.absoluteOffset(300.dp, 0.dp).size(100.dp, 160.dp), Modifier.paneBounds(target, 400.dp, 160.dp))
        val drop = dropAt(columns, "a", 310f / 400, 0.5f)
        assertEquals(PaneDrop.Beside("c", Side.Left), drop)
        assertEquals(Modifier.absoluteOffset(300.dp, 0.dp).size(50.dp, 160.dp), Modifier.paneBounds(drop!!.area(target), 400.dp, 160.dp))
    }

    @Test fun dropInTheMiddleSwapsButEdgesPreviewTheCorrectHalf() {
        val swap = dropAt(rects, "a", 0.75f, 0.5f)
        assertEquals(PaneDrop.Swap("b"), swap)
        assertEquals(right, swap!!.area(right))
        fun check(x: Float, y: Float, side: Side, area: Rect4) {
            val drop = dropAt(rects, "a", x, y)
            assertEquals(PaneDrop.Beside("b", side), drop)
            assertEquals(area, drop!!.area(right))
        }
        check(0.52f, 0.5f, Side.Left, Rect4(0.5f, 0f, 0.25f, 1f))
        check(0.98f, 0.5f, Side.Right, Rect4(0.75f, 0f, 0.25f, 1f))
        check(0.75f, 0.1f, Side.Up, Rect4(0.5f, 0f, 0.5f, 0.5f))
        check(0.75f, 0.9f, Side.Down, Rect4(0.5f, 0.5f, 0.5f, 0.5f))
    }

    @Test fun droppingOutsideOnSelfOrAfterARemovalCancels() {
        assertNull(dropAt(rects, "a", 0.1f, 0.2f))
        assertNull(dropAt(rects, "a", 1.1f, 0.2f))
        assertNull(dropAt(rects, "a", 0.7f, -0.1f))
        assertNull(dropAt(rects - "a", "a", 0.7f, 0.2f))
        assertNull(dropAt(rects - "b", "a", 0.7f, 0.2f))
        assertNull(dropAt(rects + ("b" to right.copy(w = 0f)), "a", 0.5f, 0.2f))
    }

    @Test fun growingAPaneMovesTheDividerAwayFromItsSide() {
        val split = LayoutNode.Split("s", true, 0.5f, LayoutNode.Leaf("a", left), LayoutNode.Leaf("b", right), Rect4.Full)
        assertEquals(0.6f, split.paneRatio("a", 0.5f, grow = true), 0.0001f)
        assertEquals(0.4f, split.paneRatio("b", 0.5f, grow = true), 0.0001f)
        assertEquals(0.92f, split.paneRatio("b", 0.9f, grow = false), 0.0001f)
        assertEquals(0.08f, split.paneRatio("a", 0.1f, grow = false), 0.0001f)
        assertEquals(0.5f, split.paneRatio("absent", 0.5f, grow = true), 0f)
    }

    @Test fun stepsNeverResizeInReverseAtDesktopExtremes() {
        val split = LayoutNode.Split("s", true, 0.95f, LayoutNode.Leaf("a", left), LayoutNode.Leaf("b", right), Rect4.Full)
        assertEquals(0.95f, split.paneRatio("a", 0.95f, grow = true), 0f)
        assertEquals(0.05f, split.paneRatio("b", 0.05f, grow = true), 0f)
        assertEquals(0.85f, split.paneRatio("a", 0.95f, grow = false), 0.0001f)
    }

    @Test fun panePickerAndDetailsIdentifyTheSameWindow() {
        val a = Pane("a", "Build", TERMINAL, null, left, "tiled", floating = false, minimized = false)
        val b = a.copy(blockId = "b", label = "Build", rect = right, layerId = "window", floating = true, minimized = true)
        val tab = Tab("t", "", "a", "a", listOf(a, b))
        assertEquals("Build", paneName(a, null))
        assertEquals("Pane 1 of 2 · Zoomed", panePosition(tab, a))
        assertEquals("Pane 2 of 2 · Minimized", panePosition(tab, b))
        assertEquals("Pane 2 of 2 · Floating", panePosition(tab, b.copy(minimized = false)))
    }

    @Test fun gridUsesTheRemainingWidthAndMakesRoomForLargeType() {
        fun grid(width: Int, scale: Float = 1f, tabs: Int = 20) = tabGridSize(width.dp, 640.dp, false, tabs, scale)
        assertEquals(1, grid(320).columns)
        assertEquals(2, grid(360).columns)
        assertEquals(1, grid(360, 1.6f).columns)
        assertEquals(2, grid(616).columns)
        assertEquals(3, grid(900).columns)
        assertEquals(1, grid(1024, tabs = 1).columns)
        assertEquals(2, grid(1024, tabs = 2).columns)
        assertTrue(grid(1024, tabs = 1).width < 500.dp)
    }

    @Test fun gridKeepsShortWindowsUsableAndRespectsItsBounds() {
        for (width in listOf(240, 320, 440, 600, 1024, 1600)) for (tabs in listOf(1, 2, 27)) {
            val grid = tabGridSize(width.dp, 260.dp, true, tabs, 1f)
            assertTrue(grid.columns in 1..tabs)
            assertTrue(grid.width <= width.dp)
            assertTrue(grid.previewHeight > 0.dp)
            assertTrue(grid.previewHeight + 88.dp <= 260.dp)
        }
    }
}
