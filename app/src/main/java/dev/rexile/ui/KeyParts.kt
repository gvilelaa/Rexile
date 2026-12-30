package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.rexile.data.Settings
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Height of a key, and of the row that they stand in. */
internal const val KEY = 44
internal const val KEY_ROW = 57

// ---- What's under the finger ----

/** A key as it shows over the finger that's on it. */
internal class Face(val label: String, val icon: ImageVector? = null, val note: String? = null, val hint: String? = null)

/**
 * Shows the key under a finger above it, as keyboards do. There's one for all the keys, and it only draws over what's
 * there, because a window of its own would take longer to open than most taps last.
 */
@Stable
internal class KeyEcho {
    private var root: LayoutCoordinates? = null
    private var face by mutableStateOf<Face?>(null)
    private var at by mutableStateOf(Offset.Zero)
    private var down by mutableStateOf(false)
    private var lifted by mutableStateOf(false)

    /** How far a press is that has to be held, and null for all the others. */
    private var held by mutableStateOf<Float?>(null)

    fun within(c: LayoutCoordinates) { root = c }

    fun press(f: Face, key: LayoutCoordinates?) {
        val r = root?.takeIf { it.isAttached } ?: return
        if (key == null || !key.isAttached) return
        at = r.localPositionOf(key, Offset(key.size.width / 2f, 0f))
        face = f
        lifted = false
        held = null
        down = true
    }

    fun hold(part: Float?) { if (down) held = part }

    fun change(f: Face) { face = f }

    /** It leaves as it was when the finger did. */
    fun lift(on: Boolean) { if (down) lifted = on }
    fun release() { down = false }

    @Composable
    fun Draw() {
        val f = face ?: return
        val k = remember { Animatable(0f) }
        val moving = animated()
        LaunchedEffect(down) {
            if (down) {
                // A finger that's about to scroll the row is on its way by now.
                delay(35)
                if (moving) k.animateTo(1f, spring(0.62f, 1_500f)) else k.snapTo(1f)
            } else {
                if (k.value > 0f) delay(40)
                if (moving) k.animateTo(0f, tween(110)) else k.snapTo(0f)
                face = null
            }
        }
        val part = held
        // One that's held looks sent once it is, and not while it fills up.
        val sends = if (part == null) lifted else part >= 1f
        val back by animateColorAsState(if (sends) rx.accent else rx.raised, moving(tween(90)), label = "echo")
        val ink = if (sends) rx.onAccent else rx.content
        val fill = rx.accent.copy(alpha = 0.32f)
        Box(
            Modifier.zIndex(5f).clearAndSetSemantics {}.layout { m, limits ->
                val p = m.measure(limits.copy(minWidth = 0, minHeight = 0))
                val gap = 8.dp.roundToPx()
                // Beside nothing, but never past the edges.
                val x = (at.x - p.width / 2f).roundToInt().coerceIn(minOf(gap, limits.maxWidth - p.width), maxOf(gap, limits.maxWidth - p.width - gap))
                layout(0, 0) {
                    p.placeWithLayer(x, at.y.roundToInt() - p.height - 10.dp.roundToPx()) {
                        val v = k.value
                        transformOrigin = TransformOrigin(((at.x - x) / p.width).coerceIn(0f, 1f), 1.15f)
                        scaleX = 0.6f + 0.4f * v
                        scaleY = scaleX
                        alpha = (v * 1.8f).coerceIn(0f, 1f)
                    }
                }
            },
        ) {
            Floating(shape = RoundedCornerShape(17.dp), color = back, elevation = 9.dp) {
                Column(Modifier.defaultMinSize(minWidth = 52.dp, minHeight = 54.dp).drawBehind { if (part != null && !sends) drawRect(fill, Offset(0f, size.height * (1f - part)), size) }.padding(horizontal = 14.dp, vertical = 7.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                    if (lifted && f.hint != null) Text(f.hint, color = ink, fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    else {
                        if (f.hint != null) Text(f.hint, color = rx.secondary, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        if (f.icon != null) Icon(f.icon, null, Modifier.padding(vertical = 2.dp).size(23.dp), tint = ink)
                        else Text(f.label, color = ink, fontSize = if (f.label.length > 3) 18.sp else 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        if (f.note != null && part == null) Text(f.note, color = rx.secondary, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1)
                    }
                    if (part != null) Text(if (sends) "sent" else "hold", color = ink, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1)
                }
            }
        }
    }
}

// ---- Keys ----

/** A row that has more than it shows fades there. It masks what's in it, so it sits on any color. */
internal fun Modifier.fadeOverflow(scroll: ScrollState) = graphicsLayer { compositingStrategy = if (scroll.maxValue in 1..<Int.MAX_VALUE) CompositingStrategy.Offscreen else CompositingStrategy.Auto }.drawWithContent {
    drawContent()
    val w = 26.dp.toPx()
    // The fade grows with how much is behind it, so that it doesn't jump in with the first pixel.
    val before = (scroll.value / w).coerceIn(0f, 1f)
    val after = ((scroll.maxValue - scroll.value) / w).coerceIn(0f, 1f)
    if (before > 0f) drawRect(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 1f - before), Color.Black), 0f, w), size = size.copy(width = w), blendMode = BlendMode.DstIn)
    if (after > 0f && scroll.maxValue < Int.MAX_VALUE) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Black.copy(alpha = 1f - after)), size.width - w, size.width), Offset(size.width - w, 0f), size.copy(width = w), blendMode = BlendMode.DstIn)
}

/** Under a finger at once, and back with a little life. */
@Composable
private fun Modifier.squeezed(down: Boolean): Modifier {
    val k = animateFloatAsState(if (down) 0.9f else 1f, moving(spring(if (down) 1f else 0.5f, if (down) Spring.StiffnessHigh else 900f)), label = "key")
    return graphicsLayer { scaleX = k.value; scaleY = k.value }
}

/** A key lights up with the touch, however short it is, and the light goes out slowly enough to be seen. */
@Composable
private fun eased(color: Color, lit: Boolean): Color = animateColorAsState(color, if (lit) snap() else moving(tween(240)), label = "key color").value

/**
 * Waits for a tap, a hold that repeats, or a slide up. It lets go as soon as the row it's in starts to scroll. With a
 * [guard], the slide up, or the tap where there's none, may have to be held. It then goes out once, under the finger, and
 * [onHold] hears how far it is, or null when the finger leaves.
 */
@Composable
internal fun Modifier.keyPress(repeats: Boolean, onDown: (Boolean) -> Unit, onTap: () -> Unit, onUp: (() -> Unit)?, guard: InterruptGuard? = null, onHold: (Float?) -> Unit = {}, onLift: (Boolean) -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val guarded by rememberUpdatedState(guard)
    val smooth by rememberUpdatedState(animated())
    val tap by rememberUpdatedState(onTap)
    val up by rememberUpdatedState(onUp)
    return pointerInput(repeats) {
        awaitEachGesture {
            val finger = awaitFirstDown().id
            onDown(true)
            var held = false
            val job = if (repeats) scope.launch {
                delay(360)
                held = true
                while (true) {
                    tap()
                    delay(50)
                }
            } else null
            var at = Offset.Zero
            var lifted = false
            var released = false
            val gate = guarded?.takeIf { it.needed() }
            val aim = gate?.aim()
            val slides = up != null
            var hold: Job? = null
            // Sent or given up. What the finger does until it leaves no longer matters.
            var over = false
            fun giveUp() {
                over = true
                hold?.cancel()
                onLift(false)
                onHold(null)
            }
            fun begin() {
                hold = scope.launch {
                    InterruptGuard.wait(maxOf(InterruptGuard.MS, viewConfiguration.longPressTimeoutMillis), smooth, onHold)
                    over = true
                    if (aim?.invoke() == true) (if (slides) up else tap)?.invoke() else giveUp()
                }
            }
            fun near() = abs(at.y) < 40.dp.toPx() && abs(at.x) < 30.dp.toPx()
            if (gate != null && !slides) begin()
            try {
                while (true) {
                    val e = awaitPointerEvent().changes.firstOrNull { it.id == finger } ?: break
                    if (e.isConsumed) break
                    if (!e.pressed) {
                        released = true
                        e.consume()
                        break
                    }
                    at += e.positionChange()
                    val now = up != null && !held && at.y < -16.dp.toPx() && abs(at.y) > abs(at.x)
                    // Past the echo, or back where it came from, isn't holding it any more.
                    if (gate != null && !over && (if (slides) lifted && !now || at.y < -120.dp.toPx() else !near())) giveUp()
                    if (over) {
                        e.consume()
                        continue
                    }
                    if (now != lifted) {
                        lifted = now
                        if (now) job?.cancel()
                        onLift(now)
                        if (now && gate != null) begin()
                    }
                    if (lifted) e.consume()
                    else if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == finger && it.isConsumed }) break
                }
            } finally {
                // Android can cancel a gesture when a keyboard, window or another pointer takes over.
                job?.cancel()
                hold?.cancel()
                onDown(false)
                onLift(false)
            }
            if (!released || over || !lifted && (held || !near())) return@awaitEachGesture
            // What ran when the finger came down can be done by now.
            val early = if (lifted || !slides) gate ?: guarded?.takeIf { it.needed() } else null
            if (early != null) early.early(slides) else if (lifted) up?.invoke() else tap()
        }
    }
}

@Composable
internal fun KeyGroup(ink: Ink, content: @Composable RowScope.() -> Unit) =
    Row(Modifier.clip(CircleShape).background(ink.chip).padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically, content = content)

/** How a key that stays on looks: for the next key only, or until it's tapped again. */
internal enum class Held { No, Once, Locked, Open }

/**
 * A key of the bar. A slide up sends [onUp], which its corner names as [hint] and a screen reader as [upName]. One in a
 * [cap] stands by itself, and the others share the background of their group. A [tone] marks one that does more than
 * type. A [guard] is for the slide up, or for the tap where there's none.
 */
@Composable
internal fun Key(
    label: String, description: String, ink: Ink, echo: KeyEcho?, modifier: Modifier = Modifier, held: Held = Held.No, repeats: Boolean = false, icon: ImageVector? = null, hint: String? = null, onUp: (() -> Unit)? = null, cap: Boolean = false, badge: Boolean = false, tone: Color? = null, guard: InterruptGuard? = null, upName: String? = null, onTap: () -> Unit,
) {
    val act by rememberUpdatedState(onTap)
    var down by remember { mutableStateOf(false) }
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val face by rememberUpdatedState(Face(label.ifEmpty { description }, icon, hint = hint))
    val accent = ink.tone(rx.accent)
    val back = when {
        held == Held.Locked -> rx.accent
        held == Held.Once -> accent.copy(alpha = if (ink.dark) 0.26f else 0.18f)
        held == Held.Open -> ink.text
        down -> tone?.copy(alpha = 0.4f) ?: ink.pressed
        tone != null -> tone.copy(alpha = if (ink.dark) 0.2f else 0.13f)
        else -> if (cap) ink.chip else Color.Transparent
    }
    val color = when (held) {
        Held.Locked -> rx.onAccent
        Held.Once -> accent
        Held.Open -> ink.back
        Held.No -> tone ?: ink.text
    }
    val shape = if (cap) RoundedCornerShape(12.dp) else CircleShape
    Box(
        modifier.squeezed(down).pop(held, held == Held.Locked).defaultMinSize(minWidth = KEY.dp, minHeight = KEY.dp).clip(shape).background(eased(back, down || held != Held.No))
            .then(if (held == Held.Once) Modifier.border(1.5.dp, accent, shape) else Modifier).onPlaced { place[0] = it }
            // One item, whatever is drawn on it.
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = description
                when (held) {
                    Held.Once -> stateDescription = "On for the next key"
                    Held.Locked -> stateDescription = "Locked"
                    Held.Open -> stateDescription = "Open"
                    Held.No -> {}
                }
                if (guard != null && onUp == null) interrupts(guard) { act() }
                else onClick { act(); true }
                if (onUp != null) customActions = listOf(CustomAccessibilityAction(if (guard != null) InterruptGuard.ACTION else upName ?: "Slide up for $hint") { onUp(); true })
            }
            .keyPress(repeats, { down = it; if (it) echo?.press(face, place[0]) else echo?.release() }, { act() }, onUp, guard, { echo?.hold(it) }) { echo?.lift(it) },
        contentAlignment = Alignment.Center,
    ) {
        val faceAt = Modifier.padding(top = if (hint == null) 0.dp else 8.dp)
        if (icon != null) SwapIcon(icon, color, faceAt.size(19.dp))
        else {
            val size = if (label.length > 2) 14.sp else 17.sp
            Text(
                label, faceAt.padding(horizontal = if (cap) 3.dp else 6.dp), color = color,
                fontSize = size, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                autoSize = if (cap) TextAutoSize.StepBased(8.sp, size, 0.5.sp) else null,
            )
        }
        // What a slide up sends, small enough not to be taken for the key.
        if (hint != null && held == Held.No) Text(hint, Modifier.align(Alignment.TopCenter).padding(top = 2.dp), color = ink.soft, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1, softWrap = false)
        if (badge) Box(Modifier.align(Alignment.TopEnd).padding(top = 7.dp, end = 7.dp).popIn().size(8.dp).clip(CircleShape).background(accent))
        if (held == Held.Locked) Icon(Glyphs.Lock, null, Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 6.dp).popIn().size(9.dp), tint = color)
    }
}

/** Pressing it without a finger counts as a tap, which may have to be held. The action always sends, and needs no timing. */
private fun SemanticsPropertyReceiver.interrupts(guard: InterruptGuard, send: () -> Unit) {
    onClick { if (guard.needed()) guard.explain() else send(); true }
    customActions = listOf(CustomAccessibilityAction(InterruptGuard.ACTION) { send(); true })
}

/** A key that suits the program on screen, with a word on what it does there. */
@Composable
internal fun SmallKey(s: Suggestion, ink: Ink, echo: KeyEcho? = null, description: String? = null, icon: ImageVector? = null, tone: Color? = null, guard: InterruptGuard? = null, onTap: () -> Unit) {
    val act by rememberUpdatedState(onTap)
    var down by remember { mutableStateOf(false) }
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val face by rememberUpdatedState(Face(s.label, note = s.note))
    val rest = tone?.copy(alpha = if (ink.dark) 0.2f else 0.13f) ?: ink.chip
    val os = LocalServerOs.current
    Row(
        Modifier.squeezed(down).height(KEY.dp).widthIn(min = KEY.dp).onPlaced { place[0] = it }
            .clearAndSetSemantics { role = Role.Button; contentDescription = description ?: listOfNotNull(s.spoken(os), s.note).joinToString(", "); if (guard != null) interrupts(guard) { act() } else onClick { act(); true } }
            .keyPress(false, { down = it; if (it) echo?.press(face, place[0]) else echo?.release() }, { act() }, null, guard, { echo?.hold(it) }) {}
            .padding(vertical = 3.dp).clip(CircleShape).background(eased(if (down) tone?.copy(alpha = 0.4f) ?: ink.pressed else rest, down)).padding(horizontal = 13.dp),
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = tone ?: ink.text)
        if (s.label.isNotEmpty()) Text(s.label, Modifier.padding(start = if (icon != null) 7.dp else 0.dp), color = tone ?: ink.text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1)
        if (s.note != null) Text(s.note, Modifier.padding(start = 6.dp), color = tone ?: ink.soft, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** A knob that sends arrows. A flick sends one, and holding it to a side repeats. */
@Composable
internal fun Joystick(settings: Settings, ink: Ink, echo: KeyEcho, expanded: Boolean = false, onTap: (() -> Unit)? = null, onArrow: (String, Boolean) -> Unit) {
    val send by rememberUpdatedState(onArrow)
    val toggle by rememberUpdatedState(onTap)
    var knob by remember { mutableStateOf(Offset.Zero) }
    var dir by remember { mutableStateOf<String?>(null) }
    var held by remember { mutableStateOf(false) }
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    LaunchedEffect(dir) {
        val d = dir ?: return@LaunchedEffect
        delay(settings.joystickDelay.toLong())
        val every = if (d == "arrow_up" || d == "arrow_down") settings.joystickVertical else settings.joystickHorizontal
        while (true) {
            send(d, true)
            delay(every.toLong())
        }
    }
    val lit = ink.tone(rx.accent)
    // Under the thumb exactly, and back to the middle on a spring.
    val rest = animateOffsetAsState(knob, if (held) snap() else moving(spring(0.45f, 700f)), label = "knob")
    val tint = animateColorAsState(if (dir != null || expanded) lit else ink.text, if (dir != null) snap() else moving(tween(240)), label = "knob color")
    val open = animateFloatAsState(if (held) 1f else 0f, moving(spring(0.7f, 900f)), label = "pad")
    val path = remember { Path() }
    Canvas(
        Modifier.size(KEY.dp).onPlaced { place[0] = it }
            .semantics {
                contentDescription = "Arrow joystick. Drag to move the cursor."
                if (onTap != null) {
                    role = Role.Button
                    stateDescription = if (expanded) "Navigation keys open" else "Navigation keys closed"
                    onClick(if (expanded) "Hide navigation keys" else "Show navigation keys") { onTap(); true }
                }
                customActions = listOf("up", "down", "left", "right").map { d -> CustomAccessibilityAction("Arrow $d") { send("arrow_$d", false); true } }
            }
            .pointerInput(Unit) {
                val reach = 14.dp.toPx()
                val start = 8.dp.toPx()
                awaitEachGesture {
                    val first = awaitFirstDown()
                    first.consume()
                    held = true
                    var at = Offset.Zero
                    var moved = false
                    try {
                        while (true) {
                            val e = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                            if (e.isConsumed) break
                            if (!e.pressed) {
                                e.consume()
                                if (!moved) toggle?.invoke()
                                break
                            }
                            at += e.positionChange()
                            e.consume()
                            val len = hypot(at.x, at.y)
                            // Following a finger that strays keeps the center near it, so turning back is quick.
                            if (len > reach * 2.4f) at *= reach * 2.4f / len
                            knob = if (len > reach) at * (reach / hypot(at.x, at.y)) else at
                            val sideways = dir == "arrow_left" || dir == "arrow_right"
                            // Once it has a direction, a wobble near a diagonal or toward the middle doesn't change it.
                            val lean = if (dir == null) 1f else if (sideways) 1.45f else 1 / 1.45f
                            val next = when {
                                len < if (dir == null) start else start * 0.55f -> null
                                abs(at.x) * lean > abs(at.y) -> if (at.x > 0) "arrow_right" else "arrow_left"
                                else -> if (at.y > 0) "arrow_down" else "arrow_up"
                            }
                            // The first arrow goes out here, not in an effect, so that even a quick flick sends one.
                            if (next != null && next != dir) {
                                moved = true
                                send(next, false)
                                val f = Face("", arrows.getValue(next))
                                if (dir == null) echo.press(f, place[0]) else echo.change(f)
                            } else if (next == null && dir != null) echo.release()
                            dir = next
                        }
                    } finally {
                        dir = null
                        held = false
                        knob = Offset.Zero
                        echo.release()
                    }
                }
            },
    ) {
        val k = open.value
        // A dish that opens a little under a thumb, an arrowhead for each way, and the knob over them.
        drawCircle(if (expanded) lit else ink.text, 15.dp.toPx() + 4.dp.toPx() * k, alpha = (if (expanded) 0.24f else if (ink.dark) 0.1f else 0.07f) + 0.05f * k)
        val out = 11.dp.toPx() + 3.5.dp.toPx() * k
        val w = 2.6.dp.toPx()
        for ((name, x, y) in ways) {
            val on = dir == name
            val tip = center + Offset(x * out, y * out)
            val side = Offset(y, x) * (if (on) w * 1.35f else w)
            val back = Offset(-x, -y) * (if (on) w * 1.35f else w)
            path.reset()
            path.moveTo(tip.x + back.x + side.x, tip.y + back.y + side.y)
            path.lineTo(tip.x, tip.y)
            path.lineTo(tip.x + back.x - side.x, tip.y + back.y - side.y)
            drawPath(path, if (on) lit else ink.text, if (on) 1f else if (dir != null) 0.25f else 0.75f, androidx.compose.ui.graphics.drawscope.Stroke(1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        drawCircle(tint.value, 5.dp.toPx() + 1.5.dp.toPx() * k, center + rest.value * 0.62f)
    }
}

private val arrows = mapOf("arrow_up" to Glyphs.ArrowUp, "arrow_down" to Glyphs.ArrowDown, "arrow_left" to Glyphs.ArrowLeft, "arrow_right" to Glyphs.ArrowRight)
private val ways = listOf(Triple("arrow_up", 0f, -1f), Triple("arrow_down", 0f, 1f), Triple("arrow_left", -1f, 0f), Triple("arrow_right", 1f, 0f))
