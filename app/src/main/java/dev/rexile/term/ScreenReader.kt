package dev.rexile.term

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityNodeProvider
import androidx.core.R
import dev.rexile.core.count
import java.text.BreakIterator
import kotlin.math.max

/**
 * What a screen reader gets of a terminal. Each line with something on it is an item of its own, so it can be read by
 * touch or one after another. New output is read out once it pauses, if it's short, and only counted if it isn't.
 */
internal class ScreenReader(private val view: TerminalView, private val screen: Screen) : AccessibilityNodeProvider() {
    /** The terminal as it was last drawn. */
    interface Screen {
        val rows: Int
        /** The row that the cursor is in, or -1. */
        val cursor: Int
        val cols: Int
        /** How many rows were written, with the history. */
        val total: Int
        fun text(row: Int): String
        /** The column where the first link of a row starts, or null. */
        fun link(row: Int): Int?
        /** Where a row is in the view, which can be out of sight. */
        fun place(row: Int, out: Rect)
        fun copy(text: String)
        fun open(row: Int, column: Int)
        /** Whether someone wants to hear new output. */
        val reads: Boolean
        /** Whether it may be read out now: this terminal is in use, at its end and not asking for a secret. */
        val speaks: Boolean
    }

    private val manager = view.context.getSystemService(AccessibilityManager::class.java)
    private val exploring get() = manager.isEnabled && manager.isTouchExplorationEnabled
    private val box = Rect()
    private val corner = IntArray(2)

    // ---- Lines ----

    /** The row that the screen reader is on, and the one under a finger. */
    private var on = NONE
    private var under = NONE

    private fun seen(row: Int): Boolean {
        if (row !in 0 until screen.rows) return false
        screen.place(row, box)
        return box.intersect(0, 0, view.width, view.height)
    }

    override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
        if (id == HOST_VIEW_ID) {
            @Suppress("DEPRECATION") val info = AccessibilityNodeInfo.obtain(view)
            view.onInitializeAccessibilityNodeInfo(info)
            // The one that's being read stays, even if a program has just emptied it.
            for (row in 0 until screen.rows) if (seen(row) && (row == on || spoken(screen.text(row)).isNotEmpty())) info.addChild(view, row)
            return info
        }
        val shown = seen(id)
        if (!shown && id != on) return null
        @Suppress("DEPRECATION") val info = AccessibilityNodeInfo.obtain(view, id)
        val said = if (id < screen.rows) spoken(screen.text(id)) else ""
        info.setParent(view)
        info.packageName = view.context.packageName
        info.className = "android.widget.TextView"
        info.text = said.ifEmpty { "Blank line" }
        info.isEnabled = true
        info.isScreenReaderFocusable = true
        info.isVisibleToUser = shown && view.isShown
        view.getLocationOnScreen(corner)
        box.offset(corner[0], corner[1])
        info.setBoundsInScreen(box)
        info.isAccessibilityFocused = on == id
        info.addAction(if (on == id) AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS else AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
        if (said.isNotEmpty()) {
            info.addAction(AccessibilityAction(COPY, "Copy line"))
            // A path or a command often has to be spelled out.
            info.movementGranularities = AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER or AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
            info.addAction(AccessibilityAction.ACTION_NEXT_AT_MOVEMENT_GRANULARITY)
            info.addAction(AccessibilityAction.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY)
        }
        if (shown && screen.link(id) != null) info.addAction(AccessibilityAction(OPEN, "Open link"))
        return info
    }

    override fun performAction(id: Int, action: Int, arguments: Bundle?): Boolean {
        if (id == HOST_VIEW_ID) return view.performAccessibilityAction(action, arguments)
        // The terminal can have become shorter since the screen reader last looked.
        if (id !in 0 until screen.rows && action != AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS) return false
        when (action) {
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                if (on == id || !manager.isEnabled) return false
                if (on != NONE) leave()
                on = id
                spelled = null
                send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
            }
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> if (on == id) leave() else return false
            AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY ->
                return spell(id, action, arguments?.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT) ?: return false)
            // Pressing a line presses the terminal.
            AccessibilityNodeInfo.ACTION_CLICK -> return view.performAccessibilityAction(action, arguments)
            COPY -> screen.copy(screen.text(id))
            OPEN -> screen.open(id, screen.link(id) ?: return false)
            else -> return false
        }
        return true
    }

    override fun findFocus(focus: Int): AccessibilityNodeInfo? =
        if (focus == AccessibilityNodeInfo.FOCUS_ACCESSIBILITY && on != NONE) createAccessibilityNodeInfo(on) else null

    private fun leave() {
        val was = on
        on = NONE
        send(was, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
    }

    /** The part of the line that was read last, letter by letter or word by word. */
    private var spelled: IntRange? = null

    private fun spell(id: Int, action: Int, by: Int): Boolean {
        val text = spoken(screen.text(id))
        val part = next(text, spelled.takeIf { on == id }, by == AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD, action == AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY) ?: return false
        spelled = part
        send(id, AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY) {
            fromIndex = part.first
            toIndex = part.last + 1
            this.action = action
            movementGranularity = by
        }
        return true
    }

    /** A finger that explores the screen. False if there's no line under it. */
    fun hover(e: MotionEvent): Boolean {
        if (!exploring) return false
        val at = when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> (0 until screen.rows).firstOrNull { row ->
                screen.place(row, box)
                e.y.toInt() in box.top until box.bottom && spoken(screen.text(row)).isNotEmpty()
            } ?: NONE
            else -> NONE
        }
        val was = under
        if (at != was) {
            under = at
            if (at != NONE) send(at, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            if (was != NONE) send(was, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }
        return at != NONE
    }

    private fun send(id: Int, type: Int, fill: AccessibilityEvent.() -> Unit = {}) {
        if (!manager.isEnabled) return
        @Suppress("DEPRECATION") val e = AccessibilityEvent.obtain(type)
        e.packageName = view.context.packageName
        e.className = "android.widget.TextView"
        if (id != HOST_VIEW_ID && id < screen.rows) e.text.add(spoken(screen.text(id)))
        e.setSource(view, id)
        e.fill()
        view.parent?.requestSendAccessibilityEvent(view, e)
    }

    // ---- What's new ----

    private var known: Page? = null
    private var told = 0L
    private var scrolled = false
    private var stale = false
    private val tellChange = Runnable {
        stale = false
        send(HOST_VIEW_ID, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) { contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE }
    }
    private val tellOutput = Runnable { readNew() }

    /** The view drew something else. Costs nothing while no screen reader is on. */
    fun drawn() {
        if (!exploring) {
            known = null
            return
        }
        if (scrolled) {
            // The screen reader waits for this before it goes on to a line that just came into view.
            scrolled = false
            send(HOST_VIEW_ID, AccessibilityEvent.TYPE_VIEW_SCROLLED)
        }
        // Without it, a screen reader goes on with the lines that it read before.
        if (!stale) {
            stale = true
            view.postDelayed(tellChange, CHANGE_MS)
        }
        view.removeCallbacks(tellOutput)
        if (!screen.reads) known = null
        else view.postDelayed(tellOutput, max(QUIET_MS, told + PAUSE_MS - SystemClock.uptimeMillis()))
    }

    /** The next frame shows other lines, because the screen reader asked for them. */
    fun scrolls() { scrolled = true }

    /** Another terminal, or none. */
    fun reset() {
        view.removeCallbacks(tellChange)
        view.removeCallbacks(tellOutput)
        stale = false
        scrolled = false
        known = null
        on = NONE
        under = NONE
    }

    private fun readNew() {
        if (!exploring) return
        val now = Page((0 until screen.rows).map { spoken(screen.text(it)) }, screen.cursor, screen.total, screen.cols)
        val said = known?.takeIf { screen.speaks }?.let { news(it, now) }
        // What wasn't read out in time isn't new any more.
        known = now
        if (said == null) return
        told = SystemClock.uptimeMillis()
        // Android would rather have a live region. That reads all of its text at each change, not what's new.
        @Suppress("DEPRECATION") view.announceForAccessibility(said)
    }

    /** A screen as it's read out. */
    internal class Page(val lines: List<String>, val cursor: Int, val total: Int, val cols: Int = 80)

    companion object {
        private const val NONE = Int.MIN_VALUE
        private val COPY = R.id.accessibility_custom_action_0
        private val OPEN = R.id.accessibility_custom_action_1

        /** Output that goes on without a pause this long isn't read. */
        private const val QUIET_MS = 600L
        private const val PAUSE_MS = 3_000L
        private const val CHANGE_MS = 400L
        private const val MOST_LINES = 8
        private const val MOST_LETTERS = 500

        /** [line] without frames, bars, spinners and icons, which say nothing or a lot of nothing when read out. */
        fun spoken(line: String): String {
            val out = StringBuilder(line.length)
            for (c in line) if (c.isWhitespace() || c in '\u2500'..'\u259F' || c in '\u2800'..'\u28FF' || c in '\uE000'..'\uF8FF') {
                if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            } else out.append(c)
            return out.trimEnd().toString()
        }

        /** The letter or word of [text] after or before [from], or the first or last one. Null past the end. */
        fun next(text: String, from: IntRange?, words: Boolean, forward: Boolean): IntRange? {
            val cuts = if (words) BreakIterator.getWordInstance() else BreakIterator.getCharacterInstance()
            cuts.setText(text)
            var at = if (from == null) (if (forward) 0 else text.length) else (if (forward) from.last + 1 else from.first).coerceAtMost(text.length)
            while (true) {
                val to = if (forward) cuts.following(at.takeIf { it < text.length } ?: return null) else cuts.preceding(at.takeIf { it > 0 } ?: return null)
                val part = minOf(at, to) until maxOf(at, to)
                // Between words there are spaces and marks, which only letters stop at.
                if (!words || text.substring(part).any(Char::isLetterOrDigit)) return part
                at = to
            }
        }

        /** What to say about the change from [was] to [now], or null for nothing. */
        fun news(was: Page, now: Page): String? {
            val old = was.lines
            val new = now.lines
            // The keyboard came or went, or the phone turned. That moves lines and wraps them again.
            if (old.size != new.size || was.cols != now.cols) return null
            // Only the line that someone writes on. The keyboard says what they type.
            if (was.cursor == now.cursor && new.indices.all { it == now.cursor || new[it] == old[it] }) return null
            // How far the old lines went up. The cursor's may have grown since.
            val up = old.indices.firstOrNull { by ->
                val kept = (by until old.size).filter { old[it].isNotEmpty() && it - by < new.size }
                kept.isNotEmpty() && kept.all { if (it == was.cursor) new[it - by].startsWith(old[it]) else new[it - by] == old[it] }
            }
            val changed = when {
                up != null -> new.indices.filter { it + up !in old.indices || old[it + up] != new[it] }
                // A program redrew a part of the screen in place.
                new.indices.count { new[it] == old[it] } * 2 >= new.size -> new.indices.filter { old[it] != new[it] }
                else -> new.indices.toList()
            }
            val fresh = changed.filter { at ->
                val line = new[at]
                when {
                    line.none(Char::isLetterOrDigit) -> false
                    // The same prompt again.
                    at == now.cursor && old.any { it.startsWith(line) } -> false
                    // The rest of a command that someone has just typed or pasted. It can hold a secret.
                    up != null && at + up == was.cursor && line.startsWith(old[was.cursor]) -> false
                    else -> true
                }
            }
            if (fresh.isEmpty()) return null
            val passed = if (up == null) now.total - was.total - (if (now.cursor in changed && now.cursor !in fresh) 1 else 0) else 0
            if (passed <= 0 && fresh.size <= MOST_LINES && fresh.sumOf { new[it].length } <= MOST_LETTERS) return fresh.joinToString("\n") { new[it] }
            // Once the history is full, or the screen was cleared, nobody knows.
            val many = if (up != null || passed >= fresh.size) count(max(fresh.size, passed), "new line") else "Many new lines"
            return "$many. ${new[fresh.lastOrNull { it != now.cursor } ?: fresh.last()].take(MOST_LETTERS / 2)}"
        }
    }
}
