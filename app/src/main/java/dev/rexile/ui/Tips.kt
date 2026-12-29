package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import dev.rexile.data.PinchPref
import dev.rexile.data.Settings
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private enum class Tip(val title: String, val text: String) {
    Stick("Arrow keys under a thumb", "Tap for navigation keys, drag for an arrow, or hold to repeat."),
    Up("Two keys in one", "Slide up on a key for the small one at its top."),
    Pinch("Pinch to change the text size", "Try it on the terminal."),
}

/**
 * What can't be seen by looking, told once, in the first terminal and next to what it's about. One at a time, and
 * [pinched] shows that the last one is learned.
 */
@Composable
internal fun Tips(c: Controller, settings: Settings, ready: Boolean, pinched: Boolean, modifier: Modifier) {
    val tip = Tip.entries.getOrNull(settings.tipsRead)?.takeIf { it != Tip.Pinch || settings.pinch == PinchPref.TextSize }
    var shown by remember { mutableStateOf(false) }
    if (tip == null && !shown) return
    LaunchedEffect(ready) { if (ready) delay(1_600); shown = ready }
    fun read(to: Int) = c.graph.store.updateSettings { it.copy(tipsRead = to) }
    LaunchedEffect(pinched) { if (pinched && tip == Tip.Pinch) read(Tip.entries.size) }
    val moving = animated()
    // The last one stays readable while it leaves.
    var last by remember { mutableStateOf(tip) }
    if (tip != null) last = tip
    AnimatedVisibility(
        shown && tip != null, modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        enter = if (moving) slideInVertically(spring(0.75f, 300f)) { it / 2 } + fadeIn(tween(180)) else fadeIn(), exit = if (moving) slideOutVertically(tween(180)) { it / 3 } + fadeOut(tween(140)) else fadeOut(),
    ) {
        Floating(Modifier.widthIn(max = 460.dp).fillMaxWidth(), RoundedCornerShape(24.dp), elevation = 10.dp) {
            Row(Modifier.padding(start = 10.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                AnimatedContent(last, Modifier.weight(1f), transitionSpec = { (fadeIn(tween(200, 80)) + slideInHorizontally(moving2(moving)) { it / 8 }) togetherWith fadeOut(tween(80)) }, label = "tip") { t ->
                    if (t != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Demo(t)
                        Column(Modifier.weight(1f).padding(start = 13.dp, end = 8.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                            Text(t.title, style = MaterialTheme.typography.titleSmall)
                            Text(t.text, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                            Row(Modifier.padding(top = 7.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Tip.entries.forEach { d -> Box(Modifier.size(if (d == t) 14.dp else 5.dp, 5.dp).clip(CircleShape).background(if (d == t) rx.accent else rx.pressed)) }
                            }
                        }
                    }
                }
                val source = remember { MutableInteractionSource() }
                Box(Modifier.springy(source, 0.93f).heightIn(min = 44.dp).clip(CircleShape).background(rx.control).clickable(source, null, role = Role.Button) { last?.let { read(it.ordinal + 1) } }.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Text(if (last == Tip.entries.last()) "Got it" else "Next", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

private fun moving2(on: Boolean): FiniteAnimationSpec<androidx.compose.ui.unit.IntOffset> = if (on) tween(260, 40, swift) else snap()

/** Shows the gesture itself a few times, and then rests on what it looks like. */
@Composable
private fun Demo(t: Tip) {
    val k = remember(t) { Animatable(0f) }
    if (animated()) LaunchedEffect(t) { delay(350); repeat(3) { k.snapTo(0f); k.animateTo(1f, tween(1_500, easing = LinearEasing)); delay(250) } }
    val ink = rx.content
    val lit = rx.accent
    val well = rx.accentSoft
    val soft = rx.secondary
    Canvas(Modifier.size(54.dp)) {
        drawRoundRect(well, cornerRadius = CornerRadius(16.dp.toPx()))
        val v = k.value
        // Out, held for a moment, and back.
        val out = if (v == 0f || v == 1f) 0f else if (v < 0.25f) swift.transform(v / 0.25f) else if (v < 0.7f) 1f else 1f - swift.transform((v - 0.7f) / 0.3f)
        when (t) {
            Tip.Stick -> {
                drawCircle(soft, 16.dp.toPx(), alpha = 0.22f)
                repeat(4) { i ->
                    val a = i * PI.toFloat() / 2
                    val d = Offset(cos(a), sin(a))
                    val side = Offset(-d.y, d.x) * 2.6.dp.toPx()
                    val tip = center + d * 13.dp.toPx()
                    val on = i == 0 && out > 0.5f
                    for (n in listOf(side, -side)) drawLine(if (on) lit else soft, tip, tip - d * 2.6.dp.toPx() + n, 1.8.dp.toPx(), StrokeCap.Round)
                }
                drawCircle(lit, 6.dp.toPx(), center + Offset(8.dp.toPx() * out, 0f))
            }
            Tip.Up -> {
                val cap = Size(24.dp.toPx(), 22.dp.toPx())
                val at = Offset(center.x - cap.width / 2, center.y - cap.height / 2 + 8.dp.toPx())
                drawRoundRect(soft, at, cap, CornerRadius(7.dp.toPx()), alpha = 0.3f)
                val top = at.y - 3.dp.toPx() - 11.dp.toPx() * out
                drawRoundRect(lit, Offset(center.x - 9.dp.toPx(), top - 3.dp.toPx()), Size(18.dp.toPx(), 14.dp.toPx()), CornerRadius(5.dp.toPx()), alpha = out)
                drawCircle(ink, 4.5.dp.toPx(), Offset(center.x, center.y + 9.dp.toPx() - 17.dp.toPx() * out))
            }
            Tip.Pinch -> {
                val far = 5.dp.toPx() + 10.dp.toPx() * out
                val d = Offset(far, -far)
                drawLine(soft, center - d, center + d, 1.6.dp.toPx(), StrokeCap.Round, alpha = 0.5f)
                drawCircle(lit, 5.dp.toPx(), center + d)
                drawCircle(lit, 5.dp.toPx(), center - d)
            }
        }
    }
}
