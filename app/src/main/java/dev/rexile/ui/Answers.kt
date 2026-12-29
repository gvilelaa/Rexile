package dev.rexile.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.rexile.core.*
import kotlinx.coroutines.delay
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Answers a program without opening its terminal. The words of the answers come from its screen, and it's read again
 * right before the key goes out, so that an answer never lands on another question.
 */
internal object Answers {
    enum class Outcome { Sent, Changed, Away, Unsure }

    private const val BYTES = 9_000
    private val known = object : LinkedHashMap<Pair<String, Long>, Question>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Long>, Question>) = size > 24
    }

    fun known(hub: HostHub, blockId: String, status: ProgramStatus?): Question? = status?.let { synchronized(known) { known["${hub.host.id}/$blockId" to it.updatedAt] } }

    /** What the program there asks right now, if it's a question that a single key answers. */
    suspend fun read(hub: HostHub, sessionId: String, blockId: String): Question? {
        val status = hub.state.value.blocks[blockId]?.status
        val q = hub.previewEnd(sessionId, blockId, BYTES, "text")?.let(Question::read) ?: return null
        if (status != null) synchronized(known) { known["${hub.host.id}/$blockId" to status.updatedAt] = q }
        return q
    }

    /** The keys for [c]. [now] is the question as it was just read, whose mark says where the arrow keys start. */
    fun steps(now: Question, c: Choice, info: BlockInfo?, os: ServerOs): List<Suggestion.Step> {
        when (val key = c.key) {
            null -> {}
            "esc" -> return listOf(Suggestion.Press("escape"))
            else -> return listOf(Suggestion.Type(key))
        }
        val numbers = AgentKeys.of(Programs.find(info).logo, ActivityState.Blocked, os).any { it.label == "1" }
        if (numbers) return listOf(Suggestion.Type("${c.number}"))
        // Without documented keys, the arrows and Return are what every menu has.
        val by = c.number - (now.choices.firstOrNull { it.selected } ?: now.choices.first()).number
        return List(kotlin.math.abs(by)) { Suggestion.Press(if (by > 0) "down" else "up") } + Suggestion.Press("enter")
    }

    suspend fun give(hub: HostHub, sessionId: String, blockId: String, seen: Question, c: Choice): Outcome {
        val st = hub.state.value
        if (st.link != LinkState.Online) return Outcome.Away
        if (st.blocks[blockId]?.status?.state != ActivityState.Blocked) return Outcome.Changed
        val now = read(hub, sessionId, blockId)
        if (!seen.same(now)) return Outcome.Changed
        // Over the connection that the question was read on or not at all. What's typed can wait for the next one, and an
        // answer that waits could land on another question.
        return try {
            if (hub.callNow(keys(sessionId, blockId, steps(now!!, c, st.blocks[blockId], st.os ?: hub.host.os ?: ServerOs.Mac)).map { "client.key" to it })) Outcome.Sent else Outcome.Away
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            Outcome.Unsure
        }
    }

    private fun keys(sessionId: String, blockId: String, steps: List<Suggestion.Step>) = steps.mapNotNull { s ->
        when (s) {
            is Suggestion.Press -> KeyInput.parse(s.key)
            is Suggestion.Type -> KeyInput.text(s.text)
        }
    }.map { key ->
        buildJsonObject {
            put("session_id", sessionId)
            put("block_id", blockId)
            put("key", key.toJson())
        }
    }

    fun send(hub: HostHub, sessionId: String, blockId: String, steps: List<Suggestion.Step>) =
        keys(sessionId, blockId, steps).forEach { key -> hub.type("client.key") { key.forEach { (k, v) -> put(k, v) } } }

    /** Sends a message to a program that waits for one, as if it were pasted, and presses Return. */
    suspend fun say(hub: HostHub, sessionId: String, blockId: String, text: String) {
        if ((hub.state.value.apiRevision ?: 0) >= 69) {
            hub.terminal(sessionId, blockId, "input") { message(text).forEach { (k, v) -> put(k, v) } }
            return
        }
        // An older server only knows the two apart, and the program needs a moment to take the text.
        hub.type("block.event") {
            put("session_id", sessionId)
            put("block_id", blockId)
            put("event", buildJsonObject { put("type", "paste"); put("payload", buildJsonObject { put("text", text) }) })
        }
        delay(if (text.length > 400) 350 else 120)
        send(hub, sessionId, blockId, listOf(Suggestion.Press("enter")))
    }

    internal fun message(text: String) = buildJsonObject {
        putJsonArray("parts") {
            add(buildJsonObject { put("paste", text) })
            add(buildJsonObject { put("key", "enter") })
        }
    }
}

/** The question that a waiting program shows, while this is in view. Null when it waits for something else. */
@Composable
internal fun rememberQuestion(hub: HostHub, sessionId: String, blockId: String, status: ProgramStatus?): Question? {
    val asking = status?.state == ActivityState.Blocked
    var q by remember(hub, blockId, status) { mutableStateOf(if (asking) Answers.known(hub, blockId, status) else null) }
    if (asking) VisibleEffect(hub, sessionId, blockId, status) {
        // The status can arrive ahead of the screen that goes with it.
        for (wait in longArrayOf(0, 300, 900, 2_000)) {
            delay(wait)
            q = Answers.read(hub, sessionId, blockId)
            if (q != null) break
        }
    }
    return q.takeIf { asking }
}

/** Follows an answer from the tap until the program goes on. */
@Stable
internal class Answering(private val c: Controller, private val hub: HostHub, private val sessionId: String, private val blockId: String) {
    /** The answer that was given, until the program has taken it. */
    var given by mutableStateOf<Choice?>(null)
        private set

    fun give(q: Question, choice: Choice, feel: (Feel) -> Unit, onWrite: () -> Unit = { c.open(hub, sessionId, blockId) }) {
        if (given != null) return
        given = choice
        feel(Feel.Confirm)
        c.attempt {
            val out = runCatching { Answers.give(hub, sessionId, blockId, q, choice) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Answers.Outcome.Away }
            when (out) {
                Answers.Outcome.Sent -> {
                    if (choice.writes) onWrite()
                    // The status says when it goes on. A program that says nothing gets its buttons back.
                    delay(6_000)
                }
                Answers.Outcome.Changed -> { feel(Feel.Reject); c.toast("The question changed. Take another look.") }
                Answers.Outcome.Away -> { feel(Feel.Reject); c.toast("${hub.host.name} is out of reach. Nothing was sent.") }
                Answers.Outcome.Unsure -> { feel(Feel.Reject); c.toast("${hub.host.name} didn’t confirm the answer. Open the terminal to check.") }
            }
            given = null
        }
    }
}

@Composable
internal fun rememberAnswering(c: Controller, hub: HostHub, sessionId: String, blockId: String, status: ProgramStatus?): Answering =
    remember(hub, sessionId, blockId, status) { Answering(c, hub, sessionId, blockId) }

/** Whether someone has all of what a question is about in front of them. Nobody should approve the half that shows. */
@Stable
internal class Reading {
    var cut by mutableStateOf(false)
    var all by mutableStateOf(false)
    val done get() = all || !cut
}

/** Whether it wants approval for something that its screen doesn't show, as far as it could be read. [kind] is the status's. */
internal fun Question.blind(kind: String?) = about.isEmpty() && kind != "question"

/** Only what turns it down, for where nobody can see what the rest would approve. */
internal fun Question.refusals() = copy(choices = choices.filter { it.declines }.map { it.copy(selected = false) })

@Composable
internal fun rememberReading(q: Question?): Reading = remember(q?.about) { Reading() }

/** What the program wants to do, as it would look in a terminal. With a [reading], what doesn't fit in [lines] opens at a tap. */
@Composable
internal fun QuestionAbout(q: Question, modifier: Modifier = Modifier, lines: Int = 4, reading: Reading? = null) {
    if (q.about.isEmpty()) return
    // A heading such as "Bash command" says what kind of thing follows.
    val head = q.about.first().takeIf { q.about.size > 1 }
    val rest = if (head != null) q.about.drop(1) else q.about
    Column(modifier.fillMaxWidth()) {
        if (head != null) Text(head, Modifier.padding(bottom = 5.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(rx.well)) {
            Text(
                rest.joinToString("\n"), Modifier.padding(horizontal = 12.dp, vertical = 9.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalMono.current), color = rx.content,
                maxLines = if (reading?.all == true) Int.MAX_VALUE else lines, overflow = TextOverflow.Ellipsis, onTextLayout = { if (reading != null && !reading.all) reading.cut = it.hasVisualOverflow },
            )
            if (reading?.done == false) Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { reading.all = true }.heightIn(min = 44.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Show all of it", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = rx.accent)
                Icon(Glyphs.ChevronDown, null, Modifier.size(16.dp), tint = rx.accent)
            }
        }
    }
}

/**
 * The answers as buttons, in the program's own words. Until all of what they're for has been shown, only the ones that
 * turn it down are sent, and any other opens the rest of it first. The first one that it proposes is the solid one. Short ones share
 * a row, and the rest take a line each. After a tap it says what was answered until the program goes on.
 */
@Composable
internal fun AnswerButtons(q: Question, given: Choice?, modifier: Modifier = Modifier, quiet: Color = rx.control, reading: Reading? = null, onPick: (Choice) -> Unit) {
    val still = !animated()
    AnimatedContent(
        given, modifier.fillMaxWidth(), label = "answer", transitionSpec = {
            if (still) EnterTransition.None togetherWith ExitTransition.None using null
            else (fadeIn(tween(160, 40)) + scaleIn(spring(0.62f, 520f), 0.9f)) togetherWith fadeOut(tween(90))
        },
    ) { done ->
        if (done != null) return@AnimatedContent Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(CircleShape).background(rx.successSoft).padding(horizontal = 18.dp), Arrangement.Center, Alignment.CenterVertically) {
            var drawn by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { drawn = true }
            Tick(drawn, 17.dp, rx.success)
            Text(done.label, Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelLarge, color = rx.success, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val pick = { c: Choice -> if (reading?.done == false && !c.declines) reading.all = true else onPick(c) }
        val short = q.choices.size <= 3 && q.choices.all { it.label.length <= 9 && it.detail == null }
        if (short) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { q.choices.forEach { AnswerButton(it, it.selected, quiet, Modifier.weight(1f), true) { pick(it) } } }
        else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { q.choices.forEach { AnswerButton(it, it.selected, quiet, Modifier.fillMaxWidth(), false) { pick(it) } } }
    }
}

@Composable
private fun AnswerButton(c: Choice, main: Boolean, quiet: Color, modifier: Modifier, centered: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val ink = if (main) rx.page else rx.content
    Row(
        modifier.springy(source, 0.97f).heightIn(min = 46.dp).clip(RoundedCornerShape(if (centered) 23.dp else 16.dp)).background(if (main) rx.content else quiet)
            .clickable(source, null, role = Role.Button, onClick = onClick).padding(horizontal = if (centered) 12.dp else 14.dp, vertical = 9.dp),
        if (centered) Arrangement.Center else Arrangement.Start, Alignment.CenterVertically,
    ) {
        if (!centered) Text("${c.number}", Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelLarge.copy(fontFamily = LocalMono.current), color = ink.copy(alpha = 0.55f))
        Column(if (centered) Modifier else Modifier.weight(1f)) {
            Text(c.label, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = if (centered) 1 else 3, overflow = TextOverflow.Ellipsis)
            if (c.detail != null) Text(c.detail, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = ink.copy(alpha = 0.65f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (c.writes) Icon(Glyphs.Compose, null, Modifier.padding(start = 10.dp).size(16.dp), tint = ink.copy(alpha = 0.6f))
    }
}
