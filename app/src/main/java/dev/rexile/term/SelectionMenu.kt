package dev.rexile.term

import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import dev.rexile.data.*

/** The menu next to what is selected in a [TerminalView]. */
internal class SelectionMenu(private val view: TerminalView) {
    private var mode: ActionMode? = null
    val open get() = mode != null

    /** Where a right click asked for it, when nothing is selected. */
    var at: Pair<Float, Float>? = null

    fun show() {
        mode?.let { return it.invalidate() }
        mode = view.startActionMode(Callback(), ActionMode.TYPE_FLOATING)
    }

    fun finish() {
        mode?.finish()
        mode = null
    }

    /** Out of the way while a handle moves. */
    fun hide() { mode?.hide(ActionMode.DEFAULT_HIDE_DURATION.toLong()) }

    private inner class Callback : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = true

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.clear()
            val text = view.term?.selectionText().orEmpty().trim()
            if (text.isNotEmpty() || at == null) menu.add(0, 1, 0, "Copy")
            if (view.session != null) menu.add(0, 2, 1, "Paste")
            if (Links.isUrl(text)) menu.add(0, 4, 2, "Open")
            if (Links.isPath(text)) menu.add(0, 5, 2, "Download")
            if (text.isNotEmpty() && text.length <= 512 && '\n' !in text && '\r' !in text) menu.add(0, 6, 3, "Find")
            if (text.isNotEmpty() && text.length <= 32_768 && view.host?.canCompose == true) menu.add(0, 7, 4, "Compose")
            menu.add(0, 3, 5, "Select all")
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val selected = view.term?.selectionText().orEmpty()
            val text = selected.trim()
            when (item.itemId) {
                1 -> view.copySelection()
                2 -> {
                    view.pasteClipboard()
                    view.finishSelection()
                }
                3 -> {
                    view.term?.selectAll()
                    view.refresh()
                    mode.invalidate()
                }
                4 -> {
                    view.finishSelection()
                    view.host?.onOpenLink(text)
                }
                5 -> {
                    view.finishSelection()
                    view.host?.onDownload(text)
                }
                6 -> {
                    view.finishSelection()
                    view.host?.onFind(text)
                }
                7 -> {
                    view.finishSelection()
                    if (view.host?.canCompose == true) view.host?.onCompose(selected)
                }
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            this@SelectionMenu.mode = null
            at = null
            if (!view.holdsSelection) {
                view.term?.clearSelection()
                view.refresh()
            }
        }

        override fun onGetContentRect(mode: ActionMode, over: View, out: Rect) {
            val m = view.metrics ?: return
            if (view.term?.selectionBounds(view.bounds) != true) {
                at?.let { (x, y) -> out.set(x.toInt(), y.toInt(), x.toInt() + 1, y.toInt() + 1) }
                return
            }
            val above = (view.gridTop + view.bounds[1].coerceIn(0, view.frame.rows) * m.cellH * view.scale).toInt()
            val below = (view.gridTop + (view.bounds[3] + 1).coerceIn(0, view.frame.rows) * m.cellH * view.scale).toInt()
            val oneLine = view.bounds[1] == view.bounds[3]
            out.set(
                if (oneLine) (view.pad + view.bounds[0] * m.cellW * view.scale).toInt() else 0, above,
                if (oneLine) (view.pad + (view.bounds[2] + 1) * m.cellW * view.scale).toInt() else view.width, below + (14 * view.density).toInt(),
            )
        }
    }
}
