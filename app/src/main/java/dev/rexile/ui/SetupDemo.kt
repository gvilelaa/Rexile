package dev.rexile.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.rexile.core.Program
import dev.rexile.core.Programs
import dev.rexile.term.Fonts
import dev.rexile.term.TermTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The terminal's own font, once it has loaded. */
@Composable
internal fun terminalFont(c: Controller, name: String): FontFamily {
    val context = LocalContext.current
    val font by produceState<FontFamily>(FontFamily.Monospace, name) {
        value = withContext(Dispatchers.Default) { FontFamily(Fonts.load(context.applicationContext, c.graph.store.fontDir, name).regular) }
    }
    return font
}

/** Text in a picture of a screen. It's part of the picture, so it doesn't grow with the size of the phone's text. */
@Composable
private fun drawn(size: Dp, line: Dp, style: TextStyle = MaterialTheme.typography.bodyMedium) = with(LocalDensity.current) { style.copy(fontSize = size.toSp(), lineHeight = line.toSp()) }

private enum class Scene { Away, Asked, Answered }

private val agent: Program by lazy { Programs.named("Claude Code") }

/**
 * What the app is for, in two taps: an agent needs something while the phone lies there, and gets it. Nothing here
 * reaches a real computer.
 */
@Composable
internal fun TryStep(c: Controller, s: Setup) {
    var scene by rememberSaveable { mutableStateOf(Scene.Away) }
    var yes by rememberSaveable { mutableStateOf(true) }
    var over by rememberSaveable { mutableStateOf(false) }
    val tap = rememberTap(c)
    StepPage(
        when (scene) {
            Scene.Away -> "It calls when it needs you"
            Scene.Asked -> "Answer in a tap"
            Scene.Answered -> if (yes) "And it carries on" else "You have the last word"
        },
        when (scene) {
            Scene.Away -> "An agent on your computer has a question. Tap the notification."
            Scene.Asked -> "The keys suit what's on screen. Tap 1 to let it run the tests."
            Scene.Answered -> "The work never left your computer. That was all it needed from you."
        },
        actions = {
            BigButton(if (over && !s.tour) "Connect your computer" else "Continue", { s.next() }, Modifier.fillMaxWidth(), main = over, height = 54.dp, quiet = rx.pressed)
            // Its place is kept, so that the button above it doesn't move.
            Box(Modifier.fillMaxWidth().height(50.dp)) {
                androidx.compose.animation.AnimatedVisibility(over, Modifier.fillMaxWidth(), enter = fadeIn(), exit = fadeOut()) { Column { SideButton("Play it again") { over = false; scene = Scene.Away } } }
            }
        },
    ) {
        val shape = RoundedCornerShape(34.dp)
        // As tall as the rest of the step leaves it.
        val room = with(LocalDensity.current) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp() }
        val small = room < 720.dp
        // Where not all of it fits, what there is to tap comes into view.
        val view = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
        LaunchedEffect(scene) { delay(if (scene == Scene.Away) 700 else 250); view.bringIntoView() }
        Box(Modifier.bringIntoViewRequester(view).align(Alignment.CenterHorizontally).widthIn(max = 380.dp).fillMaxWidth().height(if (small) 322.dp else (room - 470.dp).coerceIn(344.dp, 460.dp)).border(1.dp, rx.stroke, shape).padding(5.dp).clip(RoundedCornerShape(29.dp))) {
            AnimatedContent(
                scene != Scene.Away, transitionSpec = {
                    // The terminal opens out of the notification.
                    (fadeIn(tween(200)) + scaleIn(spring(0.86f, 380f), 0.86f, androidx.compose.ui.graphics.TransformOrigin(0.5f, 0.42f))) togetherWith (fadeOut(tween(160)) + scaleOut(tween(260), 1.05f))
                }, label = "scene",
            ) { open ->
                if (!open) AwayScene(small) { tap(false); scene = Scene.Asked }
                else AgentScene(c, scene == Scene.Answered, yes, over, onAnswer = { tap(true); yes = it; scene = Scene.Answered }, onOver = { over = true })
            }
        }
    }
}

@Composable
private fun AwayScene(small: Boolean, onOpen: () -> Unit) {
    val moving = animated()
    var arrived by remember { mutableStateOf(!moving) }
    LaunchedEffect(Unit) { delay(650); arrived = true }
    Box(Modifier.fillMaxSize()) {
        Aurora(rx.isDark, Modifier.fillMaxSize(), moving = false)
        val ink = if (rx.isDark) Color.White else Color(0xFF1B1B2F)
        Column(Modifier.fillMaxWidth().padding(top = if (small) 24.dp else 40.dp).clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
            val now = remember { java.util.Date() }
            val context = LocalContext.current
            Text(remember { android.text.format.DateFormat.getTimeFormat(context).format(now).substringBefore(' ') }, color = ink, style = drawn(60.dp, 64.dp, MaterialTheme.typography.displayLarge))
            Text(remember { java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.ENGLISH, "EEEEdMMMM"), java.util.Locale.ENGLISH).format(now) }, color = ink.copy(alpha = 0.8f), style = drawn(15.dp, 20.dp))
        }
        AnimatedVisibility(
            arrived, Modifier.align(Alignment.TopCenter).padding(top = if (small) 146.dp else 176.dp).padding(horizontal = 12.dp),
            enter = if (moving) slideInVertically(spring(0.7f, 260f)) { -it } + fadeIn(tween(160)) + scaleIn(spring(0.7f, 260f), 0.9f) else fadeIn(tween(0)),
        ) {
            val source = remember { MutableInteractionSource() }
            Floating(Modifier.beckon(24.dp, rx.accent, 700).springy(source, 0.96f), RoundedCornerShape(24.dp), elevation = 12.dp) {
                Row(
                    Modifier.fillMaxWidth().clickable(source, null, role = Role.Button, onClickLabel = "Open the agent's terminal", onClick = onOpen).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ProgramTile(agent, 40.dp, behind = rx.raised)
                    Column(Modifier.weight(1f)) {
                        Text("Claude Code needs you", style = drawn(15.dp, 20.dp, MaterialTheme.typography.titleSmall))
                        Text("May I run the tests?", style = drawn(14.dp, 19.dp), color = rx.secondary)
                    }
                    Text("now", Modifier.align(Alignment.Top), style = drawn(12.dp, 18.dp), color = rx.secondary)
                }
            }
        }
    }
}

/** A ring that goes out from something three times, to say that it can be tapped. */
@Composable
private fun Modifier.beckon(corner: Dp, color: Color, after: Long): Modifier {
    val ring = remember { Animatable(0f) }
    if (animated()) LaunchedEffect(Unit) {
        delay(after)
        repeat(3) {
            ring.snapTo(0f)
            ring.animateTo(1f, tween(1_100, easing = swift))
            delay(350)
        }
    }
    return drawBehind {
        val v = ring.value
        if (v == 0f || v == 1f) return@drawBehind
        val out = 12.dp.toPx() * v
        drawRoundRect(color.copy(alpha = 0.75f * (1f - v)), Offset(-out, -out), Size(size.width + out * 2, size.height + out * 2), CornerRadius(corner.toPx() + out), Stroke(2.5.dp.toPx()))
    }
}

@Composable
private fun AgentScene(c: Controller, answered: Boolean, yes: Boolean, over: Boolean, onAnswer: (Boolean) -> Unit, onOver: () -> Unit) {
    val t = LocalTermTheme.current
    val moving = animated()
    val font = terminalFont(c, "JetBrains Mono")
    var shown by remember { mutableIntStateOf(if (over || !moving) Int.MAX_VALUE else 0) }
    val ink = Color(t.foreground)
    val soft = ink.copy(alpha = 0.6f)
    val green = Color(t.ansi[2])
    fun dot(color: Color, text: String) = buildAnnotatedString {
        withStyle(SpanStyle(color)) { append("● ") }
        append(text)
    }
    val start = listOf(
        buildAnnotatedString { withStyle(SpanStyle(soft)) { append("> fix the checkout test") } },
        dot(green, "Updated cart.ts"), dot(Color(t.accent), "Run npm test"),
    )
    val ending = if (yes) listOf(dot(green, "Ran npm test"), buildAnnotatedString { withStyle(SpanStyle(green)) { append("  ✓ 42 passed") } }, dot(ink, "Done. The checkout works again."))
    else listOf(dot(ink, "Okay, I'll leave the tests to you."))
    LaunchedEffect(answered) {
        if (!answered || over) return@LaunchedEffect
        if (moving) {
            shown = 0
            for (i in 1..ending.size) { delay(if (i == 1) 380 else 620); shown = i }
            delay(300)
        }
        shown = Int.MAX_VALUE
        onOver()
    }
    Column(Modifier.fillMaxSize().background(Color(t.background)).padding(horizontal = 14.dp)) {
        Row(Modifier.padding(top = 14.dp, bottom = 12.dp).clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
            ProgramTile(agent, 30.dp, behind = Color(t.background))
            Column(Modifier.padding(start = 10.dp)) {
                Text("Claude Code", color = ink, style = drawn(14.dp, 18.dp, MaterialTheme.typography.titleSmall))
                Text("shop on your computer", color = soft, style = drawn(12.dp, 16.dp))
            }
        }
        val mono = drawn(12.5.dp, 21.dp, TextStyle(fontFamily = font))
        @Composable fun line(text: AnnotatedString) = Text(text, color = ink, style = mono)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            if (!answered) {
                start.forEach { line(it) }
                Column(Modifier.padding(top = 12.dp).fillMaxWidth().border(BorderStroke(1.dp, ink.copy(alpha = 0.25f)), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 10.dp)) {
                    line(AnnotatedString("May I run the tests?"))
                    line(buildAnnotatedString { withStyle(SpanStyle(Color(t.accent))) { append("❯ 1. Yes") } })
                    line(AnnotatedString("  2. Yes, always"))
                    line(AnnotatedString("  3. No"))
                }
            } else {
                start.take(2).forEach { line(it) }
                ending.forEachIndexed { i, text -> AnimatedVisibility(shown > i, enter = fadeIn(tween(160)) + slideInVertically(tween(220, easing = swift)) { it / 3 }) { line(text) } }
                if (shown < ending.size) Box(Modifier.padding(top = 9.dp, start = 1.dp)) { WorkingDots(soft) }
            }
        }
        Box(Modifier.fillMaxWidth().height(70.dp), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedVisibility(!answered, enter = fadeIn(), exit = fadeOut(tween(120)) + scaleOut(tween(160), 0.94f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DemoKey("1", "yes", "1, yes", Modifier.weight(1f).beckon(14.dp, Color(t.accent), 900), t) { onAnswer(true) }
                    DemoKey("2", "always", "2, yes, always", Modifier.weight(1f), t) { onAnswer(true) }
                    DemoKey("3", "no", "3, no", Modifier.weight(1f), t) { onAnswer(false) }
                }
            }
            androidx.compose.animation.AnimatedVisibility(over, enter = fadeIn(tween(220)) + scaleIn(spring(0.6f, Spring.StiffnessMediumLow), 0.7f), exit = fadeOut()) {
                Row(Modifier.clip(CircleShape).background(ink.copy(alpha = 0.1f)).padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Mascot(34.dp, mood = Mood.Happy)
                    Text("Nicely done", Modifier.padding(start = 8.dp), color = ink, style = drawn(14.dp, 20.dp, MaterialTheme.typography.titleSmall))
                }
            }
        }
    }
}

@Composable
private fun DemoKey(key: String, note: String, spoken: String, modifier: Modifier, t: TermTheme, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val ink = Color(t.foreground)
    Row(
        modifier.springy(source, 0.92f).heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp)).background(ink.copy(alpha = 0.12f))
            .clickable(source, null, role = Role.Button, onClick = onClick).clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Text(key, color = ink, style = drawn(16.dp, 20.dp, MaterialTheme.typography.titleMedium))
        Spacer(Modifier.size(6.dp))
        Text(note, color = ink.copy(alpha = 0.65f), style = drawn(13.dp, 18.dp))
    }
}
