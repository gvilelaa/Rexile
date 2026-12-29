package dev.rexile

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.app.RemoteInput
import dev.rexile.core.*
import dev.rexile.ui.Answers
import dev.rexile.ui.Suggestion
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/**
 * Takes what someone answers in an alert to the program that asked. An answer can run a command on a computer, and an
 * alert can lie in the shade for hours, so nothing is sent unless the server confirms that the program still asks this
 * very question. In doubt the answer stays here, and the alert says so.
 */
class AlertActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val graph = context.graph
        if (intent.action == GONE) return graph.notifier.gone(intent.getStringExtra(ID) ?: return)
        val asked = Asked.of(intent.getStringExtra(ASKED)) ?: return
        val number = intent.getIntExtra(NUMBER, 0)
        val label = intent.getStringExtra(LABEL).orEmpty()
        val text = (RemoteInput.getResultsFromIntent(intent)?.getCharSequence(TEXT) ?: intent.getCharSequenceExtra(TEXT))?.toString()?.trim().orEmpty()
        val choice = asked.question?.choices?.firstOrNull { it.number == number }
        if (intent.action == ANSWER && choice == null || intent.action == REPLY && text.isEmpty()) return
        // Android keeps the app running until this is finished, for 10 seconds at most.
        val pending = goAsync()
        val until = SystemClock.elapsedRealtime() + 7_000
        graph.scope.launch {
            try {
                val open = unlocked(context)
                when (intent.action) {
                    ANSWER -> if (open) answer(context, graph, asked, choice!!, label, until) else locked(graph, asked, label, answer(context, asked, AnswerButton(choice!!, label)))
                    REPLY -> if (open) reply(context, graph, asked, text, until) else locked(graph, asked, text, again(context, asked, text))
                }
            } finally {
                pending.finish()
            }
        }
    }

    /** Android asks to unlock before it gets here, but not before Android 12, and not when a watch or another app presses the button. */
    private suspend fun unlocked(c: Context): Boolean {
        val guard = c.getSystemService(KeyguardManager::class.java)
        repeat(8) { if (!guard.isDeviceLocked) return true else delay(150) }
        return false
    }

    private fun locked(graph: Graph, a: Asked, words: String, again: PendingIntent) {
        graph.notifier.answered(graph.notifier.answer(a, words) ?: return, a, Notifier.Result("Unlock the phone to answer. Nothing was sent.", "It was going to be: $words", again, lasts = 0))
    }

    private suspend fun answer(c: Context, graph: Graph, a: Asked, choice: Choice, label: String, until: Long) {
        val alerts = graph.notifier
        val turn = alerts.answer(a, label) ?: return
        if (a.hostId.isEmpty()) {
            delay(500)
            return alerts.answered(turn, a, Notifier.Result("Test answered: $label", "Nothing was sent.", lasts = 6_000))
        }
        val host = graph.hub(a.hostId)?.host?.name ?: "The host"
        val result = attempt(graph, a, until) { LateAnswer.keys(it, a, choice) }
        alerts.answered(
            turn, a,
            when (result) {
                LateAnswer.Outcome.Sent -> if (choice.writes) Notifier.Result("Answered: $label", "Open it to say what to do instead.") else Notifier.Result("Answered: $label", open = false, lasts = 5_000)
                LateAnswer.Outcome.Changed -> Notifier.Result("The question changed. Nothing was sent.", "Open it to take another look.")
                LateAnswer.Outcome.Over -> Notifier.Result("It no longer waits for this answer.", "Nothing was sent.", lasts = 20_000)
                LateAnswer.Outcome.Away -> Notifier.Result("$host is out of reach. Nothing was sent.", "It was going to be: $label", answer(c, a, AnswerButton(choice, label)), lasts = 0)
                LateAnswer.Outcome.Unsure -> Notifier.Result("$host didn’t confirm the answer.", "Open it to see whether it arrived.", lasts = 0)
            },
        )
    }

    private suspend fun reply(c: Context, graph: Graph, a: Asked, text: String, until: Long) {
        val alerts = graph.notifier
        val words = alerts.lastWords(a)
        val turn = alerts.answer(a, text) ?: return
        val host = graph.hub(a.hostId)?.host?.name ?: "The host"
        when (val result = attempt(graph, a, until) { LateAnswer.message(it, a, text) }) {
            LateAnswer.Outcome.Sent -> alerts.said(turn, a, words, text)
            // What someone wrote stays readable, whatever became of it.
            else -> alerts.answered(
                turn, a,
                when (result) {
                    LateAnswer.Outcome.Away -> Notifier.Result("$host is out of reach. Nothing was sent.", "Your message: $text", again(c, a, text), lasts = 0)
                    LateAnswer.Outcome.Unsure -> Notifier.Result("$host didn’t confirm your message.", "Open it to see whether it arrived: $text", lasts = 0)
                    else -> Notifier.Result("${a.program} no longer waits for a message. Nothing was sent.", "Your message: $text", lasts = 0)
                },
            )
        }
    }

    /** Reaches the host and checks the question for as long as there's time, and keeps some for the server to confirm. */
    private suspend fun attempt(graph: Graph, a: Asked, until: Long, prepare: suspend (HostHub) -> LateAnswer.Plan): LateAnswer.Outcome {
        fun left() = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        return graph.reach(a.hostId, left()) { hub ->
            val link = hub.currentLink() ?: return@reach LateAnswer.Outcome.Away
            val plan = withTimeoutOrNull(left()) { prepare(hub) } ?: return@reach LateAnswer.Outcome.Away
            plan.instead ?: LateAnswer.deliver(hub, plan, link)
        } ?: LateAnswer.Outcome.Away
    }

    companion object {
        internal const val TEXT = "text"
        private const val ANSWER = "dev.rexile.ANSWER"
        private const val REPLY = "dev.rexile.REPLY"
        private const val GONE = "dev.rexile.GONE"
        private const val ASKED = "asked"
        private const val NUMBER = "number"
        private const val LABEL = "label"
        private const val ID = "id"

        /** One for each answer to each question. Android tells them apart by [Intent.getData], not by what they carry. */
        private fun intent(c: Context, action: String, vararg which: Any) = Intent(action, Uri.Builder().scheme("rexile").authority("alert").apply { which.forEach { appendPath("$it") } }.build(), c, AlertActions::class.java)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)

        private fun fixed(c: Context, i: Intent) = PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        internal fun answer(c: Context, a: Asked, b: AnswerButton): PendingIntent =
            fixed(c, intent(c, ANSWER, a.id, a.status, a.at, b.choice.number).putExtra(ASKED, a.toJson()).putExtra(NUMBER, b.choice.number).putExtra(LABEL, b.label))

        /** Android writes the message into this one, so it's the only one that can change. Its receiver, and what's in it already, can't. */
        internal fun reply(c: Context, a: Asked): PendingIntent = PendingIntent.getBroadcast(
            c, 0, intent(c, REPLY, a.id, a.status, a.at).putExtra(ASKED, a.toJson()),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
        )

        private fun again(c: Context, a: Asked, text: String) = fixed(c, intent(c, REPLY, a.id, a.status, a.at, "again").putExtra(ASKED, a.toJson()).putExtra(TEXT, text))

        internal fun gone(c: Context, id: String): PendingIntent = fixed(c, intent(c, GONE, id).putExtra(ID, id))
    }
}

/**
 * Sends an answer that may come late. [Answers.give] trusts what the app knows about the program, which is right for a
 * question on screen. Here the server is asked again, last thing before the keys go out, and those go over the
 * connection that it answered on or not at all.
 */
internal object LateAnswer {
    enum class Outcome { Sent, Changed, Over, Away, Unsure }

    /** What to send, with a [pause] before the last of it, or what came of it [instead]. */
    class Plan(
        val instead: Outcome?,
        val calls: List<Pair<String, JsonObject>> = emptyList(),
        val pause: Long = 0,
        val beforeEnter: (suspend () -> Boolean)? = null,
    )

    suspend fun keys(hub: HostHub, a: Asked, c: Choice): Plan {
        val seen = a.question ?: return Plan(Outcome.Changed)
        val now = Answers.read(hub, a.sessionId, a.blockId)
        val (info, own) = standing(hub, a) ?: return Plan(Outcome.Away)
        val statuses = info.statuses.values.toList()
        if (!a.stands(statuses, ActivityState.Blocked)) return Plan(if (statuses.any { it.state == ActivityState.Blocked }) Outcome.Changed else Outcome.Over)
        // A script in a shell can ask too, and then the shell is what asked.
        if (info.exited || atShell(info) && !own) return Plan(Outcome.Over)
        if (!seen.same(now)) return Plan(Outcome.Changed)
        val keys = Answers.steps(now!!, c, info, hub.state.value.os ?: hub.host.os ?: ServerOs.Mac).map { s ->
            press(
                a, when (s) {
                    is Suggestion.Press -> KeyInput.parse(s.key)
                    is Suggestion.Type -> KeyInput.text(s.text)
                } ?: return Plan(Outcome.Changed),
            )
        }
        return Plan(null, keys)
    }

    /** Only while the agent is still done with the same thing, and there's neither a question nor a shell for Return to land on. */
    suspend fun message(hub: HostHub, a: Asked, text: String): Plan {
        val screen = hub.previewEnd(a.sessionId, a.blockId, 9_000, "text")
        val info = standing(hub, a)?.first
        if (screen == null || info == null) return Plan(Outcome.Away)
        if (!a.stands(info.statuses.values.toList(), ActivityState.Done) || info.exited || info.process == null || atShell(info) || Question.read(screen) != null) return Plan(Outcome.Over)
        if ((hub.state.value.apiRevision ?: 0) >= 69) return Plan(null, listOf("${hub.renderer(a.blockId)}.input" to HostHub.blockArgs(a.sessionId, a.blockId, Answers.message(text))))
        // An older server only knows the two apart, and the agent needs a moment to take the text.
        val paste = "block.event" to buildJsonObject {
            put("session_id", a.sessionId)
            put("block_id", a.blockId)
            putJsonObject("event") {
                put("type", "paste")
                putJsonObject("payload") { put("text", text) }
            }
        }
        return Plan(null, listOf(paste, press(a, KeyInput("enter"))), if (text.length > 400) 350 else 120) {
            // A legacy server needs two packets. Check the foreground process again after pasting.
            val next = withTimeoutOrNull(1_200) { standing(hub, a)?.first }
            next != null && !next.exited && next.process == info.process &&
                a.stands(next.statuses.values.toList(), ActivityState.Done)
        }
    }

    private fun press(a: Asked, key: KeyInput) = "client.key" to buildJsonObject {
        put("session_id", a.sessionId)
        put("block_id", a.blockId)
        put("key", key.toJson())
    }

    /** What runs there and what it says, as the server has it now, and whether what runs there is what said it. */
    private suspend fun standing(hub: HostHub, a: Asked): Pair<BlockInfo, Boolean>? = coroutineScope {
        val process = async { runCatching { hub.terminal(a.sessionId, a.blockId, "process", 4_000) }.getOrNull() }
        val status = async { runCatching { hub.terminal(a.sessionId, a.blockId, "program_status", 4_000) }.getOrNull() }
        val p = process.await()
        val records = status.await()?.arr("records")?.objects()
        if (p == null || records == null) return@coroutineScope null
        val now = p.obj("foreground") ?: p.obj("child")
        val owner = records.firstOrNull { it.str("id").orEmpty() == a.status }?.obj("owner")?.int("pid")
        BlockInfo(
            process = now?.let(::parseProcess), exited = p.obj("child") == null && p.obj("last_exit") != null,
            statuses = records.map(::parseProgramStatus).associateBy { it.id },
        ) to (owner != null && owner == now?.int("pid"))
    }

    /** Whether a shell has the terminal, so that what's typed there would run. */
    private fun atShell(info: BlockInfo) = info.process != null && Programs.match(info.copy(statuses = emptyMap())) == Programs.shell

    suspend fun deliver(hub: HostHub, plan: Plan, link: HostHub.LinkToken): Outcome = try {
        if (plan.pause == 0L) if (hub.callNow(plan.calls, 2_500, link)) Outcome.Sent else Outcome.Away
        else if (!hub.callNow(plan.calls.dropLast(1), 1_200, link)) Outcome.Away
        else {
            delay(plan.pause)
            if (hub.currentLink() !== link || plan.beforeEnter?.invoke() != true) Outcome.Unsure
            else if (hub.callNow(plan.calls.takeLast(1), 1_200, link)) Outcome.Sent else Outcome.Unsure
        }
    } catch (e: TimeoutCancellationException) {
        Outcome.Unsure
    } catch (e: CancellationException) {
        throw e
    } catch (e: RexException) {
        // With the old protocol the paste might already have succeeded.
        if (plan.pause == 0L) Outcome.Changed else Outcome.Unsure
    } catch (_: Exception) {
        Outcome.Unsure
    }
}
