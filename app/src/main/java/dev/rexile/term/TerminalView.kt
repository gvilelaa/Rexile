package dev.rexile.term

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.SystemClock
import android.text.InputType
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
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import dev.rexile.core.GridSize
import dev.rexile.core.KeyInput
import dev.rexile.core.TerminalSession
import dev.rexile.data.BlinkPref
import dev.rexile.data.CursorPref
import dev.rexile.data.CursorTrail
import dev.rexile.data.Settings
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Modifier keys tapped on the key bar, which apply to the next key. */
class StickyMods {
    var ctrl = false
    var alt = false
    var shift = false
    var onChange: (() -> Unit)? = null

    fun take(): Triple<Boolean, Boolean, Boolean> {
        val t = Triple(ctrl, alt, shift)
        if (ctrl || alt || shift) {
            ctrl = false
            alt = false
            shift = false
            onChange?.invoke()
        }
        return t
    }
}

class TerminalView(context: Context) : View(context) {
    interface Host {
        fun onSwipe(direction: Int) {}
        fun onPinchIn() {}
        fun onOpenLink(uri: String) {}
        fun onDownload(path: String) {}
        fun onTapWhileScaled() {}
    }

    var host: Host? = null
    val mods = StickyMods()
    private var session: TerminalSession? = null
    private var preview: NativeTerminal? = null
    private val term: NativeTerminal? get() = preview ?: session?.terminal?.value
    private var settings = Settings()
    private var theme = Themes.builtIn[0]
    private var metrics: CellMetrics? = null
    private var painter: GridPainter? = null
    private var painterFor: NativeTerminal? = null
    private val frame = NativeTerminal.Frame()
    private val nodes = ArrayList<RenderNode>()
    private var nodeCols = 0
    private var nodeRows = 0
    @Volatile private var changed = true

    private val density = resources.displayMetrics.density
    private val pad = (6 * density).toInt()

    /** How far the picture is shifted down, in pixels, below one line. */
    private var shift = 0f
    private var scale = 1f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    var onBackground: ((Int) -> Unit)? = null
    private var lastBackground = 0

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        defaultFocusHighlightEnabled = false
    }

    // ---- Setup ----

    fun attach(s: TerminalSession?) {
        if (session === s) return
        session?.onChange(null)
        session = s
        shift = 0f
        compose = ""
        finishSelection()
        s?.onChange {
            changed = true
            postInvalidateOnAnimation()
        }
        painter = null
        changed = true
        updateGrid()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).restartInput(this)
        invalidate()
    }

    /** Shows a still terminal, scaled to fit. It takes no input. */
    fun showPreview(t: NativeTerminal?) {
        preview = t
        painter = null
        changed = true
        isFocusable = false
        invalidate()
    }

    fun configure(s: Settings, t: TermTheme, faces: TermTypefaces) {
        val rebuild = metrics == null || s.font != settings.font || s.fontSize != settings.fontSize || s.lineHeight != settings.lineHeight || metrics?.faces !== faces
        val imeChanged = s.autocorrect != settings.autocorrect
        settings = s
        if (rebuild) metrics = CellMetrics(faces, s.fontSize * resources.displayMetrics.scaledDensity, s.lineHeight)
        if (rebuild || t != theme) {
            theme = t
            painter = null
            term?.invalidate()
            updateGrid()
        }
        if (imeChanged) (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).restartInput(this)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        removeCallbacks(gridUpdate)
        // The keyboard slides in over many frames. Resizing once at the end avoids a storm of reflows.
        if (oldw == w && oldh != 0) postDelayed(gridUpdate, 90) else updateGrid()
    }

    private val gridUpdate = Runnable { updateGrid() }

    private fun updateGrid() {
        val m = metrics ?: return
        if (width == 0 || height == 0 || preview != null) return
        session?.setGrid(
            GridSize(max(2, (width - 2 * pad) / m.cellW), max(2, (height - pad) / m.cellH), m.cellW, m.cellH),
        )
    }

    // ---- Drawing ----

    override fun onDraw(canvas: Canvas) {
        // Compose doesn't clip its views, so a fill would paint over the header.
        canvas.clipRect(0, 0, width, height)
        val t = term
        val m = metrics
        if (t == null || m == null) {
            canvas.drawColor(theme.background)
            return
        }
        if (painter == null || painterFor !== t) {
            painter = GridPainter(t, m, theme.selection)
            painterFor = t
            t.invalidate()
            changed = true
        }
        if (changed) {
            changed = false
            if (!t.update(frame)) return
            record(canvas, m)
        }
        val f = frame
        if (f.background != lastBackground) {
            lastBackground = f.background
            val bg = edgeColor()
            post { onBackground?.invoke(bg) }
        }
        canvas.drawColor(if (settings.matchProgramBackground) edgeColor() else f.background)

        val gridW = f.cols * m.cellW
        val gridH = f.rows * m.cellH
        val room = (width - 2 * pad).toFloat()
        scale = min(1f, min(room / gridW, if (preview != null) 1f else max(0.2f, (height - pad).toFloat() / gridH)))
        if (preview != null) scale = room / gridW
        canvas.save()
        canvas.translate(pad.toFloat(), 0f)
        canvas.clipRect(-pad.toFloat(), 0f, width.toFloat(), height.toFloat())
        canvas.scale(scale, scale)
        if (preview != null) {
            // Keep the end of a tall screen in view, where the prompt is.
            val visible = height / scale
            val used = (lastRow(f) + 2).coerceIn(1, f.rows) * m.cellH
            canvas.translate(0f, -max(0f, used - visible))
        }
        val first = if (shift > 0 && f.overscanAbove > 0) -1 else 0
        for (y in first until f.rows) {
            canvas.save()
            canvas.translate(0f, y * m.cellH + shift)
            val node = nodes.getOrNull(y + 1)
            if (canvas.isHardwareAccelerated && node != null && node.hasDisplayList()) canvas.drawRenderNode(node) else painter!!.row(canvas, f, y)
            canvas.restore()
        }
        if (preview == null) {
            drawCursor(canvas, m)
            drawCompose(canvas, m)
            if (f.hasSelection) drawHandles(canvas, m)
        }
        canvas.restore()
        drawScrollbar(canvas)
    }

    private fun lastRow(f: NativeTerminal.Frame): Int {
        for (y in f.rows - 1 downTo 0) for (x in 0 until f.cols) {
            val i = f.index(x, y)
            if (f.cells.get(i) > 0x20 || f.cells.get(i + 2) != 0) return y
        }
        return 0
    }

    /** The color of a full-screen program's edge, so its picture runs to the edge of the phone. */
    private fun edgeColor(): Int {
        val f = frame
        if (!f.altScreen || f.cols == 0 || !settings.matchProgramBackground) return f.background
        val c = f.cells.get(f.index(0, 0) + 2)
        return if (c != 0 && c == f.cells.get(f.index(f.cols - 1, 0) + 2)) c else f.background
    }

    private fun record(canvas: Canvas, m: CellMetrics) {
        val f = frame
        if (!canvas.isHardwareAccelerated) return
        val full = nodeCols != f.cols || nodeRows != f.rows
        nodeCols = f.cols
        nodeRows = f.rows
        while (nodes.size < f.rows + 2) nodes += RenderNode("row")
        val w = f.cols * m.cellW + m.cellW
        for (y in -1..f.rows) {
            val node = nodes[y + 1]
            if (!full && f.dirty.get(y + 1).toInt() == 0 && node.hasDisplayList()) continue
            node.setPosition(0, 0, w, m.cellH)
            // Accents and tall fallback glyphs may reach a little past their row.
            node.setClipToBounds(false)
            val c = node.beginRecording()
            try {
                painter!!.row(c, f, y)
            } finally {
                node.endRecording()
            }
        }
    }

    // ---- Cursor ----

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
            return
        }
        val tx = (f.cursorX * m.cellW).toFloat()
        val ty = f.cursorY * m.cellH + shift
        val now = SystemClock.uptimeMillis()
        val dt = min(50L, now - lastFrameTime).toFloat()
        lastFrameTime = now
        if (curX < 0 || abs(ty - curY) > height) {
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
        if (moving || (settings.cursorTrail != CursorTrail.Off && trailing)) postInvalidateOnAnimation()

        val blink = settings.cursorBlink
        val focused = isFocused && hasWindowFocus()
        if (focused && blink != BlinkPref.Off && !moving) {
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
            p.color = if (TermTheme.luminance(f.cursorColor) > 0.5) Color.BLACK else Color.WHITE
            c.drawText(s, curX, curY + m.baseline, p)
        }
    }

    private fun drawTrail(c: Canvas, m: CellMetrics, color: Int) {
        val w = m.cellW.toFloat()
        val h = m.cellH.toFloat()
        val dx = curX - tailX
        val dy = curY - tailY
        val len = hypot(dx, dy)
        val nx = -dy / len
        val ny = dx / len
        val half = (abs(nx) * w + abs(ny) * h) / 2
        val thin = when (settings.cursorTrail) {
            CursorTrail.Warp -> 0.85f
            CursorTrail.Comet -> 0.1f
            else -> 0.45f
        }
        val hx = curX + w / 2
        val hy = curY + h / 2
        val ex = tailX + w / 2
        val ey = tailY + h / 2
        path.rewind()
        path.moveTo(hx + nx * half, hy + ny * half)
        path.lineTo(ex + nx * half * thin, ey + ny * half * thin)
        path.lineTo(ex - nx * half * thin, ey - ny * half * thin)
        path.lineTo(hx - nx * half, hy - ny * half)
        path.close()
        val from = color and 0xFFFFFF or (0xB0 shl 24)
        val stops = when (settings.cursorTrail) {
            CursorTrail.Blaze -> intArrayOf(from, 0x90FF8A3D.toInt(), 0x00FF3D2E)
            else -> intArrayOf(from, color and 0xFFFFFF or (0x50 shl 24), color and 0xFFFFFF)
        }
        fill.shader = LinearGradient(hx, hy, ex, ey, stops, null, Shader.TileMode.CLAMP)
        if (settings.cursorTrail == CursorTrail.Blaze) fill.blendMode = BlendMode.PLUS
        c.drawPath(path, fill)
        fill.shader = null
        fill.blendMode = null
    }

    private fun drawCompose(c: Canvas, m: CellMetrics) {
        if (compose.isEmpty() || frame.cursorX < 0) return
        val p = m.paint(0)
        val w = p.measureText(compose)
        val x = min(frame.cursorX * m.cellW.toFloat(), max(0f, frame.cols * m.cellW - w))
        val y = frame.cursorY * m.cellH + shift
        fill.color = blend(frame.background, frame.foreground, 0.18)
        c.drawRect(x, y, x + w, y + m.cellH, fill)
        p.color = frame.foreground
        c.drawText(compose, x, y + m.baseline, p)
        fill.color = frame.cursorColor
        c.drawRect(x, y + m.cellH - m.stroke * 2, x + w, y + m.cellH, fill)
    }

    private var barAlpha = 0f

    private fun drawScrollbar(c: Canvas) {
        val f = frame
        if (preview != null || f.scrollTotal <= f.scrollLen || f.scrollTotal == 0) return
        val scrolling = dragging || !scroller.isFinished
        barAlpha = if (scrolling || !f.atBottom) 1f else max(0f, barAlpha - 0.06f)
        if (barAlpha <= 0f) return
        val h = height.toFloat()
        val size = max(28 * density, h * f.scrollLen / f.scrollTotal)
        val top = (h - size) * f.scrollOffset / max(1, f.scrollTotal - f.scrollLen)
        fill.color = f.foreground
        fill.alpha = (90 * barAlpha).toInt()
        rect.set(width - 4 * density, top, width - 1.5f * density, top + size)
        c.drawRoundRect(rect, 2 * density, 2 * density, fill)
        fill.alpha = 255
        if (barAlpha < 1f) postInvalidateOnAnimation()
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
            val y = bounds[1] * m.cellH + shift
            c.drawRect(x - density, y, x + density, y + m.cellH, handlePaint)
            c.drawCircle(x, y - r * 0.4f, r * 0.7f, handlePaint)
        }
        if (bounds[3] in 0 until frame.rows) {
            val x = (bounds[2] + 1) * m.cellW.toFloat()
            val y = bounds[3] * m.cellH + shift
            c.drawRect(x - density, y, x + density, y + m.cellH, handlePaint)
            c.drawCircle(x, y + m.cellH + r * 0.4f, r * 0.7f, handlePaint)
        }
    }

    private fun handleAt(px: Float, py: Float): Int {
        val m = metrics ?: return -1
        if (!frame.hasSelection || term?.selectionBounds(bounds) != true) return -1
        val reach = 26 * density
        fun near(x: Float, y: Float) = hypot(px - (pad + x * scale), py - y * scale) < reach
        if (near((bounds[2] + 1f) * m.cellW, (bounds[3] + 1f) * m.cellH + shift)) return 1
        if (near(bounds[0].toFloat() * m.cellW, bounds[1].toFloat() * m.cellH + shift)) return 0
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
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Rexile", s))
        finishSelection()
        return true
    }

    fun pasteClipboard() {
        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip ?: return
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
                    menu.add(0, 1, 0, "Copy")
                    if (session != null) menu.add(0, 2, 1, "Paste")
                    if (Links.isUrl(text)) menu.add(0, 4, 2, "Open")
                    if (Links.isPath(text)) menu.add(0, 5, 2, "Download")
                    menu.add(0, 3, 3, "Select all")
                    return true
                }

                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    val text = term?.selectionText().orEmpty().trim()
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
                    }
                    return true
                }

                override fun onDestroyActionMode(mode: ActionMode) {
                    actionMode = null
                    if (dragHandle < 0) {
                        term?.clearSelection()
                        refresh()
                    }
                }

                override fun onGetContentRect(mode: ActionMode, view: View, out: Rect) {
                    val m = metrics ?: return
                    if (term?.selectionBounds(bounds) != true) return
                    val top = (bounds[1].coerceIn(0, frame.rows) * m.cellH * scale).toInt()
                    val bottom = ((bounds[3] + 1).coerceIn(0, frame.rows) * m.cellH * scale).toInt()
                    val oneLine = bounds[1] == bounds[3]
                    out.set(
                        if (oneLine) (pad + bounds[0] * m.cellW * scale).toInt() else 0, top,
                        if (oneLine) (pad + (bounds[2] + 1) * m.cellW * scale).toInt() else width, bottom + (14 * density).toInt(),
                    )
                }
            },
            ActionMode.TYPE_FLOATING,
        )
    }

    // ---- Touch ----

    private val scroller = OverScroller(context)
    private var flingY = 0
    private var dragging = false
    private var wheelRest = 0f
    private var swiping = false

    private fun cell(px: Float, py: Float): Pair<Int, Int> {
        val m = metrics!!
        return ((px - pad) / scale / m.cellW).toInt().coerceIn(0, max(0, frame.cols - 1)) to
            floor((py / scale - shift) / m.cellH).toInt().coerceIn(0, max(0, frame.rows - 1))
    }

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                scroller.forceFinished(true)
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (session == null) return true
                if (frame.hasSelection) {
                    finishSelection()
                    return true
                }
                val (x, y) = cell(e.x, e.y)
                val link = term?.hyperlink(x, y) ?: Links.at(frame, x, y)
                if (link != null) {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    host?.onOpenLink(link)
                    return true
                }
                if (scale < 0.99f) host?.onTapWhileScaled()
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
                if (session == null || scaling) return
                val (x, y) = cell(e.x, e.y)
                if (term?.selectWord(x, y) == true) {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    refresh()
                    dragHandle = 1
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (session == null || frame.mouseTracking) return false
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
                    if (tx > ty * 1.6f) swiping = true else dragging = true
                }
                if (dragging) scrollBy(-dy, e2.x, e2.y)
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (session == null || scaling || dragHandle >= 0) return true
                if (swiping) {
                    val moved = e2.x - (e1?.x ?: e2.x)
                    if (abs(moved) > 60 * density || abs(vx) > 900 * density) host?.onSwipe(if (moved < 0) 1 else -1)
                    return true
                }
                if (!frame.altScreen && !frame.mouseTracking) {
                    flingY = 0
                    scroller.fling(0, 0, 0, vy.toInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
                    postInvalidateOnAnimation()
                } else {
                    flingY = 0
                    scroller.fling(0, 0, 0, (vy * 0.6f).toInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
                    postInvalidateOnAnimation()
                }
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
                return true
            }

            override fun onScaleEnd(d: ScaleGestureDetector) {
                if (pinch < 0.8f) host?.onPinchIn()
            }
        },
    ).apply { isQuickScaleEnabled = false }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (preview != null) return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            scaling = false
            dragging = false
            swiping = false
            dragHandle = handleAt(e.x, e.y)
            if (dragHandle >= 0) {
                actionMode?.hide(ActionMode.DEFAULT_HIDE_DURATION.toLong())
                return true
            }
        }
        if (dragHandle >= 0) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val lift = if (e.eventTime - e.downTime > 0 && actionMode != null) metrics!!.cellH * scale else 0f
                    val (x, y) = cell(e.x, e.y - lift)
                    term?.dragSelection(dragHandle == 1, x, y)
                    // Dragging to an edge brings more history into the selection.
                    if (e.y < 24 * density) scrollBy(metrics!!.cellH / 2f, e.x, e.y)
                    if (e.y > height - 24 * density) scrollBy(-metrics!!.cellH / 2f, e.x, e.y)
                    refresh()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragHandle = -1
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
            settle()
            invalidate()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val dy = scroller.currY - flingY
            flingY = scroller.currY
            if (!scrollBy(dy.toFloat(), width / 2f, height / 2f)) scroller.forceFinished(true)
            if (scroller.isFinished) settle()
            postInvalidateOnAnimation()
        }
    }

    /** Moves the picture by [dy] pixels, where down is toward older output. False at either end. */
    private fun scrollBy(dy: Float, px: Float, py: Float): Boolean {
        val m = metrics ?: return false
        val t = term ?: return false
        val d = dy / scale
        if (frame.mouseTracking || frame.altScreen) {
            wheelRest += d
            var moved = 0
            while (abs(wheelRest) >= m.cellH && moved < 40) {
                val up = wheelRest > 0
                wheelRest -= if (up) m.cellH else -m.cellH
                moved++
                if (frame.mouseTracking) mouse(0, if (up) 4 else 5, px, py)
                else if (frame.altScroll) session?.key(KeyInput(if (up) "arrow_up" else "arrow_down"))
            }
            return true
        }
        shift += d
        var lines = 0
        while (shift >= m.cellH) {
            shift -= m.cellH
            lines--
        }
        while (shift < 0) {
            shift += m.cellH
            lines++
        }
        if (lines != 0) t.scroll(lines)
        val before = frame.scrollOffset
        changed = true
        t.update(frame).also { if (it) changed = false }
        nodesStale()
        var free = true
        // Nothing lies past the ends, so the leftover fraction must not show.
        if (frame.overscanAbove == 0) {
            shift = 0f
            free = d < 0
        } else if (d < 0 && frame.atBottom && before == frame.scrollOffset && lines > 0) {
            shift = 0f
            free = false
        }
        if (!settings.smoothScroll) shift = 0f
        postInvalidateOnAnimation()
        return free
    }

    /** After an update outside onDraw, the dirty rows still need recording. */
    private fun nodesStale() {
        nodeCols = -1
        term?.invalidate()
        changed = true
    }

    private fun settle() {
        if (shift != 0f && scroller.isFinished && frame.atBottom) {
            shift = 0f
            invalidate()
        }
    }

    fun jumpToEnd() {
        shift = 0f
        scroller.forceFinished(true)
        term?.scrollToBottom()
        refresh()
    }

    private fun mouse(action: Int, button: Int, px: Float, py: Float) {
        val m = metrics ?: return
        val f = frame
        val data = term?.encodeMouse(action, button, (px - pad) / scale, py / scale, m.cellW, m.cellH, f.cols * m.cellW, f.rows * m.cellH) ?: return
        session?.write(data)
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
        post { (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, 0) }
    }

    fun hideKeyboard() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
    }

    /** Text an input method is still working on, such as pinyin before a choice. */
    private var compose = ""

    fun send(k: KeyInput) {
        jumpIfScrolled()
        val (c, a, s) = mods.take()
        session?.key(if (c || a || s) k.copy(ctrl = k.ctrl || c, alt = k.alt || a, shift = k.shift || s) else k)
    }

    private fun typeText(text: String) {
        jumpIfScrolled()
        blinkStart = SystemClock.uptimeMillis()
        if ((mods.ctrl || mods.alt || mods.shift) && text.isNotEmpty()) {
            val (c, a, s) = mods.take()
            val head = if (s) text.take(1).uppercase() else text.take(1)
            session?.key(KeyInput.text(head, ctrl = c, alt = a))
            if (text.length > 1) session?.type(text.drop(1))
            return
        }
        session?.type(text)
    }

    private fun jumpIfScrolled() {
        if (!frame.atBottom || shift != 0f) jumpToEnd()
    }

    override fun onCheckIsTextEditor() = preview == null

    override fun onCreateInputConnection(out: EditorInfo): InputConnection? {
        if (preview != null) return null
        // Without autocorrect, a password-style field makes keyboards commit every letter at once.
        out.inputType = if (settings.autocorrect) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        out.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        out.initialSelStart = 0
        out.initialSelEnd = 0
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                setCompose("")
                typeText(text.toString())
                return true
            }

            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
                setCompose(text.toString())
                return true
            }

            override fun finishComposingText(): Boolean {
                val t = compose
                setCompose("")
                if (t.isNotEmpty()) typeText(t)
                return true
            }

            override fun deleteSurroundingText(before: Int, after: Int): Boolean {
                repeat(before.coerceAtMost(200)) { send(KeyInput("backspace")) }
                repeat(after.coerceAtMost(200)) { send(KeyInput("delete")) }
                return true
            }

            override fun deleteSurroundingTextInCodePoints(before: Int, after: Int) = deleteSurroundingText(before, after)
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
            override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""

            override fun performEditorAction(actionCode: Int): Boolean {
                send(KeyInput("enter"))
                return true
            }

            override fun sendKeyEvent(e: KeyEvent): Boolean {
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
        }
    }

    private fun setCompose(s: String) {
        if (compose == s) return
        compose = s
        invalidate()
    }

    private var repeating: Pair<Int, KeyInput>? = null
    private val repeater = object : Runnable {
        override fun run() {
            val (_, k) = repeating ?: return
            session?.key(k.copy(action = "repeat"))
            postDelayed(this, settings.keyRepeatInterval.toLong())
        }
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (session == null) return super.onKeyDown(code, e)
        // The app repeats keys on its own clock, so that the settings apply.
        if (e.repeatCount > 0) return true
        if (code == KeyEvent.KEYCODE_BACK) return super.onKeyDown(code, e)
        val hardware = e.device?.isVirtual == false
        if (e.isCtrlPressed && e.isShiftPressed) when (code) {
            KeyEvent.KEYCODE_C -> return copySelection()
            KeyEvent.KEYCODE_V -> {
                pasteClipboard()
                return true
            }
        }
        val k = HardwareKeys.translate(code, e) ?: return super.onKeyDown(code, e)
        jumpIfScrolled()
        val (c, a, s) = mods.take()
        val sent = k.copy(ctrl = k.ctrl || c, alt = k.alt || a, shift = k.shift || s)
        session?.key(sent)
        removeCallbacks(repeater)
        repeating = null
        if (hardware && settings.keyRepeat) {
            repeating = code to sent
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

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(repeater)
        removeCallbacks(blinkTick)
        actionMode?.finish()
        session?.onChange(null)
        session = null
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.EditText"
        info.contentDescription = "Terminal"
        info.text = Links.screenText(frame)
    }
}
