package dev.rexile.ui

import android.text.format.DateFormat
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.Choice
import dev.rexile.core.Program
import dev.rexile.core.Programs
import dev.rexile.core.Question
import dev.rexile.term.Fonts
import java.util.Locale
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

/** A picture of a screen. Its text is a part of the picture, so it doesn't grow with the size of the phone's text. */
@Composable
internal fun Pictured(content: @Composable () -> Unit) = CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f), content = content)

private enum class Scene { Away, Asked, Answered }

private val agent: Program by lazy { Programs.named("Claude Code") }
private val asked = Question("May I run the tests?", listOf("npm test"), listOf(Choice(1, "Yes", selected = true), Choice(2, "No")))

/**
 * What the app is for, in two taps: an agent needs something while the phone lies there, and gets it, from the
 * notification or from its terminal. Nothing here reaches a real computer.
 */
@Composable
internal fun TryStep(c: Controller, s: Setup) {
    var scene by rememberSaveable { mutableStateOf(Scene.Away) }
    var picked by rememberSaveable { mutableIntStateOf(0) }
    var over by rememberSaveable { mutableStateOf(false) }
    val yes = picked == 1
    val given = asked.choices.firstOrNull { it.number == picked }
    val feel = LocalFeel.current
    val guide = LocalGuide.current
    val moving = animated()
    val room = roomHeight()
    val scale = LocalDensity.current.fontScale
    val compact = room < 680.dp || scale > 1.25f
    // The answer is seen to have been taken before things go on.
    LaunchedEffect(picked) { if (picked != 0 && scene != Scene.Answered) { if (moving) delay(720); scene = Scene.Answered } }
    Feels(SetupStep.Try, if (over) (if (yes) Mood.Happy else Mood.Calm) else if (scene == Scene.Away) Mood.Curious else Mood.Calm, if (over) Offset.Zero else Offset(0.15f, 1f))
    LaunchedEffect(over) { if (over && moving) { delay(420); guide?.petting?.bounce?.hop(0.2f) } }
    StepPage(
        when (scene) {
            Scene.Away -> if (compact) "Try a reply" else "Answer from anywhere"
            Scene.Asked -> "Check the command"
            Scene.Answered -> if (yes) "Your agent carries on" else "You have the last word"
        },
        when (scene) {
            Scene.Away -> if (compact) "Tap the alert or answer it here." else "Try this demo. Tap the notification to see the terminal, or answer right here."
            Scene.Asked -> "Tap Yes or No to see what happens."
            Scene.Answered -> if (yes) "The tests run on your computer." else "The agent leaves the tests to you."
        },
        actions = {
            BigButton(if (over && !s.tour) "Connect your computer" else "Continue", { s.next(SetupStep.Try) }, Modifier.fillMaxWidth(), main = over, height = 54.dp, quiet = rx.pressed)
            // Its place is kept, so that the button above it doesn't move.
            Box(Modifier.fillMaxWidth().heightIn(min = if (roomHeight() < 680.dp) 0.dp else 50.dp)) {
                androidx.compose.animation.AnimatedVisibility(over, Modifier.fillMaxWidth(), enter = if (moving) fadeIn() else EnterTransition.None, exit = if (moving) fadeOut() else ExitTransition.None) { Column { SideButton("Play it again") { over = false; picked = 0; scene = Scene.Away } } }
            }
        },
    ) {
        val shape = RoundedCornerShape(34.dp)
        // As tall as the rest of the step leaves it.
        val small = room < 720.dp || compact
        val height = when {
            compact -> (room - 390.dp).coerceIn(206.dp, 254.dp)
            small -> (room - 336.dp).coerceIn(290.dp, 346.dp)
            else -> (room - 450.dp).coerceIn(352.dp, 460.dp)
        }
        // Where not all of it fits, what there is to tap comes into view.
        val view = remember { BringIntoViewRequester() }
        LaunchedEffect(scene) {
            if (scene != Scene.Answered) {
                if (moving) delay(if (scene == Scene.Away) 550 else 220)
                view.bringIntoView()
            }
        }
        Box(Modifier.bringIntoViewRequester(view).align(Alignment.CenterHorizontally).widthIn(max = 380.dp).fillMaxWidth()
            .height(height + 100.dp * (scale - 1f).coerceAtLeast(0f)).border(1.dp, rx.stroke, shape).padding(5.dp).clip(RoundedCornerShape(29.dp))) {
            AnimatedContent(
                scene != Scene.Away, transitionSpec = {
                    // The terminal opens out of the notification.
                    if (!moving) EnterTransition.None togetherWith ExitTransition.None using null
                    else if (targetState) (fadeIn(tween(200)) + scaleIn(spring(0.86f, 380f), 0.86f, TransformOrigin(0.5f, 0.42f))) togetherWith (fadeOut(tween(160)) + scaleOut(tween(260), 1.05f))
                    else fadeIn(tween(260)) togetherWith fadeOut(tween(160))
                }, label = "scene",
            ) { open ->
                if (!open) AwayScene(compact, small, given, onOpen = { feel(Feel.Key); scene = Scene.Asked }) { feel(Feel.Confirm); picked = it }
                else AgentScene(c, compact, scene == Scene.Answered, given, over, onAnswer = { feel(Feel.Confirm); picked = it.number }, onOver = { over = true })
            }
        }
    }
}

@Composable
private fun AwayScene(compact: Boolean, small: Boolean, given: Choice?, onOpen: () -> Unit, onAnswer: (Int) -> Unit) {
    val moving = animated()
    var arrived by remember { mutableStateOf(!moving) }
    LaunchedEffect(moving) { if (moving) delay(450); arrived = true }
    Box(Modifier.fillMaxSize()) {
        Aurora(rx.isDark, Modifier.fillMaxSize(), moving = false)
        val ink = if (rx.isDark) Color.White else Color(0xFF1B1B2F)
        if (!compact) Pictured { Column(Modifier.fillMaxWidth().padding(top = if (small) 12.dp else 38.dp).clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
            val now = remember { java.util.Date() }
            val context = LocalContext.current
            Text(remember { DateFormat.getTimeFormat(context).format(now).substringBefore(' ') }, color = ink, style = MaterialTheme.typography.displayLarge.copy(fontSize = 60.sp, lineHeight = 64.sp))
            Text(remember { java.text.SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.ENGLISH, "EEEEdMMMM"), Locale.ENGLISH).format(now) }, color = ink.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp))
        } }
        androidx.compose.animation.AnimatedVisibility(
            arrived, Modifier.align(if (compact) Alignment.Center else Alignment.TopCenter).padding(top = if (compact) 0.dp else if (small) 94.dp else 150.dp),
            enter = if (moving) slideInVertically(spring(0.7f, 260f)) { -it } + fadeIn(tween(160)) + scaleIn(spring(0.7f, 260f), 0.9f) else EnterTransition.None,
        ) {
            Box(Modifier.padding(12.dp).beckon(24.dp, rx.accent, 700)) {
                Alert("Claude Code needs you", asked.ask, given, onOpen = onOpen, onAnswer = onAnswer)
            }
        }
    }
}

/** A notification as Rexile sends it, with the answers under it. After one of them it says which. */
@Composable
internal fun Alert(title: String, text: String, given: Choice?, modifier: Modifier = Modifier, onOpen: (() -> Unit)? = null, onAnswer: ((Int) -> Unit)? = null) {
    val source = remember { MutableInteractionSource() }
    val still = !animated()
    val large = LocalDensity.current.fontScale > 1.25f
    Floating(modifier.springy(source, 0.97f), RoundedCornerShape(24.dp), elevation = 12.dp) {
        Column(Modifier.fillMaxWidth().then(if (onOpen != null) Modifier.clickable(source, null, given == null, role = Role.Button, onClickLabel = "Open the agent’s terminal", onClick = onOpen) else Modifier).padding(top = 13.dp, bottom = 7.dp)) {
            Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!large) ProgramTile(agent, 40.dp, behind = rx.raised)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(text, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                }
                if (!large) Text("now", Modifier.align(Alignment.Top).padding(top = 1.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary)
            }
            AnimatedContent(
                given, Modifier.padding(top = 5.dp, start = if (large) 8.dp else 58.dp).fillMaxWidth().height(44.dp), contentAlignment = Alignment.CenterStart, label = "answered",
                transitionSpec = { if (still) EnterTransition.None togetherWith ExitTransition.None else (fadeIn(tween(160, 40)) + scaleIn(spring(0.62f, 520f), 0.9f, TransformOrigin(0f, 0.5f))) togetherWith fadeOut(tween(90)) },
            ) { done ->
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    if (done != null) {
                        var drawn by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { drawn = true }
                        Tick(drawn, 17.dp, rx.success, Modifier.padding(start = 8.dp))
                        Text(done.label, Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelLarge, color = rx.success)
                    } else asked.choices.forEach { choice ->
                        val press = remember { MutableInteractionSource() }
                        Box(
                            Modifier.springy(press, 0.92f).clip(CircleShape).then(if (onAnswer != null) Modifier.clickable(press, LocalIndication.current, enabled = given == null, role = Role.Button) { onAnswer(choice.number) } else Modifier).heightIn(min = 44.dp).widthIn(min = 60.dp).padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text(choice.label, style = MaterialTheme.typography.labelLarge, color = rx.accent) }
                    }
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
private fun AgentScene(c: Controller, small: Boolean, answered: Boolean, given: Choice?, over: Boolean, onAnswer: (Choice) -> Unit, onOver: () -> Unit) {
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
    val said = buildAnnotatedString { withStyle(SpanStyle(soft)) { append("> fix the checkout test") } }
    val yes = given?.number == 1
    val ending = if (yes) listOf(dot(green, "Ran npm test"), buildAnnotatedString { withStyle(SpanStyle(green)) { append("  ✓ 42 passed") } }, dot(ink, "Done. The checkout works again."))
    else listOf(dot(ink, "Okay, I’ll leave the tests to you."))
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
    Column(Modifier.fillMaxSize().background(Color(t.background))) {
        if (!small) Pictured { Row(Modifier.padding(horizontal = 14.dp).padding(top = 13.dp, bottom = 11.dp).clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
            ProgramTile(agent, 30.dp, behind = Color(t.background))
            Column(Modifier.padding(start = 10.dp)) {
                Text("Claude Code", color = ink, style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp, lineHeight = 18.sp))
                Text("shop on your computer", color = soft, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal))
            }
        } }
        val mono = TextStyle(fontFamily = font, fontSize = 12.5.sp, lineHeight = 21.sp)
        @Composable fun line(text: AnnotatedString) = Pictured { Text(text, color = ink, style = mono) }
        // As in a terminal, what has no room goes out at the top.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds().padding(horizontal = 14.dp).padding(top = if (small) 10.dp else 0.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Column(Modifier.wrapContentHeight(Alignment.Bottom, unbounded = true).heightIn(min = maxHeight)) {
                line(said)
                line(dot(green, "Updated cart.ts"))
                if (!answered) {
                    if (!small) line(dot(Color(t.accent), "Run npm test"))
                    if (!small) Column(Modifier.padding(top = 10.dp).clearAndSetSemantics {}) {
                        line(AnnotatedString(asked.ask))
                        asked.choices.forEach { line(if (it.selected) buildAnnotatedString { withStyle(SpanStyle(Color(t.accent))) { append("❯ ${it.number}. ${it.label}") } } else AnnotatedString("  ${it.number}. ${it.label}")) }
                    }
                } else {
                    ending.forEachIndexed { i, text -> AnimatedVisibility(shown > i, enter = if (moving) fadeIn(tween(160)) + slideInVertically(tween(220, easing = swift)) { it / 3 } else EnterTransition.None) { line(text) } }
                    if (shown < ending.size) Box(Modifier.padding(top = 9.dp, start = 1.dp)) { WorkingDots(soft) }
                }
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(min = if (answered) 74.dp else 118.dp), contentAlignment = Alignment.BottomCenter) {
            androidx.compose.animation.AnimatedVisibility(
                !answered, enter = if (moving) slideInVertically(spring(0.8f, 320f)) { it } + fadeIn(tween(160, 60)) else EnterTransition.None,
                exit = if (moving) slideOutVertically(tween(260, easing = swift)) { it } + fadeOut(tween(200)) else ExitTransition.None,
            ) {
                Floating(Modifier.padding(horizontal = 9.dp).padding(bottom = 9.dp).glow(Unit, rx.warning, 22.dp), RoundedCornerShape(22.dp), elevation = 8.dp) {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                        Row(Modifier.padding(start = 6.dp, top = 2.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Glyphs.Hand, null, Modifier.size(16.dp), tint = rx.warning)
                            Text(asked.ask, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleSmall)
                        }
                        QuestionAbout(asked, Modifier.padding(bottom = 8.dp))
                        AnswerButtons(asked, given, onPick = onAnswer)
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(over, Modifier.padding(bottom = 16.dp), enter = if (moving) fadeIn(tween(220)) + scaleIn(spring(0.6f, Spring.StiffnessMediumLow), 0.7f) else EnterTransition.None, exit = if (moving) fadeOut() else ExitTransition.None) {
                Row(Modifier.clip(CircleShape).background(ink.copy(alpha = 0.1f)).padding(start = 7.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    // The dinosaur comes down here for it.
                    Box(Modifier.padding(vertical = 5.dp).size(38.dp).then(if (over) Modifier.nest(SetupStep.Try) else Modifier))
                    Text("Nicely done", Modifier.padding(start = 9.dp), color = ink, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}
