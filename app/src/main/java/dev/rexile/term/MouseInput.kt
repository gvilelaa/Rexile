package dev.rexile.term

import android.content.res.Configuration
import android.view.KeyEvent
import android.view.MotionEvent
import dev.rexile.data.*

/** A mouse on a [TerminalView]. It selects text by dragging, as on a desktop, unless the program wants it. Shift takes it back. */
internal class MouseInput(private val view: TerminalView) {
    private var pressed = 0
    private var anchor: Pair<Int, Int>? = null
    var stretching = false
        private set
    private var clicks = 0
    private var lastPress = 0L
    private var lastCell = -1 to -1
    private var hovered = -1 to -1

    fun onTouch(e: MotionEvent): Boolean {
        if (view.session == null) return true
        val shift = e.metaState and KeyEvent.META_SHIFT_ON != 0
        val at = view.cell(e.x, e.y)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.parent?.requestDisallowInterceptTouchEvent(true)
                val moving = !view.scroller.isFinished
                view.scroller.forceFinished(true)
                view.requestFocus()
                val button = if (e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) 2 else if (e.buttonState and MotionEvent.BUTTON_TERTIARY != 0) 3 else 1
                if (view.frame.mouseTracking && !shift) {
                    pressed = button
                    view.mouse(0, button, e.x, e.y)
                    return true
                }
                pressed = 0
                anchor = null
                if (button == 2) {
                    view.menu.at = e.x to e.y
                    view.menu.show()
                    return true
                }
                if (button != 1 || moving) return true
                clicks = if (e.eventTime - lastPress < 400 && at == lastCell) clicks % 3 + 1 else 1
                lastPress = e.eventTime
                lastCell = at
                when {
                    shift && view.frame.hasSelection -> {
                        stretching = true
                        view.term?.stretchSelection(at.first, at.second)
                    }
                    clicks == 2 -> view.term?.selectWord(at.first, at.second)
                    clicks == 3 -> view.term?.selectLine(at.first, at.second)
                    else -> anchor = at
                }
                view.refresh()
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressed != 0) {
                    view.mouse(2, pressed, e.x, e.y)
                    return true
                }
                val from = anchor
                if (from != null && !stretching && at != from) {
                    stretching = true
                    view.menu.finish()
                    view.term?.startSelection(from.first, from.second, rectangle = e.metaState and KeyEvent.META_ALT_ON != 0)
                }
                if (stretching) {
                    view.term?.stretchSelection(at.first, at.second)
                    view.followEdge(e.x, e.y)
                    view.refresh()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.removeCallbacks(view.edgeScroll)
                if (pressed != 0) {
                    view.mouse(1, pressed, e.x, e.y)
                    pressed = 0
                    return true
                }
                val still = anchor != null && !stretching
                anchor = null
                if (still) {
                    if (view.frame.hasSelection || view.menu.open) view.finishSelection()
                    else if (!view.openLinkAt(at.first, at.second) && !view.settings.manualKeyboard && view.resources.configuration.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_NO) view.showKeyboard()
                    view.performClick()
                } else if (stretching || clicks > 1) {
                    if (view.term?.selectionText().isNullOrEmpty()) view.finishSelection() else view.menu.show()
                }
                stretching = false
            }
        }
        return true
    }

    /** False when the program doesn't follow the pointer. */
    fun onHover(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_HOVER_MOVE || view.session == null || view.metrics == null || !view.frame.mouseTracking) return false
        val at = view.cell(e.x, e.y)
        // The engine knows whether the program asked for motion without a button.
        if (at != hovered) {
            hovered = at
            view.mouse(2, 0, e.x, e.y)
        }
        return true
    }
}
