package dev.rexile.core

import kotlinx.serialization.json.JsonObject
import kotlin.math.abs

/** How a tab divides its space: a tree of splits with panes at the ends. */
sealed interface LayoutNode {
    val rect: Rect4

    data class Leaf(val blockId: String, override val rect: Rect4) : LayoutNode

    /** [horizontal] puts [before] on the left and [after] on the right. Otherwise [before] is on top. */
    data class Split(val id: String, val horizontal: Boolean, val ratio: Float, val before: LayoutNode, val after: LayoutNode, override val rect: Rect4) : LayoutNode
}

fun LayoutNode.leaves(): List<String> = when (this) {
    is LayoutNode.Leaf -> listOf(blockId)
    is LayoutNode.Split -> before.leaves() + after.leaves()
}

fun LayoutNode.splits(): List<LayoutNode.Split> = when (this) {
    is LayoutNode.Leaf -> emptyList()
    is LayoutNode.Split -> listOf(this) + before.splits() + after.splits()
}

fun parseLayout(o: JsonObject): LayoutNode? {
    val rect = Rect4.of(o.arr("rect"))
    o.str("block_id")?.let { return LayoutNode.Leaf(it, rect) }
    val s = o.obj("split") ?: return null
    val before = parseLayout(s.obj("before") ?: return null) ?: return null
    val after = parseLayout(s.obj("after") ?: return null) ?: return null
    return LayoutNode.Split(s.str("split_id").orEmpty(), s.str("direction") != "vertical", s["ratio"]?.double()?.toFloat() ?: 0.5f, before, after, rect)
}

enum class Side { Left, Right, Up, Down;
    val horizontal get() = this == Left || this == Right
    val before get() = this == Left || this == Up

    companion object {
        fun of(s: String?) = entries.firstOrNull { it.name.equals(s, ignoreCase = true) }
    }
}

/** A change to one divider: the share of its split that goes to the part before it. */
data class Resize(val horizontal: Boolean, val before: String, val after: String, val ratio: Float)

object Layouts {
    /** Counts the columns, or rows, that a part of the layout holds side by side. */
    private fun span(n: LayoutNode, horizontal: Boolean): Int = when {
        n !is LayoutNode.Split -> 1
        n.horizontal == horizontal -> span(n.before, horizontal) + span(n.after, horizontal)
        else -> maxOf(span(n.before, horizontal), span(n.after, horizontal))
    }

    /** Where every pane goes, with some splits set to another ratio while a finger moves their divider. */
    fun rects(root: LayoutNode, ratios: Map<String, Float> = emptyMap()): Map<String, Rect4> = buildMap { place(root, root.rect, ratios, this, null) }

    /** The space that each split divides, with the same changes. */
    fun frames(root: LayoutNode, ratios: Map<String, Float> = emptyMap()): Map<String, Rect4> = buildMap { place(root, root.rect, ratios, null, this) }

    private fun place(n: LayoutNode, r: Rect4, ratios: Map<String, Float>, panes: MutableMap<String, Rect4>?, splits: MutableMap<String, Rect4>?) {
        when (n) {
            is LayoutNode.Leaf -> panes?.put(n.blockId, r)
            is LayoutNode.Split -> {
                splits?.put(n.id, r)
                val k = ratios[n.id] ?: n.ratio
                val a = if (n.horizontal) r.copy(w = r.w * k) else r.copy(h = r.h * k)
                val b = if (n.horizontal) Rect4(r.x + r.w * k, r.y, r.w * (1 - k), r.h) else Rect4(r.x, r.y + r.h * k, r.w, r.h * (1 - k))
                place(n.before, a, ratios, panes, splits)
                place(n.after, b, ratios, panes, splits)
            }
        }
    }

    /** The dividers to move so that panes in a line get equal shares. */
    fun balance(root: LayoutNode): List<Resize> = root.splits().mapNotNull { s ->
        val a = span(s.before, s.horizontal)
        val b = span(s.after, s.horizontal)
        val ratio = a.toFloat() / (a + b)
        if (abs(ratio - s.ratio) < 0.002f) null else s.at(ratio)
    }

    fun LayoutNode.Split.at(ratio: Float) = Resize(horizontal, before.leaves().first(), after.leaves().first(), ratio.coerceIn(0.05f, 0.95f))

    /** Moves the divider nearest to a pane toward [side], by a share of the split it divides. */
    fun resize(root: LayoutNode, blockId: String, side: Side, amount: Float): Resize? {
        val around = root.splits().filter { it.horizontal == side.horizontal && blockId in it.leaves() }
        // The innermost split is the one whose divider touches the pane.
        val s = around.lastOrNull() ?: return null
        return s.at(s.ratio + if (side.before) -amount else amount)
    }

    /** The pane next to one, on the given side: the closest, and then the one that lines up best. */
    fun neighbour(panes: List<Pane>, from: Pane, side: Side): Pane? {
        val f = from.rect
        return panes.filter { it.blockId != from.blockId && !it.minimized && it.floating == from.floating }.mapNotNull { p ->
            val r = p.rect
            val gap = when (side) {
                Side.Left -> f.x - (r.x + r.w)
                Side.Right -> r.x - (f.x + f.w)
                Side.Up -> f.y - (r.y + r.h)
                Side.Down -> r.y - (f.y + f.h)
            }
            val shared = if (side.horizontal) minOf(f.y + f.h, r.y + r.h) - maxOf(f.y, r.y) else minOf(f.x + f.w, r.x + r.w) - maxOf(f.x, r.x)
            if (gap < -0.01f || shared <= 0.001f) null else Triple(p, gap, shared)
        }.minWithOrNull(compareBy({ (it.second * 100).toInt() }, { -it.third }))?.first
    }
}
