package dev.rexile

import dev.rexile.core.*
import kotlinx.serialization.json.*

/** An answer as a button of an alert, in as few words as say what it does. */
internal data class AnswerButton(val choice: Choice, val label: String)

/**
 * A question as an alert can ask it. Android has room for three buttons and a few lines, and an approval can run a
 * command on someone's computer. So a button that approves is only there when the alert shows all of what it's for.
 * Android cuts an alert off after ten lines, and [width] is how many letters surely fit in one.
 */
internal class AlertQuestion(val question: Question, kind: String?, width: Int = 32) {
    /** A question with a choice of answers, rather than something to approve. */
    val free = kind == "question"

    /** What it's about, without a heading that says no more than the font does, or that only names a step. */
    val about: List<String> = question.about.let { if (it.size > 1 && it[0].endsWith("command", ignoreCase = true) || free && it.size == 1 && it[0].startsWith("☐")) it.drop(1) else it }

    /** Whether all of what it's about is in the alert. */
    val whole = about.sumOf { (it.length + width - 1) / width } <= LINES && question.ask.length <= width * 4

    /** It wants approval for something that isn't in what was read of its screen. */
    val blind = question.about.isEmpty() && !free

    val buttons: List<AnswerButton>

    /** The answers in full, when the buttons leave out something about them that matters here. */
    val legend: List<String>

    /** Whether there's more to it than the buttons can do, so that the alert offers to open the terminal. */
    val more: Boolean

    init {
        val answers = question.choices.filter { !it.writes || it.declines }
        val offered = if (whole && !blind) answers else answers.filter { it.declines }
        val no = offered.lastOrNull { it.declines }
        // The one that the program proposes comes first in line for a button, and "No" always gets one.
        val picked = (listOfNotNull(no) + (offered - setOfNotNull(no)).sortedBy { if (it.selected) 0 else it.number }).take(BUTTONS).sortedBy { it.number }
        val short = picked.map { shorten(it) }
        buttons = picked.mapIndexed { i, c -> AnswerButton(c, if (short.count { it.first == short[i].first } == 1) short[i].first else cut("${c.number}. ${c.label}")) }
        more = buttons.size < BUTTONS && (picked.size < question.choices.size || !whole)
        val told = picked.size == question.choices.size && short.none { it.second } && question.choices.none { it.detail != null }
        legend = if (told || !whole || blind) emptyList() else question.choices.map { c -> "${c.number}. ${c.label}" + c.detail?.let { ": $it" }.orEmpty() }
    }

    companion object {
        const val BUTTONS = 3
        private const val LINES = 7
        private const val WIDTH = 18

        private val no = Regex("(?i)^(no(?=$|[,.;])|(cancel|reject|deny|decline|abort)\\b|don.t (allow|run|proceed|do)\\b)")
        private val yes = Regex("(?i)^yes(, (proceed|continue|go ahead|run it|do it|allow once|just this once))?$")
        private val session = Regex("(?i)^yes\\b.*\\bsession\\b")
        private val always = Regex("(?i)^yes\\b.*\\b(don.t ask( me)? again|always)\\b")

        /** Whether it turns the program down, which is safe to offer whatever it's about. */
        val Choice.declines get() = no.containsMatchIn(label)

        /** A label for [c], and whether it leaves out something that matters. */
        fun shorten(c: Choice): Pair<String, Boolean> = when {
            c.declines && c.label.startsWith("no", ignoreCase = true) -> "No" to false
            yes.matches(c.label) -> "Yes" to false
            // These allow more than this once, and the button has to say so.
            session.containsMatchIn(c.label) -> "Yes, this session" to true
            always.containsMatchIn(c.label) -> "Yes, always" to !c.label.endsWith("again", ignoreCase = true)
            else -> cut(c.label).let { it to (it != c.label) }
        }

        /** Whole words only, and a sign that there's more. */
        private fun cut(label: String): String {
            if (label.length <= WIDTH) return label
            val space = label.lastIndexOf(' ', WIDTH - 1)
            return label.take(if (space > WIDTH / 2) space else WIDTH - 1).trimEnd(',', '.', ';', ':', ' ') + "…"
        }
    }
}

/**
 * What an alert was about. It travels inside the alert's buttons, so that an answer finds its question even after
 * Android ended the app, and no other one: [status] and [at] are the status that came with it, and the server knows
 * whether that's still the current one.
 */
internal data class Asked(
    val hostId: String, val sessionId: String, val blockId: String, val status: String, val at: Long,
    val program: String, val question: Question? = null, val kind: String? = null,
) {
    val id get() = "$hostId/$blockId"

    /** Whether [now], the statuses that the server has for the pane, still has this one, with the program in [state]. */
    fun stands(now: List<ProgramStatus>, state: ActivityState) = at > 0 && now.any { it.id == status && it.state == state && it.updatedAt == at }

    fun toJson(): String = buildJsonObject {
        put("host", hostId); put("session", sessionId); put("block", blockId); put("status", status); put("at", at); put("program", program); put("kind", kind)
        if (question != null) putJsonObject("question") {
            put("ask", question.ask)
            putJsonArray("about") { question.about.forEach { add(it) } }
            putJsonArray("choices") {
                question.choices.forEach { c -> addJsonObject { put("number", c.number); put("label", c.label); put("detail", c.detail); put("key", c.key); put("selected", c.selected) } }
            }
        }
    }.toString()

    companion object {
        /** Null for anything that isn't whole, because half of a question can't be compared. */
        fun of(text: String?): Asked? = runCatching {
            val o = Json.parseToJsonElement(text!!).jsonObject
            Asked(
                o.str("host")!!, o.str("session")!!, o.str("block")!!, o.str("status")!!, o.long("at")!!, o.str("program")!!,
                o.obj("question")?.let { q ->
                    Question(
                        q.str("ask")!!, q.getValue("about").jsonArray.map { it.jsonPrimitive.content },
                        q.getValue("choices").jsonArray.map { it.jsonObject }.map { c -> Choice(c.int("number")!!, c.str("label")!!, c.str("detail"), c.str("key"), c["selected"]?.jsonPrimitive?.boolean == true) },
                    )
                }, o.str("kind"),
            )
        }.getOrNull()
    }
}

/** What the notice about the connection says about the agents: who needs someone, and who's at work on what. */
internal data class Glance(val title: String, val text: String, val lines: List<Line> = emptyList()) {
    data class Line(val hostId: String, val sessionId: String, val blockId: String, val name: String, val state: ActivityState, val what: String, val progress: Int?)

    /** The one to open first. */
    val first get() = lines.firstOrNull()

    /** An agent that knows how far it is, while nothing waits for an answer. */
    val running get() = lines.takeIf { l -> l.none { it.state == ActivityState.Blocked } }?.firstOrNull { it.progress != null }

    companion object {
        /** Only what an alert would be about too, so subagents and finished work stay out. */
        fun of(hostId: String, s: HostState): List<Line> = s.blocks.mapNotNull { (id, info) ->
            val status = info.main?.takeIf { it.state == ActivityState.Blocked || it.state == ActivityState.Working } ?: return@mapNotNull null
            // A session that began while the app was away has no place in it yet.
            val place = s.findBlock(id)
            val what = listOfNotNull(status.title, status.message).joinToString(": ").ifEmpty { tabName(place?.second?.label) ?: place?.first?.label.orEmpty() }
            // In steps, because a program can count faster than anyone looks.
            val progress = status.progress?.takeIf { status.state == ActivityState.Working }?.let { it.coerceIn(0, 100) / 5 * 5 }
            Line(hostId, place?.first?.id.orEmpty(), id, info.program.name.ifEmpty { "A program" }, status.state, what, progress)
        }

        /** [hosts] are the names of all of them, and whether each is connected. */
        fun of(hosts: List<Pair<String, Boolean>>, lines: List<Line>): Glance {
            val up = hosts.filter { it.second }.map { it.first }
            if (up.isEmpty()) return Glance("Reconnecting", if (hosts.isEmpty()) "Rexile isn’t connected" else "To ${hosts.joinToString { it.first }}")
            val sorted = lines.sortedByDescending { it.state.priority }
            val away = hosts.filterNot { it.second }.joinToString { it.first }
            val needs = sorted.count { it.state == ActivityState.Blocked }
            val one = sorted.singleOrNull()
            return when {
                one != null -> Glance("${one.name} ${if (needs == 1) "needs you" else "is working"}", one.what, sorted)
                sorted.isEmpty() -> Glance("Connected to ${up.joinToString()}", if (away.isEmpty()) "Rexile tells you when a program needs you" else "Reconnecting to $away")
                else -> Glance(
                    listOfNotNull(needs.takeIf { it > 0 }?.let(::need), (sorted.size - needs).takeIf { it > 0 }?.let { "$it working" }).joinToString(" · "),
                    sorted.first().let { listOf(it.name, it.what).filter(String::isNotEmpty).joinToString(": ") }, sorted,
                )
            }
        }

        fun need(n: Int) = if (n == 1) "1 needs you" else "$n need you"
    }
}

/** Whether news stays out of the way, because the list of sessions is right there and shows it. What waits for someone never does. */
internal fun listShows(state: ActivityState, listInView: Boolean) = listInView && (state == ActivityState.Done || state == ActivityState.Error)

/** The line above several alerts from one host. */
internal fun headline(states: List<ActivityState?>, agents: Boolean): String {
    val who = if (agents) "agent" else "program"
    val parts = listOf(ActivityState.Blocked, ActivityState.Error, ActivityState.Done).mapNotNull { s -> states.count { it == s }.takeIf { it > 0 }?.let { s to it } }
    val rest = states.size - parts.sumOf { it.second }
    val words = parts.mapIndexed { i, (s, n) ->
        val verb = when (s) {
            ActivityState.Blocked -> if (n == 1) "needs you" else "need you"
            ActivityState.Error -> "failed"
            else -> if (i > 0) "done" else if (n == 1) "is done" else "are done"
        }
        if (i == 0) "${count(n, who)} $verb" else "$n $verb"
    }
    return (words + listOfNotNull(rest.takeIf { it > 0 }?.let { count(it, "message") })).joinToString(" · ")
}

private val generated = Regex("Window [0-9a-f]{8}")

/** A tab's name, unless Rex made it up. */
internal fun tabName(label: String?) = label?.takeIf { it.isNotBlank() && !generated.matches(it) }?.let(::plainText)
