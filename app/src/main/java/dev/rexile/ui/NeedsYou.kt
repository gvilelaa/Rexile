package dev.rexile.ui

import android.os.SystemClock
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** An agent that waits for someone, or that failed. */
@Immutable
internal data class Ask(val hub: HostHub, val s: SessionView, val row: TabRow, val status: ProgramStatus, val blockId: String, val several: Boolean) {
    val key get() = "a:${hub.host.id}:$blockId"
    val failed get() = status.state == ActivityState.Error
    val where get() = listOfNotNull(s.label.ifEmpty { "Session" }, hub.host.name.takeIf { several }).joinToString(" · ")
    val message get() = status.message ?: status.title?.takeIf { it != row.title } ?: activityLabel(status.state, status.kind)
}

/**
 * Who waits for an answer, the one that has waited longest first. A new one goes to the end, so that nothing moves
 * under a finger that's about to answer. Failures come after them.
 */
internal fun asks(states: List<SessionRows>, generated: Boolean, several: Boolean): List<Ask> = states.flatMap { (hub, st, sessions) ->
    sessions.flatMap { (s, tabs) ->
        tabs.filter { it.state == ActivityState.Blocked || it.state == ActivityState.Error }.flatMap { row ->
            row.tab.panes.mapNotNull { p ->
                val status = st.blocks[p.blockId]?.status?.takeIf { it.state == ActivityState.Blocked || it.state == ActivityState.Error } ?: return@mapNotNull null
                Ask(hub, s, if (row.tab.panes.size == 1) row else TabRow(row.tab, st, generated, p.blockId), status, p.blockId, several)
            }
        }
    }
}.sortedWith(compareBy({ it.failed }, { it.status.updatedAt }))

/** The failures that were put aside, wherever that was done, until they say something new. */
private val aside = mutableStateMapOf<String, Long>()

/** What a screen keeps about the agents that wait: which one is open, and those just answered. */
@Stable
internal class AskDesk(private val scope: CoroutineScope) {
    /** The one that someone opened. Without a choice it's the first. */
    var open by mutableStateOf<String?>(null)
    var all by mutableStateOf(false)
    private val held = mutableStateListOf<Ask>()

    fun dismiss(a: Ask) { aside[a.key] = a.status.updatedAt }

    /** Keeps an answered one in its place until it has said so, however fast the agent goes on. */
    fun hold(a: Ask) {
        held += a
        scope.launch { delay(1_150); held -= a }
    }

    fun shown(now: List<Ask>): List<Ask> {
        val rest = now.filter { a -> aside[a.key] != a.status.updatedAt && held.none { it.key == a.key } }
        return if (held.isEmpty()) rest else (held + rest).sortedWith(compareBy({ it.failed }, { it.status.updatedAt }))
    }
}

/**
 * An agent's question with its answers, so that nobody has to open a terminal for it. A closed one is a line that opens.
 * [large] is for a tablet, where there's room for all of what it's about.
 */
@Composable
internal fun AskCard(c: Controller, a: Ask, open: Boolean, time: String, desk: AskDesk, modifier: Modifier = Modifier, large: Boolean = false) {
    if (a.failed) return FailedCard(c, a, time, { desk.dismiss(a) }, modifier)
    val shape = RoundedCornerShape(26.dp)
    val source = remember { MutableInteractionSource() }
    val enter = { c.open(a.hub, a.s.id, a.blockId) }
    // One that was there when the screen opened doesn't call out.
    val born = remember { SystemClock.uptimeMillis() }
    val fresh = remember(a.status) { SystemClock.uptimeMillis() - born > 50 || System.currentTimeMillis() - a.status.updatedAt < 8_000 }
    Column(
        modifier.fillMaxWidth().glow(a.status.takeIf { fresh }, rx.warning, 26.dp).play(a.status, spring(0.7f, 420f), fresh, first = true) { k -> scaleX = 0.95f + 0.05f * k; scaleY = scaleX }
            .clip(shape).background(rx.raised).border(1.dp, rx.warning.copy(alpha = if (open) 0.42f else 0.2f), shape),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(source, LocalIndication.current, onClickLabel = if (open) "Open the terminal" else "Show the question") { if (open) enter() else desk.open = a.key }
                .heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = if (open) 6.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProgramTile(a.row.program, if (large) 40.dp else 36.dp, modifier = Modifier.springy(source, 0.88f).landing("card:${a.blockId}"), behind = rx.raised)
            Column(Modifier.padding(start = 13.dp).weight(1f)) {
                Text(a.row.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (open) a.where else a.message, style = MaterialTheme.typography.bodySmall, color = if (open) rx.secondary else rx.warning, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (time.isNotEmpty()) Text(time, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary)
            StatusMark(ActivityState.Blocked, Modifier.padding(horizontal = 8.dp), size = 26.dp)
        }
        if (open) OpenAsk(c, a, enter, desk, large)
    }
}

@Composable
private fun OpenAsk(c: Controller, a: Ask, enter: () -> Unit, desk: AskDesk, large: Boolean) {
    val feel = LocalFeel.current
    val q = rememberQuestion(a.hub, a.s.id, a.blockId, a.status)
    val answering = rememberAnswering(c, a.hub, a.s.id, a.blockId, a.status)
    val link by a.hub.watch { it.link }
    // Reading its screen takes a moment. Until then there's no telling whether it can be answered here.
    var read by remember(a.status) { mutableStateOf(false) }
    LaunchedEffect(a.status) { delay(1_500); read = true }
    // A question can slide in under a finger that was after the one before it.
    val since = remember(q) { SystemClock.uptimeMillis() }
    Column(Modifier.play(Unit, androidx.compose.animation.core.tween(220, easing = swift), first = true) { k -> alpha = k }.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        Text(
            q?.ask ?: a.message, Modifier.padding(top = 2.dp, bottom = 12.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite },
            style = if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge, maxLines = 6, overflow = TextOverflow.Ellipsis,
        )
        when {
            q != null -> {
                val reading = rememberReading(q)
                // It wants approval for something that its screen doesn't show in full, so that's for the terminal.
                val blind = q.about.isEmpty() && a.status.kind != "question"
                if (blind && a.message != q.ask) Text(a.message, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                QuestionAbout(q, Modifier.padding(bottom = 14.dp), if (large) 12 else 6, reading)
                if (blind && answering.given == null) BigButton("Read it in the terminal", enter, Modifier.fillMaxWidth().padding(bottom = 6.dp), Glyphs.Terminal, height = 46.dp)
                val shown = if (blind) q.copy(choices = q.choices.filter { it.declines }.map { it.copy(selected = false) }) else q
                if (link == LinkState.Online || answering.given != null) AnswerButtons(shown, answering.given, reading = reading) { choice ->
                    if (SystemClock.uptimeMillis() - since < 350) return@AnswerButtons
                    desk.hold(a)
                    answering.give(q, choice, feel) { enter() }
                } else OutOfReach(a.hub.host.name)
            }
            link != LinkState.Online -> OutOfReach(a.hub.host.name)
            read -> BigButton("Open the terminal", enter, Modifier.fillMaxWidth(), Glyphs.Terminal, height = 48.dp)
            else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { repeat(2) { Skeleton(Modifier.weight(1f).height(46.dp), 23.dp) } }
        }
    }
}

@Composable
private fun OutOfReach(name: String) = Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(16.dp)).background(rx.control).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(Glyphs.Unplug, null, Modifier.size(17.dp), tint = rx.secondary)
    Text("You can answer once $name is back", Modifier.padding(start = 11.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
}

/** An agent that stopped. It can wait, so it doesn't call out, and it can be put aside until it says something new. */
@Composable
private fun FailedCard(c: Controller, a: Ask, time: String, onDismiss: () -> Unit, modifier: Modifier) {
    val source = remember { MutableInteractionSource() }
    val enter = { c.open(a.hub, a.s.id, a.blockId) }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(rx.card).clickable(source, LocalIndication.current, onClickLabel = "Open the terminal", onClick = enter).padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProgramTile(a.row.program, 34.dp, modifier = Modifier.springy(source, 0.88f).landing("card:${a.blockId}"))
        Column(Modifier.padding(start = 14.dp, end = 10.dp).weight(1f)) {
            Text(a.row.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                buildAnnotatedString { append(a.message); if (time.isNotEmpty()) withStyle(SpanStyle(color = rx.tertiary)) { append(" · $time") } },
                Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.danger, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Text("Open", Modifier.springy(source, 0.95f).clip(CircleShape).background(rx.control).padding(horizontal = 15.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp))
        IconTap(Glyphs.Close, "Dismiss", onDismiss, size = 16.dp, tint = rx.tertiary)
    }
}

/** What there is to know at a glance: who needs someone, who works, and otherwise how much there is. */
@Immutable
internal data class Tally(val needs: Int, val failed: Int, val working: Int, val tabs: Int, val sessions: Int) {
    companion object {
        fun of(states: List<SessionRows>): Tally {
            var needs = 0
            var failed = 0
            var working = 0
            for (s in states) for (b in s.state.blocks.values) when (b.status?.state) {
                ActivityState.Blocked -> needs++
                ActivityState.Error -> failed++
                ActivityState.Working -> working++
                else -> {}
            }
            return Tally(needs, failed, working, states.sumOf { h -> h.sessions.sumOf { it.second.size } }, states.sumOf { it.sessions.size })
        }
    }
}

/** The [Tally] in words, each with its mark. A [short] one has only the numbers. */
@Composable
internal fun TallyLine(t: Tally, modifier: Modifier = Modifier, short: Boolean = false) = FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(if (short) 10.dp else 14.dp), itemVerticalAlignment = Alignment.CenterVertically) {
    @Composable
    fun part(state: ActivityState, n: Int, words: String) {
        if (n > 0) Row(Modifier.popIn(), verticalAlignment = Alignment.CenterVertically) {
            StatusMark(state, size = if (short) 17.dp else 19.dp)
            Rolling(if (short) "$n" else "$n $words", n, Modifier.padding(start = 6.dp)) { Text(it, style = MaterialTheme.typography.labelLarge, color = if (state == ActivityState.Blocked) rx.warning else rx.secondary, maxLines = 1) }
        }
    }
    part(ActivityState.Blocked, t.needs, if (t.needs == 1) "needs you" else "need you")
    part(ActivityState.Error, t.failed, "failed")
    part(ActivityState.Working, t.working, "working")
    if (!short && t.needs + t.failed + t.working == 0) Text(
        if (t.tabs == 0) "Nothing open" else "${count(t.tabs, "tab")} in ${count(t.sessions, "session")}", style = MaterialTheme.typography.labelLarge, color = rx.secondary, maxLines = 1,
    )
}
