package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.rexile.core.*
import kotlinx.coroutines.delay

/** What someone did with the questions in the terminals on screen. It outlives a look at the next pane. */
internal object Asks {
    /** Folded away, by the time of the status they came with, so that the next question shows itself again. */
    private val folded = mutableStateMapOf<String, Long>()

    /** The terminals whose answers are on screen as buttons. */
    private val open = mutableStateMapOf<String, Int>()

    private fun key(hub: HostHub, blockId: String) = "${hub.host.id}/$blockId"
    fun folded(hub: HostHub, blockId: String, s: ProgramStatus) = folded[key(hub, blockId)] == s.updatedAt
    fun fold(hub: HostHub, blockId: String, s: ProgramStatus, on: Boolean) { if (on) folded[key(hub, blockId)] = s.updatedAt else folded -= key(hub, blockId) }
    fun answers(hub: HostHub, blockId: String) = key(hub, blockId) in open

    /** Counts, because a pane can be on two screens for a moment. */
    fun shown(hub: HostHub, blockId: String, by: Int) {
        val k = key(hub, blockId)
        val n = (open[k] ?: 0) + by
        if (n > 0) open[k] = n else open -= k
    }
}

/** The question on a live terminal, and whether the search for one is over. It's read again each time that the output settles. */
@Composable
private fun rememberLiveQuestion(session: TerminalSession, status: ProgramStatus?): Pair<Question?, Boolean> {
    val hub = session.hub
    val asking = status?.state == ActivityState.Blocked && status.kind != "auth"
    var q by remember(session, status) { mutableStateOf(if (asking) Answers.known(hub, session.blockId, status) else null) }
    var looked by remember(session, status) { mutableStateOf(!asking) }
    if (asking) VisibleEffect(session, status) {
        // The status can arrive ahead of the screen that goes with it.
        for (wait in longArrayOf(0, 300, 900)) {
            delay(wait)
            val now = Answers.read(hub, session.sessionId, session.blockId, session)
            if (now != null || wait == 900L) q = now
            if (q != null) break
        }
        looked = true
        session.output.whenQuiet(quietMs = 160, maxMs = 1_500) {
            q = Answers.read(hub, session.sessionId, session.blockId, session)
            // A program that draws all the time while it waits is read about once a second and no more.
            delay(700)
        }
    }
    return q to looked
}

private enum class AskStage { None, Pill, Card }

private class Asking(val stage: AskStage, val status: ProgramStatus?, val ask: String, val q: Question?, val keys: List<Suggestion>, val answering: Answering?, val looked: Boolean) {
    /** The same question keeps its place while the mark on its answers moves. */
    val key = Triple(stage, q?.let { it.ask to it.choices.map(Choice::label) }, status?.updatedAt)
}

/**
 * What the program in a terminal asks, with its answers as buttons, at the foot of that terminal. The terminal shows what
 * it's about, so this has only the question in a line. A swipe down or a tap on it folds it to a pill. With [tight]
 * there's little room and the answers share lines, and when it's [cramped] only the pill fits until [onRoom] has made some. [press] sends a key of the [keys] that stand in for answers nobody
 * could read, and [onWrite] opens the composer for an answer that has to be written.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AskFoot(c: Controller, session: TerminalSession, status: ProgramStatus?, keys: List<Suggestion>, tight: Boolean, cramped: Boolean, hidden: Boolean, modifier: Modifier = Modifier, onRoom: () -> Unit, press: (Suggestion) -> Unit, onWrite: () -> Unit) {
    val hub = session.hub
    // Recheck the current frame on returning from history, even if the agent hasn't redrawn.
    val (q, looked) = rememberLiveQuestion(session, status?.takeUnless { hidden && it.inferred })
    val asking = status?.state == ActivityState.Blocked && !hidden
    val same = q?.let { it.ask to it.choices.map(Choice::label) }
    val answering = remember(session, status, same) { Answering(c, hub, session.sessionId, session.blockId, status, session) }
    val stage = if (!asking) AskStage.None else if (cramped || Asks.folded(hub, session.blockId, status)) AskStage.Pill else AskStage.Card
    val shortcuts = if (q == null && looked && status != null && !status.inferred && status.kind != "auth") keys else emptyList()
    val now = Asking(stage, status, status?.message ?: q?.ask ?: blockedText(status).orEmpty(), q, shortcuts, answering, looked)
    if (stage == AskStage.Card && q != null) DisposableEffect(session) {
        Asks.shown(hub, session.blockId, 1)
        onDispose { Asks.shown(hub, session.blockId, -1) }
    }
    val feel = LocalFeel.current
    val still = !animated()
    // A program can go on within a few frames, and the tick stays long enough to be seen.
    var answered by remember(session) { mutableStateOf<Asking?>(null) }
    LaunchedEffect(answered) { if (answered != null) { delay(850); answered = null } }
    fun fold(on: Boolean) { status?.let { Asks.fold(hub, session.blockId, it, on) } }
    AnimatedContent(
        answered?.takeIf { !asking && !hidden } ?: now, modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter, contentKey = { it.key }, label = "question", transitionSpec = {
            if (still) EnterTransition.None togetherWith ExitTransition.None using SizeTransform(false) { _, _ -> snap() }
            else {
                val foot = TransformOrigin(0.5f, 1f)
                (slideInVertically(spring(0.8f, 420f)) { it / 3 } + scaleIn(spring(0.76f, 460f), 0.92f, foot) + fadeIn(tween(150, 30))) togetherWith
                    (slideOutVertically(tween(200, easing = swift)) { it / 3 } + scaleOut(tween(200, easing = swift), 0.94f, foot) + fadeOut(tween(110))) using SizeTransform(false) { _, _ -> Motion.size() }
            }
        },
    ) { a ->
        when (a.stage) {
            AskStage.None -> Spacer(Modifier.fillMaxWidth())
            AskStage.Pill -> AskPill(a.ask, a.q?.choices?.size) { feel(Feel.Tick); fold(false); if (cramped) onRoom() }
            AskStage.Card -> AskCard(a, tight, { shortcut ->
                // A fading card still receives taps during the transition to the next question.
                if (a.status == status && a.key == now.key && shortcut in shortcuts) press(shortcut)
            }, { if (a.key == now.key) { feel(Feel.Tick); fold(true) } }) { choice ->
                if (a.status == status && a.key == now.key) a.q?.let { answered = a; a.answering?.give(it, choice, feel, onWrite) }
            }
        }
    }
}

@Composable
private fun AskPill(ask: String, answers: Int?, onOpen: () -> Unit) = Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
    val source = remember { MutableInteractionSource() }
    Surface(
        Modifier.springy(source, 0.96f).widthIn(max = 460.dp).pointerInput(Unit) {
            val far = 12.dp.toPx()
            var pull = 0f
            detectVerticalDragGestures({ pull = 0f }, { if (pull < -far) onOpen() }) { change, d -> change.consume(); pull += d }
        }, CircleShape, rx.raised, contentColor = rx.content, shadowElevation = 5.dp, border = BorderStroke(1.dp, rx.warning.copy(alpha = 0.4f)),
    ) {
        Row(Modifier.clickable(source, LocalIndication.current, role = Role.Button, onClickLabel = "Show the answers", onClick = onOpen).heightIn(min = 40.dp).padding(start = 13.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Hand, "Waiting on you", Modifier.size(15.dp), tint = rx.warning)
            Text(ask, Modifier.weight(1f, fill = false).padding(start = 9.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (answers != null) Text(count(answers, "answer"), Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1)
            Icon(Glyphs.ChevronUp, null, Modifier.padding(start = 6.dp).size(16.dp), tint = rx.secondary)
        }
    }
}

@Composable
private fun AskCard(a: Asking, tight: Boolean, press: (Suggestion) -> Unit, onFold: () -> Unit, onPick: (Choice) -> Unit) {
    // The card follows the finger that folds it, or springs back.
    var pull by remember { mutableFloatStateOf(0f) }
    var held by remember { mutableStateOf(false) }
    val sag = animateFloatAsState(pull, if (held) snap() else moving(spring(0.62f, 480f)), label = "sag")
    val feel = LocalFeel.current
    val folding by rememberUpdatedState(onFold)
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(top = 4.dp, bottom = 5.dp), contentAlignment = Alignment.Center) {
        Surface(
            Modifier.widthIn(max = 620.dp).fillMaxWidth().graphicsLayer { translationY = sag.value }.glow(a.key, rx.warning, 24.dp).pointerInput(Unit) {
                val far = 26.dp.toPx()
                var by = 0f
                fun end(done: Boolean) { held = false; pull = 0f; if (done && by > far) folding() }
                detectVerticalDragGestures({ by = 0f; held = true }, { end(true) }, { end(false) }) { change, d ->
                    change.consume()
                    if (by <= far && by + d > far) feel(Feel.Tick)
                    by += d
                    pull = if (by > 0) by * 0.7f else by * 0.12f
                }
            },
            RoundedCornerShape(24.dp), rx.raised, contentColor = rx.content, shadowElevation = 8.dp, border = BorderStroke(1.dp, rx.warning.copy(alpha = if (rx.isDark) 0.34f else 0.5f)),
        ) {
            Column(Modifier.padding(start = 7.dp, end = 7.dp, bottom = 7.dp)) {
                val source = remember { MutableInteractionSource() }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(source, null, onClickLabel = "Fold the question away", role = Role.Button, onClick = onFold).heightIn(min = 44.dp).padding(start = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Glyphs.Hand, "Waiting on you", Modifier.ring(a.key, first = true).size(17.dp), tint = rx.warning)
                    Text(
                        a.ask, Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.titleSmall, maxLines = if (tight) 1 else 2, overflow = TextOverflow.Ellipsis,
                    )
                    Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { Icon(Glyphs.ChevronDown, null, Modifier.springy(source, 0.8f).size(18.dp), tint = rx.secondary) }
                }
                val q = a.q
                val given = a.answering?.given
                Column(Modifier.heightIn(max = if (tight) 146.dp else 380.dp).verticalScroll(rememberScrollState())) {
                    if (q != null) {
                        if (tight && given == null) QuickAnswers(q, onPick) else AnswerButtons(q, given, onPick = onPick)
                    } else if (a.keys.isNotEmpty()) AnswerKeys(a.keys, tight, press)
                    else if (a.looked) Text("Respond directly in the terminal", Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                    else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { repeat(3) { Skeleton(Modifier.weight(1f).height(46.dp), 16.dp) } }
                }
            }
        }
    }
}

/** The answers next to each other, for where a keyboard has taken the room. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickAnswers(q: Question, onPick: (Choice) -> Unit) = FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    q.choices.forEach { c ->
        val source = remember(c.number) { MutableInteractionSource() }
        val ink = if (c.selected) rx.page else rx.content
        Row(
            Modifier.springy(source, 0.95f).heightIn(min = 44.dp).clip(RoundedCornerShape(17.dp)).background(if (c.selected) rx.content else rx.control)
                .clickable(source, null, role = Role.Button) { onPick(c) }.padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${c.number}", Modifier.padding(end = 9.dp), style = MaterialTheme.typography.labelLarge.copy(fontFamily = LocalMono.current), color = ink.copy(alpha = 0.55f))
            Text(c.label, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (c.writes) Icon(Glyphs.Compose, null, Modifier.padding(start = 8.dp).size(15.dp), tint = ink.copy(alpha = 0.6f))
        }
    }
}

/** The keys that this program documents for its questions, for when the answers can't be read from its screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnswerKeys(keys: List<Suggestion>, tight: Boolean, press: (Suggestion) -> Unit) = FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxLines = if (tight) 2 else 3) {
    val feel = LocalFeel.current
    keys.forEach { k ->
        val source = remember(k) { MutableInteractionSource() }
        Row(
            Modifier.weight(1f).widthIn(min = if (k.note != null) 96.dp else 52.dp).springy(source, 0.94f).height(46.dp).clip(RoundedCornerShape(16.dp)).background(rx.control)
                .clickable(source, LocalIndication.current, role = Role.Button) { feel(Feel.Key); press(k) }.padding(horizontal = 10.dp).semantics(mergeDescendants = true) {},
            Arrangement.Center, Alignment.CenterVertically,
        ) {
            Text(k.label, style = MaterialTheme.typography.labelLarge, color = rx.content, maxLines = 1, softWrap = false)
            if (k.note != null) Text(k.note, Modifier.padding(start = 7.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** What an agent is asking, in words. */
fun blockedText(s: ProgramStatus?): String? = s?.takeIf { it.state == ActivityState.Blocked }?.let { it.message ?: it.title ?: activityLabel(it.state, it.kind) }
