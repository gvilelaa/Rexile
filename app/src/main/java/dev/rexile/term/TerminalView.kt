package dev.rexile.term

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.ActionMode
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EdgeEffect
import android.widget.Magnifier
import android.widget.OverScroller
import androidx.collection.MutableLongObjectMap
import androidx.core.widget.EdgeEffectCompat
import dev.rexile.core.EnterRole
import dev.rexile.core.GridSize
import dev.rexile.core.KeyInput
import dev.rexile.core.ProcessInfo
import dev.rexile.core.Shown
import dev.rexile.core.TerminalSession
import dev.rexile.data.*
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sign

/** Modifier keys tapped on the key bar. One tap applies to the next key, and a locked one to every key. */
class StickyMods {
    enum class Hold { Off, Once, Locked }

    private val holds = arrayOf(Hold.Off, Hold.Off, Hold.Off)
    var onChange: (() -> Unit)? = null

    val ctrl get() = holds[CTRL] != Hold.Off
    val alt get() = holds[ALT] != Hold.Off
    val shift get() = holds[SHIFT] != Hold.Off
    val any get() = holds.any { it != Hold.Off }

    operator fun get(which: Int) = holds[which]
    operator fun set(which: Int, h: Hold) {
        holds[which] = h
        onChange?.invoke()
    }

    /** Lets go of all of them, for when there's nothing left on screen that shows them. */
    fun release() {
        if (!any) return
        holds.fill(Hold.Off)
        onChange?.invoke()
    }

    /** Ctrl, Alt and Shift for the key being sent. */
    fun take(): Triple<Boolean, Boolean, Boolean> {
        val t = Triple(ctrl, alt, shift)
        if (holds.any { it == Hold.Once }) {
            for (i in holds.indices) if (holds[i] == Hold.Once) holds[i] = Hold.Off
            onChange?.invoke()
        }
        return t
    }

    companion object {
        const val CTRL = 0
        const val ALT = 1
        const val SHIFT = 2
    }
}

class TerminalView(context: Context) : View(context) {
    interface Host {
        /** Runs the shortcut that a key belongs to. False lets the key through to the program. */
        fun onKey(k: KeyInput): Boolean = false
        /** Whether a key sequence has begun, so that the next letter belongs to it. */
        val inSequence: Boolean get() = false
        /** Whether the shortcut that [onKey] just ran should run again while its key is held. */
        val repeats: Boolean get() = false
        fun onPinchIn() {}
        fun onZoom(fontSize: Float, done: Boolean) {}
        /** [shown] is the address that the link's own text names, when that's an address. */
        fun onOpenLink(uri: String, shown: String? = null) {}
        /** Files to send to the terminal's computer. Call [done] once they've been read. */
        fun onPasteFiles(uris: List<Uri>, done: () -> Unit) = done()
        fun onDownload(path: String) {}
        val canCompose: Boolean get() = false
        fun onCompose(text: String) {}
        fun onFind(text: String) {}

        /** The device's keyboard typed or changed something. Android tells nobody else, unlike with touches and hardware keys. */
        fun onTyping() {}

        /** Called when the view leaves or reaches the newest output. */
        fun onAtEnd(atEnd: Boolean) {}
    }

    var host: Host? = null
    val mods = StickyMods()
    private var session: TerminalSession? = null
    private var preview: NativeTerminal? = null
    @Volatile private var reflow: NativeTerminal? = null
    private val expireReflow = Runnable { endReflow() }

    private fun endReflow() {
        val old = reflow ?: return
        reflow = null
        removeCallbacks(expireReflow)
        old.free()
        refresh()
    }

    private val term: NativeTerminal? get() = preview ?: session?.terminal?.value
    private var settings = Settings()
    private var theme = Themes.builtIn[0]
    private var metrics: CellMetrics? = null
    private var painter: GridPainter? = null
    private var painterFor: NativeTerminal? = null
    private val frame = NativeTerminal.Frame()

    /** Drawn rows by fingerprint. A row that scrolls keeps its drawing, so a scroll records only what's new. */
    private class Drawing(val hash: Long) {
        // Accents and tall fallback glyphs may reach a little past their row.
        val node = RenderNode("row").apply { setClipToBounds(false) }
        var lastUsed = 0L
    }

    private val drawn = MutableLongObjectMap<Drawing>()
    private var use = 0L
    private val shown = ArrayList<Drawing?>()
    @Volatile private var changed = true

    /**
     * When output may be drawn again. Nobody reads faster than about 60 frames a second, so a screen that can do more
     * saves it for motion, and a phone that needs long for a frame spends at most a part of its time on output.
     */
    @Volatile private var nextOutput = 0L
    private var frameCost = 0f
    var constrained = false
    var cursorMotion = true
        set(value) {
            if (field == value) return
            field = value
            if (!value) removeCallbacks(blinkTick)
            curX = -1f
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val pad = (6 * density).toInt()

    /** How far the picture is shifted down, in pixels, below one line. */
    private var shift = 0f
    private val slide get() = if (settings.smoothScroll) round(shift) else (metrics?.cellH ?: 1).let { floor(shift / it) * it }
    private var scale = 1f

    /** Where the first row starts, above the view when the grid is taller than it. */
    private var gridTop = 0f
    private var zoom = 1f
    private var zoomY = 0f

    /** Whether this screen decides the terminal's size. Otherwise the whole grid is scaled to fit. */
    var fitted = true
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    var onBackground: ((Int) -> Unit)? = null
    private var lastBackground = 0
    val displayedBackground: Int get() = if (lastBackground == 0 || painter == null) theme.background else lastBackground

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        defaultFocusHighlightEnabled = false
    }

    /** Whether the terminal keeps its size while the keyboard is open. The picture then moves to what matters. */
    var steady = false
        set(v) {
            if (field == v) return
            field = v
            kept.reset()
            removeCallbacks(gridUpdate)
            post(gridUpdate)
            invalidate()
        }
    private val kept = KeptView()

    /** A row to show with the next frame, once that says how far it has to move. */
    private var bring: Int? = null
    private var bringToTop = false

    // ---- Setup ----

    private val watcher = object : TerminalSession.Watcher {
        override fun currentScreen(): String? {
            if (preview != null || reflow != null || painterFor == null || painterFor !== term || hidden || frame.passwordInput ||
                frame.restoring || !frame.atBottom || frame.cols <= 0 || frame.rows <= 0 || frame.cols * frame.rows > 30_000
            ) return null
            return Links.screenText(frame, painterFor)
        }

        override fun shown(): Shown? {
            if (hidden) return Shown.hidden
            val drawn = painterFor?.takeIf { it === term } ?: return null
            return if (preview != null || reflow != null || !frame.atBottom || frame.cols <= 0 || frame.rows <= 0) null else Shown.of(frame, drawn)
        }

        override fun onOutput() {
            if (reflow != null) post(expireReflow)
            if (searching) searchUpdates.trySend(Unit)
            if (!changed) {
                changed = true
                val now = SystemClock.uptimeMillis()
                // Right after a key this is probably its echo, and someone is waiting for that.
                val wait = if (now - (session?.typedAt ?: 0L) < ECHO_FOR) 0 else nextOutput - now
                if (!wasAtEnd) postOnAnimationDelayed(historyTick, wait.coerceAtLeast(0))
                else if (wait <= 0) postInvalidateOnAnimation() else postInvalidateDelayed(wait)
            }
        }

        override fun onTakeOver() {
            updateGrid()
            refresh()
        }
    }

    fun attach(s: TerminalSession?) {
        if (session === s) return
        commitTyping()
        endReflow()
        session?.unwatch(watcher)
        session = s
        reader.reset()
        shift = 0f
        pending = 0f
        input?.retire()
        finishSelection()
        s?.watch(watcher)
        kept.reset()
        painter = null
        changed = true
        updateGrid()
        inputMethods.restartInput(this)
        invalidate()
    }

    /** Shows a still terminal, scaled to fit. It takes no input. */
    fun showPreview(t: NativeTerminal?) {
        if (preview === t && !isFocusable) return
        preview = t
        painter = null
        changed = true
        isFocusable = false
        invalidate()
    }

    fun configure(s: Settings, t: TermTheme, faces: TermTypefaces) {
        if (metrics?.faces === faces && settings == s && theme == t) return
        val rebuild = metrics == null || s.font != settings.font || s.fontSize != settings.fontSize || s.lineHeight != settings.lineHeight || metrics?.faces !== faces
        val imeChanged = s.textInput != settings.textInput || s.incognito != settings.incognito
        if (!s.smoothResize) endReflow()
        // Whatever is on screen by now isn't new output.
        if (s.speakOutput && !settings.speakOutput) changed = true
        settings = s
        if (rebuild) metrics = CellMetrics(faces, s.fontSize * resources.displayMetrics.scaledDensity, s.lineHeight)
        if (rebuild || t != theme) {
            theme = t
            painter = null
            term?.invalidate()
            updateGrid()
        }
        if (imeChanged) inputMethods.restartInput(this)
        invalidate()
    }

    /** How much taller, or shorter if negative, the view gets by the end of the keyboard's slide. */
    private var ahead = 0

    /**
     * Tells the view where a moving keyboard will leave it. A terminal that grows asks for its final size at
     * once, and one that shrinks waits for the end. Either way it reflows once, out of sight.
     */
    fun planHeight(delta: Int) {
        if (delta == ahead) return
        val was = ahead
        ahead = delta
        if (delta > 0 && was <= 0) {
            removeCallbacks(gridUpdate)
            post(gridUpdate)
        } else if (delta == 0) {
            removeCallbacks(gridUpdate)
            // The last step of the slide lays the view out in this same pass.
            post(gridUpdate)
        }
    }

    /**
     * Height that something laid over the terminal has taken from this view. The grid keeps that height, so that
     * opening the composer reflows nothing, and the last line stays in view just above it. For a [steady] terminal
     * that includes the keyboard.
     */
    var covered = 0
        set(v) {
            if (v == field) return
            field = v
            // The size usually changes along with it, and asks for the grid itself.
            removeCallbacks(gridUpdate)
            postDelayed(gridUpdate, 70)
        }

    /** On its way out, in room that's already the next layout's. It no longer asks for a size. */
    var leaving = false
        set(v) {
            if (v == field) return
            field = v
            if (!v) post(gridUpdate)
        }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (ahead != 0 && oldw == w) return
        removeCallbacks(gridUpdate)
        // Something else is sliding, such as a panel of keys, or the window is turning, which passes through sizes that
        // aren't its own. Resizing once at the end avoids a storm of reflows.
        if (oldw != 0 && oldh != 0) postDelayed(gridUpdate, 70) else updateGrid()
    }

    private val gridUpdate = Runnable { updateGrid() }

    /** The room that the current grid was made for. */
    private var gridWidth = 0
    private var gridHeight = 0

    private fun updateGrid() {
        val m = metrics ?: return
        // A view with no room still has a pixel, for the focus.
        if (width == 0 || height <= 1 || preview != null) return
        if (ahead < 0 || leaving) return
        val tall = height + ahead + covered
        // A split shares the keyboard's height out in fractions. A pixel lost to rounding mustn't cost a row.
        if (!steady || width != gridWidth || abs(tall - gridHeight) > 2) gridHeight = tall
        gridWidth = width
        val grid = GridSize(max(2, (width - 2 * pad) / m.cellW), max(2, gridHeight / m.cellH), m.cellW, m.cellH)
        val stream = session ?: return
        stream.setGrid(grid)
        if (settings.smoothResize && fitted && ahead == 0 && frame.atBottom && !frame.altScreen &&
            !frame.hasSelection && !searching && placements.isEmpty() && frame.cols > 0 &&
            (grid.cols != frame.cols || grid.rows != frame.rows)) {
            endReflow()
            reflow = term?.reflow(grid.cols, grid.rows) ?: return
            postDelayed(expireReflow, 700)
            refresh()
        }
    }

    // ---- Drawing ----

    // Reserve the next output frame before the decoder can schedule another one.
    // In power saving, request the draw slightly ahead of the 33 ms target so it
    // catches that vsync. Gestures and input still invalidate directly.
    private fun beginOutput(at: Long) {
        val interval = (frameCost * 4).toLong().coerceIn(if (constrained) 33 else 10, 50)
        nextOutput = at + if (constrained) interval - 5 else interval
        changed = false
    }

    // When reading earlier lines the visible screen can stay identical while thousands
    // of lines arrive. Check the engine on the UI thread before waking RenderThread.
    private val prior = IntArray(frame.meta.size)
    private val historyTick = Runnable {
        if (changed && isShown && !consumeUnchangedHistory()) invalidate()
    }

    private fun consumeUnchangedHistory(): Boolean {
        val t = term ?: return false
        val f = frame
        if (wasAtEnd || reflow != null || painter == null || painterFor !== t || session?.sharedView != false ||
            f.restoring || f.hasSelection || f.altScreen || searching || placements.isNotEmpty() ||
            barAlpha() > 0f || !isHardwareAccelerated || shown.size != f.rows + 1) return false
        f.meta.copyInto(prior)
        beginOutput(SystemClock.uptimeMillis())
        if (t.update(f) && f.matchesHistory(prior) { y -> shown[y + 1]?.hash ?: 0L }) return true
        // update consumed the dirty bits. Give the draw pass a complete frame.
        t.invalidate()
        changed = true
        return false
    }

    override fun onDraw(canvas: Canvas) {
        // Compose doesn't clip its views, so a fill would paint over the header.
        canvas.clipRect(0, 0, width, height)
        val t = reflow ?: term
        val m = metrics
        if (t == null || m == null) {
            canvas.drawColor(theme.background)
            return
        }
        if (painter == null || painterFor !== t) {
            if (painterFor !== t) {
                // Image IDs and generations are local to a snapshot, including during restore.
                pictures.clear()
                placements = emptyList()
                removeCallbacks(imageTick)
            }
            imagesSeen = -1
            painter = GridPainter(t, m, theme)
            painterFor = t
            drawn.clear()
            shown.clear()
            curX = -1f
            t.invalidate()
            changed = true
        }
        val f = frame
        val before = f.scrollOffset
        val lines = takeScroll(t, m)
        val began = System.nanoTime()
        val fresh = changed
        var rowsChanged = false
        if (fresh) {
            beginOutput(drawingTime)
            val cols = f.cols
            val rows = f.rows
            // Reading dirty rows consumes them. Each window needs its own complete frame.
            if (session?.sharedView == true && t === term) t.invalidate()
            if (!t.update(f)) return
            val resized = cols != f.cols || rows != f.rows
            if (resized) {
                curX = -1f
                shown.clear()
            }
            rowsChanged = resized || f.meta[2] != 0
            watchState()
            if (preview == null && t === term) reader.drawn()
        }
        if (lines != null) limitScroll(m, lines, f.scrollOffset - before)
        val edge = edgeColor()
        if (edge != lastBackground) {
            lastBackground = edge
            post { onBackground?.invoke(edge) }
        }
        canvas.drawColor(edge)

        val gridW = f.cols * m.cellW
        val gridH = f.rows * m.cellH
        val room = max(1, width - 2 * pad).toFloat()
        scale = when {
            preview != null -> room / gridW
            fitted -> min(1f, room / gridW)
            else -> min(1f, min(room / gridW, (if (steady) height + covered else height).toFloat() / gridH))
        }
        if (steady && preview == null) kept.update(
            f.rows, m.cellH * scale, height, f.altScreen, f.atBottom, f.used(), f.cursorX, if (f.cursorVisible) f.cursorY else -1,
        )
        gridTop = restTop(f, m)
        // What was scrolled down into view goes back once the view is tall enough for all of it.
        if (f.overscanAbove == 0 && shift > hiddenAbove(m)) shift = hiddenAbove(m)
        bring?.let { bringIntoView(m, it) }
        canvas.save()
        if (zoom != 1f) canvas.scale(zoom, zoom, 0f, zoomY)
        canvas.translate(pad.toFloat(), gridTop)
        canvas.scale(scale, scale)
        // A highlighted status bar may reach both corners. Its color belongs
        // in the margins only, never under transparent cells in the grid.
        if (edge != f.background) {
            fill.color = f.background
            fill.style = Paint.Style.FILL
            canvas.drawRect(0f, 0f, gridW.toFloat(), gridH.toFloat(), fill)
        }
        if (preview != null) {
            // Keep the end of a tall screen in view, where the prompt is.
            canvas.translate(0f, -max(0f, min(f.rows, f.used() + 1) * m.cellH - height / scale))
        }
        val first = if ((shift > 0 || gridTop > 0) && f.overscanAbove > 0) -1 else 0
        if (fresh) syncImages(t, f, m)
        // Below everything, or between the colors of the cells and their text.
        drawImages(canvas, m, BELOW_BACKGROUND)
        val between = placements.any { it.layer == BELOW_TEXT }
        val offset = slide
        if (between) {
            for (y in first until f.rows) {
                canvas.save()
                canvas.translate(0f, y * m.cellH + offset)
                painter!!.backgrounds(canvas, f, y)
                canvas.restore()
            }
            drawImages(canvas, m, BELOW_TEXT)
        }
        // The kept drawings hold a row's colors and text together, so they can't go around an image.
        val hard = canvas.isHardwareAccelerated && !between
        if (hard && (rowsChanged || shown.isEmpty())) matchRows(m)
        if (!hard && rowsChanged) shown.clear()
        // Each RenderNode already knows its row. Only fractional scrolling moves the whole grid.
        val shifted = hard && offset != 0f
        if (shifted) {
            canvas.save()
            canvas.translate(0f, offset)
        }
        for (y in first until f.rows) {
            val at = y * m.cellH + offset
            if ((at + m.cellH) * scale + gridTop < -m.cellH || at * scale + gridTop > height + m.cellH) continue
            if (hard) {
                val node = shown[y + 1]?.node ?: continue
                // Record only visible rows. Android may discard previously recorded lists.
                if (!node.hasDisplayList()) paint(node, y)
                canvas.drawRenderNode(node)
            } else {
                canvas.save()
                canvas.translate(0f, at)
                if (between) painter!!.letters(canvas, f, y) else painter!!.row(canvas, f, y)
                canvas.restore()
            }
        }
        if (shifted) canvas.restore()
        drawImages(canvas, m, ABOVE_TEXT)
        if (preview == null) {
            drawCursor(canvas, m)
            drawCompose(canvas, m)
            if (f.hasSelection) drawHandles(canvas, m)
        }
        canvas.restore()
        drawScrollbar(canvas)
        drawEdges(canvas)
        if (fresh) {
            frameCost += ((System.nanoTime() - began) / 1_000_000f - frameCost) * 0.2f
        }
    }

    /**
     * Keeps the last line on screen while the view and the grid differ in height, as they do while a keyboard
     * slides. Ghostty takes rows away and gives them back at the top, so the resize that follows moves nothing.
     */
    private fun restTop(f: NativeTerminal.Frame, m: CellMetrics): Float {
        val grid = f.rows * m.cellH
        if (steady && preview == null && height < grid * scale) return -kept.hidden
        if (preview != null || !fitted || scale < 0.99f) return 0f
        return when {
            height < grid -> min(0, height - f.used() * m.cellH).toFloat()
            f.altScreen || f.used() >= f.rows -> (height - grid).toFloat()
            else -> 0f
        }
    }

    /** Moves [row] out from above or below the view, or to its top. History moves with the next frame. */
    private fun bringIntoView(m: CellMetrics, row: Int) {
        bring = null
        if (!steady) return
        val cell = m.cellH * scale
        val above = kept.hidden - row * cell
        val below = (row + 2) * cell - kept.hidden - height
        val by = if (bringToTop) above else if (above > 0) above + cell else if (below > 0) -below else return
        if (frame.altScreen) kept.pan(by) else pending += sign(by) * ceil(abs(by) / cell) * m.cellH
        postInvalidateOnAnimation()
    }

    /** Height of the rows that [restTop] puts above the view, in the grid's own pixels. */
    private fun hiddenAbove(m: CellMetrics) = max(0f, -restTop(frame, m)) / scale

    @Volatile private var wasAtEnd = true
    val atEnd: Boolean get() = wasAtEnd
    private var wasPassword = false

    /** Passes on the changes in a new frame that matter outside the drawing. */
    private fun watchState() {
        if (preview != null) return
        val end = frame.atBottom
        if (end != wasAtEnd) {
            wasAtEnd = end
            post { host?.onAtEnd(end) }
        }
        if (frame.passwordInput != wasPassword) {
            input?.retire()
            wasPassword = frame.passwordInput
            // So that the keyboard neither suggests nor remembers what's typed into a password prompt.
            post { inputMethods.restartInput(this) }
        }
    }

    private val inputMethods get() = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    /** The color of a full-screen program's edge, so its picture runs to the edge of the phone. */
    private fun edgeColor(): Int {
        val f = frame
        if (!f.altScreen || f.cols == 0 || !settings.matchProgramBackground) return f.background
        val c = f.cells.get(f.index(0, 0) + 2)
        return if (c != 0 && c == f.cells.get(f.index(f.cols - 1, 0) + 2)) c else f.background
    }

    private fun matchRows(m: CellMetrics) {
        val f = frame
        if (shown.size != f.rows + 1) {
            shown.clear()
            repeat(f.rows + 1) { shown.add(null) }
        }
        val start = use
        val width = (f.cols + 1) * m.cellW
        for (y in -1 until f.rows) {
            val hash = f.visibleHash(y)
            val i = y + 1
            if (hash == 0L) {
                shown[i] = null
                continue
            }
            // Most output leaves most rows exactly where they were. Skip the map for those rows.
            var row = shown[i]
            if (row == null || row.hash != hash || row.lastUsed > start) {
                // A node can appear only once. Identical lines need separate drawings.
                var key = hash
                row = drawn[key]
                while (row != null && (row.lastUsed > start || row.hash != hash)) {
                    key = key * 31 + 17
                    row = drawn[key]
                }
                if (row == null) {
                    row = Drawing(hash)
                    drawn[key] = row
                }
                row.node.setPosition(0, y * m.cellH, width, (y + 1) * m.cellH)
                shown[i] = row
            }
            row.lastUsed = ++use
        }
        // Drop old drawings together. The current frame always fits, including its overscan row.
        val limit = max(96, f.rows * 2)
        if (drawn.size > limit) drawn.removeIf { _, row -> row.lastUsed <= use - limit }
    }

    private fun paint(node: RenderNode, y: Int) {
        val c = node.beginRecording()
        try {
            painter!!.row(c, frame, y)
        } finally {
            node.endRecording()
        }
    }

    // ---- Images ----

    private var placements: List<NativeTerminal.Placement> = emptyList()
    private val pictures = HashMap<Pair<Long, Long>, Bitmap>()
    private var imagesSeen = -1
    private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val source = Rect()
    private val imageTick = Runnable { refresh() }

    /** Follows the images that the program shows. Pictures stay in memory only while they're on screen. */
    private fun syncImages(t: NativeTerminal, f: NativeTerminal.Frame, m: CellMetrics) {
        if (f.restoring) return
        if (f.imageChanges != imagesSeen) {
            imagesSeen = f.imageChanges
            placements = t.placements(m.cellW, m.cellH)
            val wanted = placements.mapTo(HashSet()) { it.id to it.generation }
            pictures.keys.retainAll(wanted)
            for (key in wanted) if (key !in pictures) t.image(key.first, key.second)?.let { pictures[key] = it }
        }
        if (f.nextImageFrame > 0) {
            removeCallbacks(imageTick)
            postDelayed(imageTick, f.nextImageFrame.toLong())
        }
    }

    private fun drawImages(c: Canvas, m: CellMetrics, layer: Int) {
        for (p in placements) {
            if (p.layer != layer) continue
            val b = pictures[p.id to p.generation] ?: continue
            val x = p.col * m.cellW + p.dx
            val y = p.row * m.cellH + p.dy + slide
            source.set(p.left, p.top, p.right, p.bottom)
            rect.set(x, y, x + p.width, y + p.height)
            c.drawBitmap(b, source, rect, picturePaint)
        }
    }

    // ---- Cursor ----

    private var moved = false
    private var gliding = false
    private var curX = -1f
    private var curY = -1f
    private var tailX = -1f
    private var tailY = -1f
    private var lastFrameTime = 0L
    private var blinkStart = SystemClock.uptimeMillis()
    private val blinkTick = Runnable { invalidate() }

    private fun drawCursor(c: Canvas, m: CellMetrics) {
        val f = frame
        if (!f.cursorVisible || f.cursorX < 0 || f.cursorY < 0) {
            curX = -1f
            gliding = false
            return
        }
        val tx = (f.cursorX * m.cellW).toFloat()
        val ty = f.cursorY * m.cellH + slide
        // The time of the frame, not of this call, which varies and would make the motion uneven on a fast screen.
        val now = drawingTime
        val dt = (now - lastFrameTime).coerceIn(0, 50).toFloat()
        lastFrameTime = now
        // The cursor glides when a program moves it. When the page moves, it goes along.
        if (!cursorMotion || curX < 0 || abs(ty - curY) > height || moved) {
            moved = false
            curX = tx; curY = ty; tailX = tx; tailY = ty
        }
        val moving = hypot(tx - curX, ty - curY) > 0.5f
        if (moving) blinkStart = now
        if (settings.cursorSmooth) {
            val k = 1 - exp(-dt / 28f)
            curX += (tx - curX) * k
            curY += (ty - curY) * k
        } else {
            curX = tx; curY = ty
        }
        if (hypot(tx - curX, ty - curY) <= 0.5f) {
            curX = tx; curY = ty
        }
        val tailK = 1 - exp(-dt / 90f)
        tailX += (curX - tailX) * tailK
        tailY += (curY - tailY) * tailK
        val trailing = hypot(curX - tailX, curY - tailY) > 1f
        if (settings.cursorTrail != CursorTrail.Off && trailing) drawTrail(c, m, f.cursorColor)
        gliding = moving || settings.cursorTrail != CursorTrail.Off && trailing
        if (gliding) postInvalidateOnAnimation()

        val blink = settings.cursorBlink
        val focused = isFocused && hasWindowFocus()
        // Programs choose whether it blinks, such as Neovim, which keeps it still outside of insert mode. A shell that
        // never chose looks the same as one that asked for a steady block, so there the setting decides.
        val may = f.cursorBlinking || !f.altScreen && f.cursorStyle == 1
        // After a while without typing it stays on, so that a terminal left open lets the screen and the phone rest.
        if (cursorMotion && focused && may && blink != BlinkPref.Off && !moving && now - blinkStart < BLINK_FOR) {
            val phase = (now - blinkStart) / blink.periodMs
            removeCallbacks(blinkTick)
            postDelayed(blinkTick, blink.periodMs - (now - blinkStart) % blink.periodMs)
            if (phase % 2 == 1L) return
        }
        val style = when {
            settings.cursorForce || f.cursorStyle == 1 -> when (settings.cursor) {
                CursorPref.Block -> 1
                CursorPref.Bar -> 0
                CursorPref.Underline -> 2
            }
            else -> f.cursorStyle
        }
        val wide = f.cells.get(f.index(f.cursorX, f.cursorY) + 3) and NativeTerminal.WIDE != 0
        val w = m.cellW * if (wide) 2 else 1
        val h = m.cellH.toFloat()
        val th = max(1f, settings.cursorThickness * density)
        val r = if (settings.cursorRounded) min(w, m.cellH) * 0.25f else 0f
        fill.color = f.cursorColor
        fill.style = Paint.Style.FILL
        when {
            style == 0 -> rect.set(curX, curY, curX + th, curY + h)
            style == 2 -> rect.set(curX, curY + h - th, curX + w, curY + h)
            !focused || style == 3 -> {
                rect.set(curX + th / 2, curY + th / 2, curX + w - th / 2, curY + h - th / 2)
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = th
                c.drawRoundRect(rect, r, r, fill)
                fill.style = Paint.Style.FILL
                return
            }
            else -> rect.set(curX, curY, curX + w, curY + h)
        }
        c.drawRoundRect(rect, r, r, fill)
        // Redraw the letter under a block cursor so that it stays readable.
        if (style == 1 && !moving) {
            val i = f.index(f.cursorX, f.cursorY)
            val cp = f.cells.get(i)
            val flags = f.cells.get(i + 3)
            val s = when {
                flags and NativeTerminal.GRAPHEME != 0 -> term?.grapheme(cp).orEmpty()
                cp > 0x20 -> String(Character.toChars(cp))
                else -> return
            }
            val p = m.paint(flags)
            // The theme's own, unless a program changed the cursor's color or it can't be read.
            p.color = theme.cursorText?.takeIf { f.cursorColor == theme.cursor && contrast(it, f.cursorColor) >= 2 }
                ?: if (contrast(Color.BLACK, f.cursorColor) > contrast(Color.WHITE, f.cursorColor)) Color.BLACK else Color.WHITE
            c.drawText(s, curX, curY + m.baseline, p)
        }
    }

    private fun faded(color: Int, alpha: Int) = color and 0xFFFFFF or (alpha shl 24)

    /** What the cursor leaves behind as it moves, from the cursor to where it came from. */
    private fun drawTrail(c: Canvas, m: CellMetrics, color: Int) {
        val kind = settings.cursorTrail
        val w = m.cellW.toFloat()
        val h = m.cellH.toFloat()
        val dx = curX - tailX
        val dy = curY - tailY
        val len = hypot(dx, dy)
        val nx = -dy / len
        val ny = dx / len
        val half = (abs(nx) * w + abs(ny) * h) / 2
        val hx = curX + w / 2
        val hy = curY + h / 2
        val ex = tailX + w / 2
        val ey = tailY + h / 2
        // The width at the far end, as a share of the cursor's.
        val thin = when (kind) {
            CursorTrail.Warp, CursorTrail.Gradient -> 0.85f
            CursorTrail.Comet -> 0.1f
            CursorTrail.Sweep, CursorTrail.BlazeTapered -> 0.02f
            else -> 0.45f
        }
        val stops = when (kind) {
            CursorTrail.Blaze, CursorTrail.BlazeTapered, CursorTrail.BlazeNoTrail -> intArrayOf(faded(color, 0xB0), 0x90FF8A3D.toInt(), 0x00FF3D2E)
            CursorTrail.Rainbow -> intArrayOf(0xC0FF5E5E.toInt(), 0xB0FFC24B.toInt(), 0xA05FE08A.toInt(), 0x8052B6FF.toInt(), 0x60B07CFF, 0x00B07CFF)
            CursorTrail.Gradient -> intArrayOf(faded(color, 0xC0), faded(theme.ansi[5], 0x90), faded(theme.ansi[6], 0x50), faded(theme.ansi[6], 0))
            CursorTrail.Frozen -> intArrayOf(0xC0E8FBFF.toInt(), 0x908FD8FF.toInt(), 0x003F8FE0)
            CursorTrail.Sweep -> intArrayOf(faded(color, 0x90), faded(color, 0x30), faded(color, 0))
            else -> intArrayOf(faded(color, 0xB0), faded(color, 0x50), faded(color, 0))
        }
        val bright = kind == CursorTrail.Blaze || kind == CursorTrail.BlazeTapered || kind == CursorTrail.BlazeNoTrail || kind == CursorTrail.Frozen
        // A shader is drawn through the paint's own alpha.
        fill.color = Color.BLACK
        fill.style = Paint.Style.FILL
        if (bright) fill.blendMode = BlendMode.PLUS
        if (kind != CursorTrail.BlazeNoTrail) {
            path.rewind()
            path.moveTo(hx + nx * half, hy + ny * half)
            path.lineTo(ex + nx * half * thin, ey + ny * half * thin)
            path.lineTo(ex - nx * half * thin, ey - ny * half * thin)
            path.lineTo(hx - nx * half, hy - ny * half)
            path.close()
            fill.shader = LinearGradient(hx, hy, ex, ey, stops, null, Shader.TileMode.CLAMP)
            c.drawPath(path, fill)
        }
        // A glow all the way around, which fades out as the cursor comes to rest.
        if (kind == CursorTrail.Comet || kind == CursorTrail.BlazeNoTrail || kind == CursorTrail.Frozen) {
            val strength = (len / (h * 2)).coerceIn(0f, 1f)
            val glow = if (kind == CursorTrail.Comet) color else stops[1]
            fill.shader = RadialGradient(hx, hy, h * 1.1f, faded(glow, (0x70 * strength).toInt()), faded(glow, 0), Shader.TileMode.CLAMP)
            c.drawCircle(hx, hy, h * 1.1f, fill)
        }
        fill.shader = null
        fill.blendMode = null
    }

    private fun drawCompose(c: Canvas, m: CellMetrics) {
        if (compose.isEmpty() || frame.cursorX < 0 || hidden || frame.passwordInput) return
        val p = m.paint(0)
        val w = p.measureText(compose)
        val x = min(frame.cursorX * m.cellW.toFloat(), max(0f, frame.cols * m.cellW - w))
        val y = frame.cursorY * m.cellH + slide
        fill.color = blend(frame.background, frame.foreground, 0.18)
        c.drawRect(x, y, x + w, y + m.cellH, fill)
        p.color = frame.foreground
        c.drawText(compose, x, y + m.baseline, p)
        fill.color = frame.cursorColor
        c.drawRect(x, y + m.cellH - m.stroke * 2, x + w, y + m.cellH, fill)
    }

    private var barUntil = 0L
    private val fadeBar = Runnable { invalidate() }
    private var grab = -1f
    private val barText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private fun showBar() {
        barUntil = SystemClock.uptimeMillis() + 900
        removeCallbacks(fadeBar)
        postDelayed(fadeBar, 900)
    }

    private fun barAlpha(): Float {
        if (grab >= 0) return 1f
        val left = barUntil - SystemClock.uptimeMillis()
        return if (left > 0) 1f else if (cursorMotion) (1f + left / 250f).coerceAtLeast(0f) else 0f
    }

    /** Puts the scroll bar's thumb in [rect]. False when there's no history to scroll. */
    private fun thumb(): Boolean {
        val f = frame
        if (preview != null || f.altScreen || f.scrollTotal <= f.scrollLen || f.scrollTotal == 0) return false
        val size = max(36 * density, height.toFloat() * f.scrollLen / f.scrollTotal).coerceAtMost(height.toFloat())
        val y = (height - size) * f.scrollOffset / max(1, f.scrollTotal - f.scrollLen)
        val wide = if (grab >= 0) 6f else 3f
        rect.set(width - (wide + 2.5f) * density, y, width - 2.5f * density, y + size)
        return true
    }

    private fun drawScrollbar(c: Canvas) {
        val alpha = barAlpha()
        if (alpha <= 0f || !thumb()) return
        fill.color = frame.foreground
        fill.alpha = ((if (grab >= 0) 170 else 100) * alpha).toInt()
        c.drawRoundRect(rect, 3 * density, 3 * density, fill)
        fill.alpha = 255
        if (grab >= 0) drawHistoryPosition(c)
        if (grab < 0 && SystemClock.uptimeMillis() >= barUntil) postInvalidateOnAnimation()
    }

    /** An exact position for long histories, clear of the thumb. Only needed during a drag. */
    private fun drawHistoryPosition(c: Canvas) {
        val f = frame
        val label = when {
            f.atBottom -> "Latest"
            f.scrollOffset == 0 -> "Oldest"
            else -> "${f.scrollOffset + 1} / ${f.scrollTotal}"
        }
        val radius = barText.textSize * 0.7f + 6f * density
        val right = width - 46f * density
        val left = right - barText.measureText(label) - 24f * density
        if (left < 4f * density || height < 2 * radius) return
        val y = rect.centerY().coerceIn(radius, height - radius)
        fill.color = frame.foreground
        barText.color = frame.background
        c.drawRoundRect(left, y - radius, right, y + radius, radius, radius, fill)
        c.drawText(label, (left + right) / 2, y - (barText.ascent() + barText.descent()) / 2, barText)
    }

    private fun dragBar(y: Float) {
        val f = frame
        if (!thumb()) return
        val room = height - rect.height()
        if (room <= 0) return
        shift = 0f
        moved = true
        term?.scrollToRow(((y - grab) / room * (f.scrollTotal - f.scrollLen)).toInt().coerceIn(0, max(0, f.scrollTotal - f.scrollLen)))
        refresh()
    }

    // ---- Overscroll ----

    private val edgeTop = EdgeEffect(context)
    private val edgeEnd = EdgeEffect(context)

    private fun drawEdges(c: Canvas) {
        var more = false
        if (!edgeTop.isFinished) {
            edgeTop.setSize(width, height)
            more = edgeTop.draw(c)
        }
        if (!edgeEnd.isFinished) {
            edgeEnd.setSize(width, height)
            c.save()
            c.rotate(180f, width / 2f, height / 2f)
            more = edgeEnd.draw(c) or more
            c.restore()
        }
        if (more) postInvalidateOnAnimation()
    }

    // ---- Selection ----

    private val bounds = IntArray(4)
    private var actionMode: ActionMode? = null
    private var dragHandle = -1

    private fun drawHandles(c: Canvas, m: CellMetrics) {
        if (term?.selectionBounds(bounds) != true) return
        handlePaint.color = theme.cursor
        val r = 9 * density / scale
        if (bounds[1] in 0 until frame.rows) {
            val x = bounds[0] * m.cellW.toFloat()
            val y = bounds[1] * m.cellH + slide
            c.drawRect(x - density, y, x + density, y + m.cellH, handlePaint)
            c.drawCircle(x, y - r * 0.4f, r * 0.7f, handlePaint)
        }
        if (bounds[3] in 0 until frame.rows) {
            val x = (bounds[2] + 1) * m.cellW.toFloat()
            val y = bounds[3] * m.cellH + slide
            c.drawRect(x - density, y, x + density, y + m.cellH, handlePaint)
            c.drawCircle(x, y + m.cellH + r * 0.4f, r * 0.7f, handlePaint)
        }
    }

    private fun handleAt(px: Float, py: Float): Int {
        val m = metrics ?: return -1
        if (!frame.hasSelection || term?.selectionBounds(bounds) != true) return -1
        val reach = 26 * density
        fun near(x: Float, y: Float) = hypot(px - (pad + x * scale), py - gridTop - y * scale) < reach
        if (near((bounds[2] + 1f) * m.cellW, (bounds[3] + 1f) * m.cellH + slide)) return 1
        if (near(bounds[0].toFloat() * m.cellW, bounds[1].toFloat() * m.cellH + slide)) return 0
        return -1
    }

    fun selectAll() {
        term?.selectAll()
        refresh()
        startSelectionMode()
    }

    val hasSelection get() = frame.hasSelection
    fun session(): TerminalSession? = session

    fun copySelection(): Boolean {
        val s = term?.selectionText().orEmpty()
        if (s.isEmpty()) return false
        copyText(s)
        finishSelection()
        return true
    }

    private fun copyText(s: String) = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Rexile", s))

    fun pasteClipboard() {
        commitTyping()
        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip ?: return
        // A copied picture or file has an address here that means nothing on the server, so the file itself goes there.
        val files = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it) }.filter { it.text == null }.mapNotNull { it.uri }
            .filter { it.scheme == "content" && context.contentResolver.getType(it)?.startsWith("text/") != true }
        if (files.isNotEmpty()) {
            jumpToEnd()
            host?.onPasteFiles(files) {}
            return
        }
        val s = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).coerceToText(context)?.toString() }.joinToString("\n")
        if (s.isNotEmpty()) {
            jumpToEnd()
            session?.paste(s)
        }
    }

    private fun finishSelection() {
        actionMode?.finish()
        actionMode = null
        term?.clearSelection()
        refresh()
    }

    private fun refresh() {
        changed = true
        invalidate()
    }

    private fun startSelectionMode() {
        if (actionMode != null) {
            actionMode?.invalidate()
            return
        }
        actionMode = startActionMode(
            object : ActionMode.Callback2() {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = true

                override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                    menu.clear()
                    val text = term?.selectionText().orEmpty().trim()
                    if (text.isNotEmpty() || menuAt == null) menu.add(0, 1, 0, "Copy")
                    if (session != null) menu.add(0, 2, 1, "Paste")
                    if (Links.isUrl(text)) menu.add(0, 4, 2, "Open")
                    if (Links.isPath(text)) menu.add(0, 5, 2, "Download")
                    if (text.isNotEmpty() && text.length <= 512 && '\n' !in text && '\r' !in text) menu.add(0, 6, 3, "Find")
                    if (text.isNotEmpty() && text.length <= 32_768 && host?.canCompose == true) menu.add(0, 7, 4, "Compose")
                    menu.add(0, 3, 5, "Select all")
                    return true
                }

                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    val selected = term?.selectionText().orEmpty()
                    val text = selected.trim()
                    when (item.itemId) {
                        1 -> copySelection()
                        2 -> {
                            pasteClipboard()
                            finishSelection()
                        }
                        3 -> {
                            term?.selectAll()
                            refresh()
                            mode.invalidate()
                        }
                        4 -> {
                            finishSelection()
                            host?.onOpenLink(text)
                        }
                        5 -> {
                            finishSelection()
                            host?.onDownload(text)
                        }
                        6 -> {
                            finishSelection()
                            host?.onFind(text)
                        }
                        7 -> {
                            finishSelection()
                            if (host?.canCompose == true) host?.onCompose(selected)
                        }
                    }
                    return true
                }

                override fun onDestroyActionMode(mode: ActionMode) {
                    actionMode = null
                    menuAt = null
                    if (dragHandle < 0 && !stretching) {
                        term?.clearSelection()
                        refresh()
                    }
                }

                override fun onGetContentRect(mode: ActionMode, view: View, out: Rect) {
                    val m = metrics ?: return
                    if (term?.selectionBounds(bounds) != true) {
                        menuAt?.let { (x, y) -> out.set(x.toInt(), y.toInt(), x.toInt() + 1, y.toInt() + 1) }
                        return
                    }
                    val above = (gridTop + bounds[1].coerceIn(0, frame.rows) * m.cellH * scale).toInt()
                    val below = (gridTop + (bounds[3] + 1).coerceIn(0, frame.rows) * m.cellH * scale).toInt()
                    val oneLine = bounds[1] == bounds[3]
                    out.set(
                        if (oneLine) (pad + bounds[0] * m.cellW * scale).toInt() else 0, above,
                        if (oneLine) (pad + (bounds[2] + 1) * m.cellW * scale).toInt() else width, below + (14 * density).toInt(),
                    )
                }
            },
            ActionMode.TYPE_FLOATING,
        )
    }

    // ---- Search ----

    private val searchUpdates = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    @Volatile private var searching = false

    suspend fun awaitSearchUpdate() = searchUpdates.receive()

    /** Looks for [text] in the history. Call [findMore] until it returns false to get through all of it. */
    fun find(text: String) {
        searching = text.isNotEmpty()
        term?.find(text)
        refresh()
    }

    fun findMore(out: IntArray): Boolean = (term?.findMore(out) ?: false).also { refresh() }

    fun findStep(older: Boolean) {
        page {
            it.findStep(older)
            // What the engine has on screen can still be out of view here.
            if (steady) bringRow(it.findRow(), toTop = false)
        }
        // A hardware shortcut or Rex action can move the selection without going through the search field.
        if (searching) searchUpdates.trySend(Unit)
    }

    // ---- Touch ----

    private val scroller = OverScroller(context)
    private var flingY = 0
    private var dragging = false
    private var wheelRest = 0f
    private var swiping = false
    private var stopped = false
    private var pending = 0f
    private var pullX = 0.5f

    private fun cell(px: Float, py: Float): Pair<Int, Int> {
        val m = metrics!!
        return ((px - pad) / scale / m.cellW).toInt().coerceIn(0, max(0, frame.cols - 1)) to
            floor(((py - gridTop) / scale - slide) / m.cellH).toInt().coerceIn(0, max(0, frame.rows - 1))
    }

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                // A touch that stops a fling does only that.
                stopped = !scroller.isFinished
                scroller.forceFinished(true)
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (session == null || stopped) return true
                if (frame.hasSelection) {
                    finishSelection()
                    return true
                }
                val (x, y) = cell(e.x, e.y)
                if (openLinkAt(x, y)) return true
                if (frame.mouseTracking) {
                    mouse(0, 1, e.x, e.y)
                    mouse(1, 1, e.x, e.y)
                }
                requestFocus()
                if (!settings.manualKeyboard) showKeyboard()
                performClick()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (session == null || scaling || stopped || dragging || swiping) return
                val (x, y) = cell(e.x, e.y)
                if (term?.selectWord(x, y) == true) {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    refresh()
                    dragHandle = 1
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (session == null || frame.mouseTracking || stopped || !scroller.isFinished) return false
                val (x, y) = cell(e.x, e.y)
                term?.selectLine(x, y)
                refresh()
                startSelectionMode()
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (session == null || scaling || dragHandle >= 0) return true
                if (!dragging && !swiping) {
                    val tx = abs(e2.x - (e1?.x ?: e2.x))
                    val ty = abs(e2.y - (e1?.y ?: e2.y))
                    if (tx > ty * 1.3f) swiping = true
                    else {
                        if (frame.hasSelection) finishSelection()
                        dragging = true
                        // From here on the finger scrolls, however far it strays sideways.
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                if (dragging) scrollBy(-dy, e2.x, e2.y)
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (session == null || scaling || dragHandle >= 0 || swiping) return true
                flingY = 0
                val speed = if (frame.altScreen || frame.mouseTracking) vy * 0.6f else vy
                scroller.fling(0, 0, 0, speed.toInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
                postInvalidateOnAnimation()
                return true
            }
        },
    )

    private var scaling = false
    private var pinch = 1f
    private val scaler = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                scaling = true
                pinch = 1f
                return true
            }

            override fun onScale(d: ScaleGestureDetector): Boolean {
                pinch *= d.scaleFactor
                if (settings.pinch == PinchPref.TextSize && session != null) {
                    zoom = pinched() / settings.fontSize
                    zoomY = d.focusY
                    host?.onZoom(pinched(), done = false)
                    invalidate()
                }
                return true
            }

            override fun onScaleEnd(d: ScaleGestureDetector) {
                if (settings.pinch == PinchPref.Overview) {
                    if (pinch < 0.8f) host?.onPinchIn()
                } else if (session != null) {
                    zoom = 1f
                    host?.onZoom(pinched(), done = true)
                    invalidate()
                }
            }

            /** The text size the fingers ask for, in half points. */
            private fun pinched() = (round(settings.fontSize * pinch * 2) / 2).coerceIn(6f, 28f)
        },
    ).apply { isQuickScaleEnabled = false }

    private fun openLinkAt(x: Int, y: Int): Boolean {
        val named = term?.hyperlink(x, y)
        val shown = Links.at(frame, x, y)
        val link = named ?: shown ?: return false
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        host?.onOpenLink(link, if (named != null) shown else null)
        return true
    }

    // ---- Mouse ----

    /** Where a right click asked for the menu, when nothing is selected. */
    private var menuAt: Pair<Float, Float>? = null
    private var pressed = 0
    private var anchor: Pair<Int, Int>? = null
    private var stretching = false
    private var clicks = 0
    private var lastPress = 0L
    private var lastCell = -1 to -1
    private var hovered = -1 to -1

    /** A mouse selects text by dragging, as on a desktop, unless the program wants the mouse. Shift takes it back from the program. */
    private fun onMouse(e: MotionEvent): Boolean {
        if (session == null) return true
        val shift = e.metaState and KeyEvent.META_SHIFT_ON != 0
        val at = cell(e.x, e.y)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val moving = !scroller.isFinished
                scroller.forceFinished(true)
                requestFocus()
                val button = if (e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) 2 else if (e.buttonState and MotionEvent.BUTTON_TERTIARY != 0) 3 else 1
                if (frame.mouseTracking && !shift) {
                    pressed = button
                    mouse(0, button, e.x, e.y)
                    return true
                }
                pressed = 0
                anchor = null
                if (button == 2) {
                    menuAt = e.x to e.y
                    startSelectionMode()
                    return true
                }
                if (button != 1 || moving) return true
                clicks = if (e.eventTime - lastPress < 400 && at == lastCell) clicks % 3 + 1 else 1
                lastPress = e.eventTime
                lastCell = at
                when {
                    shift && frame.hasSelection -> {
                        stretching = true
                        term?.stretchSelection(at.first, at.second)
                    }
                    clicks == 2 -> term?.selectWord(at.first, at.second)
                    clicks == 3 -> term?.selectLine(at.first, at.second)
                    else -> anchor = at
                }
                refresh()
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressed != 0) {
                    mouse(2, pressed, e.x, e.y)
                    return true
                }
                val from = anchor
                if (from != null && !stretching && at != from) {
                    stretching = true
                    actionMode?.finish()
                    term?.startSelection(from.first, from.second, rectangle = e.metaState and KeyEvent.META_ALT_ON != 0)
                }
                if (stretching) {
                    term?.stretchSelection(at.first, at.second)
                    followEdge(e.x, e.y)
                    refresh()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(edgeScroll)
                if (pressed != 0) {
                    mouse(1, pressed, e.x, e.y)
                    pressed = 0
                    return true
                }
                val still = anchor != null && !stretching
                anchor = null
                if (still) {
                    if (frame.hasSelection || actionMode != null) finishSelection()
                    else if (!openLinkAt(at.first, at.second) && !settings.manualKeyboard && resources.configuration.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_NO) showKeyboard()
                    performClick()
                } else if (stretching || clicks > 1) {
                    if (term?.selectionText().isNullOrEmpty()) finishSelection() else startSelectionMode()
                }
                stretching = false
            }
        }
        return true
    }

    override fun onHoverEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_HOVER_MOVE && session != null && metrics != null && frame.mouseTracking) {
            val at = cell(e.x, e.y)
            // The engine knows whether the program asked for motion without a button.
            if (at != hovered) {
                hovered = at
                mouse(2, 0, e.x, e.y)
            }
            return true
        }
        return super.onHoverEvent(e)
    }

    private var edgeX = 0f
    private var edgeY = 0f

    /** While a selection is held at the top or the bottom, brings in more text, faster the further out it's held. */
    private val edgeScroll = object : Runnable {
        override fun run() {
            val m = metrics ?: return
            if (dragHandle < 0 && !stretching) return
            val zone = 28 * density
            val out = if (edgeY < zone) zone - edgeY else if (edgeY > height - zone) height - zone - edgeY else return
            scrollBy(out.coerceIn(-zone * 3, zone * 3) / zone * m.cellH * 0.6f * scale, edgeX, edgeY)
            val (x, y) = cell(edgeX, edgeY.coerceIn(0f, height.toFloat()))
            if (stretching) term?.stretchSelection(x, y) else term?.dragSelection(dragHandle == 1, x, y)
            refresh()
            postDelayed(this, 32)
        }
    }

    private fun followEdge(x: Float, y: Float) {
        edgeX = x
        edgeY = y
        removeCallbacks(edgeScroll)
        if (y < 28 * density || y > height - 28 * density) post(edgeScroll)
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        endReflow()
        if (preview != null) return false
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE && metrics != null) return onMouse(e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            scaling = false
            dragging = false
            swiping = false
            if (e.x > width - 30 * density && barAlpha() > 0.2f && thumb() && e.y in rect.top - 20 * density..rect.bottom + 20 * density) {
                // The hit area extends beyond both ends. A press just above it must still grab the bar.
                grab = (e.y - rect.top).coerceIn(0f, rect.height())
                pending = 0f
                scroller.forceFinished(true)
                parent?.requestDisallowInterceptTouchEvent(true)
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                invalidate()
                return true
            }
            dragHandle = handleAt(e.x, e.y)
            if (dragHandle >= 0) {
                actionMode?.hide(ActionMode.DEFAULT_HIDE_DURATION.toLong())
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        if (grab >= 0) {
            if (e.actionMasked == MotionEvent.ACTION_MOVE) dragBar(e.y)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                grab = -1f
                showBar()
                invalidate()
            }
            return true
        }
        if (dragHandle >= 0) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val lift = if (e.eventTime - e.downTime > 0 && actionMode != null) metrics!!.cellH * scale else 0f
                    val (x, y) = cell(e.x, e.y - lift)
                    term?.dragSelection(dragHandle == 1, x, y)
                    followEdge(e.x, e.y)
                    refresh()
                    magnifier.show(e.x, gridTop + (y + 0.5f) * metrics!!.cellH * scale)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragHandle = -1
                    removeCallbacks(edgeScroll)
                    magnifier.dismiss()
                    startSelectionMode()
                    // Lets the detector see the end of a long press.
                    gestures.onTouchEvent(e)
                }
            }
            return true
        }
        scaler.onTouchEvent(e)
        gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            dragging = false
            edgeTop.onRelease()
            edgeEnd.onRelease()
            settle()
            invalidate()
        }
        return true
    }

    private val magnifier by lazy(LazyThreadSafetyMode.NONE) {
        Magnifier.Builder(this).setSize((132 * density).toInt(), (52 * density).toInt()).setInitialZoom(1.35f).setCornerRadius(26 * density).build()
    }

    override fun performClick(): Boolean = super.performClick()

    override fun computeScroll() {
        val busy = scroller.computeScrollOffset()
        if (Build.VERSION.SDK_INT >= 35) requestedFrameRate = when {
            busy || dragging || grab >= 0 || gliding -> REQUESTED_FRAME_RATE_CATEGORY_HIGH
            constrained -> 30f
            else -> REQUESTED_FRAME_RATE_CATEGORY_NORMAL
        }
        if (!busy) return
        val dy = scroller.currY - flingY
        flingY = scroller.currY
        scrollBy(dy.toFloat(), width / 2f, height / 2f)
        if (scroller.isFinished) settle()
        postInvalidateOnAnimation()
    }

    /** Moves the picture by [dy] pixels, where down is toward older output. History moves with the next frame. */
    private fun scrollBy(dy: Float, px: Float, py: Float) {
        val m = metrics ?: return
        if (term == null || dy == 0f) return
        if (frame.mouseTracking || frame.altScreen) {
            // The rows that don't fit have no other way into view, so they come before the program's own scrolling.
            val rest = if (steady) kept.pan(dy) else dy
            if (rest != dy) invalidate()
            wheelRest += rest / scale
            val steps = (wheelRest / m.cellH).toInt().coerceIn(-40, 40)
            if (steps == 0) return
            wheelRest -= steps * m.cellH
            if (frame.mouseTracking) {
                // One message for the lot, so a fast flick doesn't flood the connection.
                val one = mouseBytes(0, if (steps > 0) 4 else 5, px, py) ?: return
                session?.write(ByteArray(one.size * abs(steps)) { one[it % one.size] })
            } else if (frame.altScroll) {
                repeat(abs(steps)) { session?.key(KeyInput(if (steps > 0) "arrow_up" else "arrow_down")) }
            }
            return
        }
        var d = dy
        // An edge that's stretched gives way before the text moves.
        if (d < 0 && EdgeEffectCompat.getDistance(edgeTop) > 0f) d -= EdgeEffectCompat.onPullDistance(edgeTop, d / height, pullX) * height
        if (d > 0 && EdgeEffectCompat.getDistance(edgeEnd) > 0f) d += EdgeEffectCompat.onPullDistance(edgeEnd, -d / height, 1 - pullX) * height
        pullX = (px / max(1, width)).coerceIn(0f, 1f)
        pending += d / scale
        showBar()
        postInvalidateOnAnimation()
    }

    /** Applies the scrolling since the last frame. Returns the lines asked for, or null if nothing moved. */
    private fun takeScroll(t: NativeTerminal, m: CellMetrics): Int? {
        if (pending == 0f) return null
        shift += pending
        pending = 0f
        val lines = -floor(shift / m.cellH).toInt()
        shift += lines * m.cellH
        if (lines != 0) {
            t.scroll(lines)
            changed = true
        }
        moved = true
        return lines
    }

    /** Nothing lies past either end, so what's left of a scroll there stretches the edge instead. */
    private fun limitScroll(m: CellMetrics, asked: Int, went: Int) {
        val over = when {
            frame.overscanAbove == 0 && (shift > 0 || asked < went) -> {
                // Under the composer the first rows start above the view. The oldest ones can still come down into it.
                val all = shift + (went - asked) * m.cellH
                val hidden = hiddenAbove(m)
                if (all <= hidden) {
                    shift = all
                    return
                }
                all - hidden
            }
            asked > went && frame.atBottom -> shift + (went - asked) * m.cellH
            else -> return
        }
        shift = if (over > 0) hiddenAbove(m) else 0f
        if (over == 0f) return
        val edge = if (over > 0) edgeTop else edgeEnd
        if (dragging) {
            EdgeEffectCompat.onPullDistance(edge, abs(over) / height, if (over > 0) pullX else 1 - pullX)
        } else if (!scroller.isFinished) {
            edge.onAbsorb(min(6_000, scroller.currVelocity.toInt()))
            scroller.forceFinished(true)
        }
        postInvalidateOnAnimation()
    }

    /** At the end, lines up the last row, which a finger can leave halfway. */
    private fun settle() {
        if (shift != 0f && scroller.isFinished && !dragging && frame.atBottom) {
            flingY = 0
            scroller.startScroll(0, 0, 0, -shift.toInt() - 1, 160)
            postInvalidateOnAnimation()
        }
    }

    fun jumpToEnd() {
        shift = 0f
        pending = 0f
        moved = true
        scroller.forceFinished(true)
        term?.scrollToBottom()
        refresh()
    }

    fun jumpToStart() = page {
        it.scrollToTop()
        if (steady) bringRow(0, toTop = true)
    }
    fun scrollLines(lines: Int) = page { it.scroll(lines) }
    fun scrollPages(pages: Float) = page { it.scroll((pages * rowsInView()).toInt()) }

    private fun rowsInView(): Int {
        val m = metrics?.takeIf { steady } ?: return frame.rows
        return (height / (m.cellH * scale)).toInt().coerceIn(1, max(1, frame.rows))
    }

    /** Scrolls to an earlier or later shell prompt. */
    fun scrollPrompts(by: Int) = page { t ->
        val m = metrics
        if (!steady || m == null || kept.hidden <= 0f || abs(by) != 1) {
            t.scrollPrompts(by)
            return@page
        }
        // The engine counts from the top of the grid, which is out of view.
        val top = ceil(kept.hidden / (m.cellH * scale)).toInt()
        val near = t.promptRow(top + by, by)
        if (near >= 0) bringRow(near, toTop = true)
        else {
            if (by > 0) t.scroll(top)
            t.scrollPrompts(by)
            if (t.promptRow(0, -1) == 0) bringRow(0, toTop = true)
        }
    }

    private fun bringRow(row: Int, toTop: Boolean) {
        if (row < 0) return
        bring = row
        bringToTop = toTop
    }

    private inline fun page(f: (NativeTerminal) -> Unit) {
        val t = term ?: return
        scroller.forceFinished(true)
        shift = 0f
        pending = 0f
        moved = true
        f(t)
        showBar()
        refresh()
    }

    private fun mouseBytes(action: Int, button: Int, px: Float, py: Float): ByteArray? {
        val m = metrics ?: return null
        val f = frame
        return term?.encodeMouse(action, button, (px - pad) / scale, (py - gridTop) / scale, m.cellW, m.cellH, f.cols * m.cellW, f.rows * m.cellH)
    }

    private fun mouse(action: Int, button: Int, px: Float, py: Float) {
        mouseBytes(action, button, px, py)?.let { session?.write(it) }
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_SCROLL && e.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            val m = metrics ?: return false
            scrollBy(e.getAxisValue(MotionEvent.AXIS_VSCROLL) * m.cellH * 3 * scale, e.x, e.y)
            return true
        }
        return super.onGenericMotionEvent(e)
    }

    // ---- Keyboard ----

    fun showKeyboard() {
        requestFocus()
        post { inputMethods.showSoftInput(this, 0) }
    }

    fun hideKeyboard() {
        inputMethods.hideSoftInputFromWindow(windowToken, 0)
    }

    /** Text an input method is still working on, such as pinyin before a choice. */
    private var input: TerminalInput? = null
    private var compose = ""

    /**
     * Sends the word the keyboard is still holding, so that whatever comes next reaches the program after it.
     * The keyboard is told to start over, or it would send the word again.
     */
    fun commitTyping() {
        // Before the reset, which can make Android close the connection of a view that's going away.
        val word = compose
        val open = input?.reset() == true
        if (word.isEmpty()) {
            if (open) inputMethods.restartInput(this)
            return
        }
        setCompose("")
        typeText(word)
        inputMethods.restartInput(this)
    }

    fun send(k: KeyInput) = send(k, typed = false)

    /** Return on the key bar or Android's keyboard. Unlike an Enter that's part of a shortcut, it can start a line instead. */
    fun pressReturn() = send(KeyInput("enter"), typed = true)

    private fun send(k: KeyInput, typed: Boolean) {
        press(prepare(k) ?: return, typed)
    }

    /** Sends a key that must not wait for a connection. False if there's none to send it on. */
    internal fun sendNow(k: KeyInput): Boolean {
        val key = prepare(k) ?: return true
        jumpIfScrolled()
        return session?.keyNow(key) == true
    }

    /** [k] with what's latched on the bar, or null if a binding took it. */
    private fun prepare(k: KeyInput): KeyInput? {
        commitTyping()
        val (c, a, s) = mods.take()
        val key = if (c || a || s) k.copy(ctrl = k.ctrl || c, alt = k.alt || a, shift = k.shift || s) else k
        return key.takeUnless { host?.onKey(it) == true }
    }

    /**
     * Sends a key that doesn't come from a hardware keyboard, and folds the one on the screen if that sent a message.
     * Only a [typed] Return can start a line instead.
     */
    private fun press(k: KeyInput, typed: Boolean) {
        jumpIfScrolled()
        val s = session ?: return
        val line = if (typed && settings.returnStartsLine && k.key == "enter") EnterRole.lineKey(s.hub.state.value.blocks[s.blockId]) else null
        // Finding out reads the whole screen, so other keys don't.
        val sends = (settings.hideKeyboardAfterSend || line != null) && k.key == "enter" && enterRole(s, k) == EnterRole.Send
        if (sends && line != null) {
            s.key(line)
            return
        }
        // Typing that waits for the connection can still come back as a draft, and there's no reply to read yet.
        if (s.key(k) && sends) hideKeyboard()
    }

    private fun enterRole(s: TerminalSession, k: KeyInput) =
        EnterRole.of(k, s.hub.state.value.blocks[s.blockId], watcher.shown() ?: s.screen(), frame.altScreen)

    private fun typeText(text: String) {
        if (text.isEmpty()) return
        blinkStart = SystemClock.uptimeMillis()
        val (c, a, s) = mods.take()
        val split = Character.charCount(text.codePointAt(0))
        val head = text.take(split).let { if (s) it.uppercase() else it }
        // A single letter may continue a shortcut, such as the c of ctrl+b c.
        if ((c || a || text.length == 1) && host?.onKey(KeyInput.text(head, ctrl = c, alt = a)) == true) {
            if (text.length > split) session?.type(text.drop(split))
            return
        }
        jumpIfScrolled()
        if (c || a || s) {
            session?.key(KeyInput.text(head, ctrl = c, alt = a))
            if (text.length > split) session?.type(text.drop(split))
        } else {
            session?.type(text)
        }
    }

    private fun jumpIfScrolled() {
        if (kept.follow()) invalidate()
        if (!frame.atBottom || shift != 0f) jumpToEnd()
    }

    /** A shell that leaves lines to the terminal, as a script does and a prompt doesn't. Only known while Ctrl+C is guarded. */
    internal var lineReader: ProcessInfo? = null

    /** The program turned echo off to read a secret, as the server tells it. */
    var hidden = false
        set(v) {
            if (v == field) return
            field = v
            commitTyping()
            inputMethods.restartInput(this)
        }

    override fun onCheckIsTextEditor() = preview == null

    override fun onCreateInputConnection(out: EditorInfo): InputConnection? {
        if (preview != null) return null
        // Never a password field unless someone chose it, not even for a password: Gboard pins a row of numbers over the
        // letters on any of them. Asking it neither to suggest nor to learn keeps what's typed at a prompt out of its dictionary.
        val secret = hidden || frame.passwordInput
        val literal = settings.textInput == TextInput.Literal
        val text = InputType.TYPE_CLASS_TEXT
        out.inputType =
            // Without suggestions Gboard still turns two spaces into a full stop. In a password that shows it types what it's told.
            if (literal) text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            else if (secret || !settings.autocorrect) text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            else text or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        out.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE or
            if (secret || settings.incognito) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0
        // Pictures from the keyboard's clipboard or its own search.
        out.contentMimeTypes = arrayOf("image/*")
        out.initialSelStart = 0
        out.initialSelEnd = 0
        input?.retire()
        return object : TerminalInput(
            this, !secret && settings.autocorrect, ::typeText,
            { jumpIfScrolled(); session?.key(KeyInput(it)) },
            { word ->
                host?.onTyping()
                setCompose(word)
                if (mods.any || host?.inSequence == true) commitTyping()
            },
            { a, b, start, end -> inputMethods.updateSelection(this, a, b, start, end) },
            ::pressReturn, literal, compose,
        ) {
            override fun commitContent(content: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
                if (flags and INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0 && runCatching { content.requestPermission() }.isFailure) return false
                host?.onPasteFiles(listOf(content.contentUri)) { content.releasePermission() } ?: return false
                return true
            }

            override fun performEditorAction(actionCode: Int): Boolean {
                pressReturn()
                return true
            }

            override fun sendKeyEvent(e: KeyEvent): Boolean {
                if (e.keyCode == KeyEvent.KEYCODE_DEL && !mods.any && compose.isEmpty() && !editable.isNullOrEmpty()) {
                    if (e.action == KeyEvent.ACTION_DOWN) backspace()
                    return true
                }
                if (e.keyCode == KeyEvent.KEYCODE_DEL && e.action == KeyEvent.ACTION_DOWN) backspaced()
                if (e.action == KeyEvent.ACTION_DOWN) onKeyDown(e.keyCode, e) else onKeyUp(e.keyCode, e)
                return true
            }

            override fun performContextMenuAction(id: Int): Boolean {
                when (id) {
                    android.R.id.paste, android.R.id.pasteAsPlainText -> pasteClipboard()
                    android.R.id.copy -> copySelection()
                    android.R.id.selectAll -> selectAll()
                    else -> return false
                }
                return true
            }
        }.also { input = it }
    }

    private fun setCompose(s: String) {
        if (compose == s) return
        compose = s
        kept.follow()
        invalidate()
    }

    /** The hardware key that's held, and what it does each time it repeats. */
    private var repeating: Pair<Int, () -> Unit>? = null
    private val repeater = object : Runnable {
        override fun run() {
            val (_, again) = repeating ?: return
            again()
            postDelayed(this, settings.keyRepeatInterval.toLong())
        }
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (session == null) return super.onKeyDown(code, e)
        // The app repeats keys on its own clock, so that the settings apply.
        if (e.repeatCount > 0) return true
        if (code == KeyEvent.KEYCODE_BACK) return super.onKeyDown(code, e)
        val hardware = e.device?.isVirtual == false
        val k = HardwareKeys.translate(code, e) ?: return super.onKeyDown(code, e)
        commitTyping()
        val (c, a, s) = mods.take()
        val sent = k.copy(ctrl = k.ctrl || c, alt = k.alt || a, shift = k.shift || s)
        removeCallbacks(repeater)
        repeating = null
        val held = sent.copy(action = "repeat")
        val again: (() -> Unit)?
        if (host?.onKey(sent) == true) {
            again = if (host?.repeats == true) ({ host?.onKey(held) }) else null
        } else {
            if (hardware) {
                jumpIfScrolled()
                session?.key(sent)
            } else press(sent, typed = true)
            val letter = !sent.ctrl && !sent.alt && !sent.meta && sent.text.singleOrNull()?.isLetter() == true
            again = if (letter && !settings.repeatLetters) null else ({ session?.key(held) })
        }
        if (hardware && settings.keyRepeat && again != null) {
            repeating = code to again
            postDelayed(repeater, settings.keyRepeatDelay.toLong())
        }
        return true
    }

    override fun onKeyUp(code: Int, e: KeyEvent): Boolean {
        if (repeating?.first == code) {
            removeCallbacks(repeater)
            repeating = null
        }
        return if (code == KeyEvent.KEYCODE_BACK || HardwareKeys.translate(code, e) == null) super.onKeyUp(code, e) else true
    }

    override fun onKeyMultiple(code: Int, count: Int, e: KeyEvent): Boolean {
        @Suppress("DEPRECATION")
        val chars = e.characters ?: return super.onKeyMultiple(code, count, e)
        typeText(chars)
        return true
    }

    override fun onFocusChanged(gain: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gain, direction, previous)
        removeCallbacks(repeater)
        repeating = null
        blinkStart = SystemClock.uptimeMillis()
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) refresh() else {
            stopTicks()
            // Native history is still available. Release the UI's second copy of large images.
            clearImages()
        }
    }

    private fun clearImages() {
        placements = emptyList()
        pictures.clear()
        imagesSeen = -1
    }

    private fun stopTicks() {
        removeCallbacks(repeater)
        repeating = null
        endReflow()
        removeCallbacks(blinkTick)
        removeCallbacks(edgeScroll)
        removeCallbacks(fadeBar)
        removeCallbacks(imageTick)
        removeCallbacks(historyTick)
    }

    override fun onDetachedFromWindow() {
        // Android only tells the keyboard's connection afterwards, when there's no session left for the word.
        commitTyping()
        super.onDetachedFromWindow()
        stopTicks()
        removeCallbacks(gridUpdate)
        clearImages()
        magnifier.dismiss()
        actionMode?.finish()
        session?.unwatch(watcher)
        input?.retire()
        session = null
        reader.reset()
        drawn.clear()
        shown.clear()
    }

    // ---- Screen readers ----

    private val reader = ScreenReader(this, object : ScreenReader.Screen {
        override val rows get() = if (painterFor === term) frame.rows else 0
        override val cursor get() = if (frame.cursorVisible) frame.cursorY else -1
        override val cols get() = frame.cols
        override val total get() = frame.scrollTotal - frame.rows + frame.used()
        override fun text(row: Int) = Links.lineText(frame, row, painterFor)
        override fun link(row: Int) = Links.first(frame, row)
        override fun place(row: Int, out: Rect) {
            val cell = (metrics?.cellH ?: 0) * scale
            val top = gridTop + slide * scale + row * cell
            out.set(0, top.toInt(), width, (top + cell).toInt())
        }
        override fun copy(text: String) = copyText(text)
        override fun open(row: Int, column: Int) { openLinkAt(column, row) }
        override val reads get() = settings.speakOutput
        // A full-screen program redraws what it likes, and a working agent goes on for minutes.
        override val speaks get() = !hidden && !frame.passwordInput && !frame.altScreen && !frame.restoring && frame.atBottom && isFocused && hasWindowFocus() &&
            session?.let { it.hub.state.value.blocks[it.blockId]?.working } != true
    })

    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider? = if (preview == null && session != null) reader else null

    override fun dispatchHoverEvent(e: MotionEvent) = preview == null && session != null && reader.hover(e) || super.dispatchHoverEvent(e)

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.contentDescription = "Terminal"
        // Its lines are items of their own.
        if (preview != null || session == null) return
        info.className = "android.widget.EditText"
        info.isClickable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "Show keyboard"))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(COPY_SCREEN, "Copy what’s on screen"))
        if (frame.hasSelection) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_COPY)
        if (!frame.altScreen && frame.scrollTotal > frame.scrollLen) {
            info.isScrollable = true
            // The names are for people, and the others for the gestures of a screen reader.
            if (frame.scrollOffset > 0) {
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(EARLIER, "Show earlier output"))
            }
            if (!frame.atBottom) {
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(LATER, "Show later output"))
            }
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (preview == null && session != null) when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> { showKeyboard(); return true }
            AccessibilityNodeInfo.ACTION_COPY -> return copySelection()
            COPY_SCREEN -> {
                copyText(Links.screenText(frame, painterFor))
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, EARLIER -> if (!frame.altScreen && frame.scrollOffset > 0) {
                reader.scrolls()
                scrollLines(-max(1, rowsInView() - 1))
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, LATER -> if (!frame.altScreen && !frame.atBottom) {
                reader.scrolls()
                scrollLines(max(1, rowsInView() - 1))
                return true
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    private companion object {
        val COPY_SCREEN = androidx.core.R.id.accessibility_custom_action_2
        val EARLIER = androidx.core.R.id.accessibility_custom_action_3
        val LATER = androidx.core.R.id.accessibility_custom_action_4

        // The engine's layers for images.
        const val BELOW_BACKGROUND = 0
        const val BELOW_TEXT = 1
        const val ABOVE_TEXT = 2

        /** How long the cursor goes on blinking after the last key. */
        const val BLINK_FOR = 20_000L

        /** How long after a key output is drawn without a pause. It covers a slow round trip. */
        const val ECHO_FOR = 1_000L
    }
}
