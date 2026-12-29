package dev.rexile

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import dev.rexile.core.*

/** Tells you when an agent needs you, unless you're looking at it, and lets you answer right there. Main thread only. */
class Notifier(private val app: Context) {
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * An alert in the shade. [state] is what it was about, so that it can go once that's no longer true. It's null for a
     * message and for what became of an answer, which says so for a moment and then goes by itself.
     */
    private class Shown(
        val state: ActivityState?, val name: String, val line: String, val at: Long, val agent: Boolean, val stamp: Long = 0,
        val timeout: Long = 0,
        // Android 10 can fire an earlier timeout even after cancel and repost under the same
        // tag and ID. An expiring confirmation must never dismiss the next question.
        val notificationId: Int = if (timeout > 0) 1 else 0,
    )

    /** By host and block. Alerts outlive the app's process, so what an earlier one left behind counts too. */
    private val shown: HashMap<String, Shown> by lazy {
        val left = HashMap<String, Shown>()
        runCatching { manager.activeNotifications }.getOrNull()?.forEach { n ->
            val e = n.notification.extras
            val name = e.getString(NAME) ?: return@forEach
            restored += n.tag ?: return@forEach
            left[n.tag] = Shown(
                ActivityState.entries.firstOrNull { it.name == e.getString(STATE) }, name, e.getString(LINE).orEmpty(),
                n.notification.`when`, e.getBoolean(AGENT), e.getLong(STAMP), notificationId = n.id,
            )
        }
        left
    }
    private val restored = HashSet<String>()
    private val alerted = HashMap<String, Long>()

    /** What was said back and forth with an agent from its alerts, until someone opens it. */
    private val talks = HashMap<String, List<Said>>()

    private class Said(val text: CharSequence, val at: Long, val mine: Boolean)

    init {
        manager.createNotificationChannelGroups(listOf(NotificationChannelGroup(PROGRAMS, "Agents and programs"), NotificationChannelGroup(REST, "Everything else")))
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(WAITING, "Needs you", NotificationManager.IMPORTANCE_HIGH).about(PROGRAMS, "A program has a question or needs approval"),
                NotificationChannel(FAILED, "Failed", NotificationManager.IMPORTANCE_HIGH).about(PROGRAMS, "A program stopped with an error"),
                raised(DONE, "Finished", "done").about(PROGRAMS, "A program is done, with the last thing that it said"),
                // It pops up where someone just pressed a button, so it has nothing to ring about.
                NotificationChannel(ANSWERS, "Your answers", NotificationManager.IMPORTANCE_HIGH).about(PROGRAMS, "What became of an answer that you gave in an alert").apply { setSound(null, null); enableVibration(false); setShowBadge(false) },
                raised(MESSAGES, "Terminal messages", "messages").about(REST, "What programs send by themselves"),
                NotificationChannel(CONNECTION, "Connection", NotificationManager.IMPORTANCE_LOW).about(REST, "Shown while Rexile stays connected in the background").apply { setShowBadge(false) },
            ),
        )
        // The first one put a badge on the app's icon, which a channel can't take back.
        manager.deleteNotificationChannel("connection")
        manager.deleteNotificationChannel("done")
        manager.deleteNotificationChannel("messages")
    }

    private fun NotificationChannel.about(group: String, what: String) = apply { this.group = group; description = what }

    /** Going through this instance ensures channels are ready even on a cold service start. */
    fun connection() = NotificationCompat.Builder(app, CONNECTION)

    /** Whether alerts of this kind show up over other apps. The person decides that in Android's settings. */
    fun popsUp(channel: String) = (manager.getNotificationChannel(channel)?.importance ?: 0) >= NotificationManager.IMPORTANCE_HIGH

    /** Whether alerts of this kind arrive at all. */
    fun arrives(channel: String) = allowed() && manager.areNotificationsEnabled() && manager.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE

    /**
     * A channel that pops up on screen. Only a person can raise one that exists, so this takes the place of [old], which
     * didn't pop up. What they had changed about it stays.
     */
    private fun raised(id: String, name: String, old: String): NotificationChannel {
        val was = manager.getNotificationChannel(old)?.takeIf { it.importance != NotificationManager.IMPORTANCE_DEFAULT }
        return NotificationChannel(id, name, was?.importance ?: NotificationManager.IMPORTANCE_HIGH).apply {
            if (was != null) setSound(was.sound, was.audioAttributes)
        }
    }

    private fun allowed() = Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    // ---- News ----

    /** [said] is the agent's last reply, for a status that has no text of its own. [question] is what it asks, if that could be read. With [quiet] it only goes to the shade. */
    fun status(hub: HostHub, s: HubSignal.Status, said: String? = null, question: Question? = null, quiet: Boolean = false) {
        val st = hub.state.value
        val block = st.blocks[s.blockId]
        val program = Programs.find(block)
        val name = program.name.ifEmpty { "A program" }
        val channel = channelFor(s.status.state)
        // Agents rarely say what they finished, but their tab's title does.
        val tab = tabName(st.findBlock(s.blockId)?.second?.label)
        val told = listOfNotNull(s.status.title, s.status.message).joinToString(": ").ifEmpty { said ?: withoutIcons(tab ?: block?.title.orEmpty()) }
        val prompt = question?.takeIf { !s.status.inferred && s.status.kind != "auth" && s.status.state == ActivityState.Blocked }
        val asked = Asked(hub.host.id, s.sessionId, s.blockId, s.status.id, s.status.updatedAt, name, prompt, s.status.kind)
        val ask = prompt?.let { AlertQuestion(it, s.status.kind, width()) }
        val at = s.status.updatedAt.takeIf { it > 0 }?.coerceAtMost(System.currentTimeMillis()) ?: System.currentTimeMillis()
        val body = SpannableStringBuilder(ask?.let { body(it, told) } ?: told)
        val where = SpannableStringBuilder(body).apply {
            if (isNotEmpty()) append("\n")
            append(listOfNotNull(st.views[s.sessionId]?.label?.ifBlank { null }, hub.host.name).joinToString(" · "), StyleSpan(android.graphics.Typeface.ITALIC), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val before = if (s.status.state == ActivityState.Done) talks[asked.id].orEmpty() else emptyList()
        if (before.isNotEmpty()) talks[asked.id] = (before + Said(body, at, false)).takeLast(6)
        post(
            asked, channel, Shown(s.status.state, name, ask?.let { a -> a.about.firstOrNull()?.takeIf { !a.free } ?: a.question.ask } ?: told, at, program.agent, asked.at), program,
            news(name, s.status.state, s.status.kind), before + Said(where, at, false),
            when {
                ask != null -> answers(ask, asked)
                s.status.state == ActivityState.Blocked -> listOf(opens(asked))
                s.status.state == ActivityState.Done && program.agent && asked.at > 0 && !s.status.inferred && asked.kind != "auth" -> listOf(reply(asked))
                else -> emptyList()
            },
            quiet,
        )
    }

    fun message(hub: HostHub, s: HubSignal.Notification) {
        val asked = Asked(hub.host.id, s.sessionId, s.blockId, "", 0, "")
        // Many agents also send their status as a message. What's there already says more.
        if (shown[asked.id]?.state != null || asked.id in answering) return
        val program = Programs.find(hub.state.value.blocks[s.blockId])
        val text = listOf(s.title, s.body).filter { it.isNotBlank() }.joinToString(": ").ifEmpty { hub.host.name }
        val name = program.name.ifEmpty { "Terminal" }
        val now = System.currentTimeMillis()
        post(asked, MESSAGES, Shown(null, name, text, now, program.agent), program, name, listOf(Said(if (text == hub.host.name) text else "$text\n${hub.host.name}", now, false)), emptyList())
    }

    /** An alert for someone who wants to see how they arrive on this phone, and to try its buttons. */
    fun sample() {
        val q = Question(
            "This is a test. Do you want to proceed?", listOf("Bash command", "npm test -- cart"),
            listOf(Choice(1, "Yes", selected = true), Choice(2, "Yes, and don’t ask again"), Choice(3, "No")),
        )
        val asked = Asked("", "", SAMPLE, "", 1, "Claude Code", q, "permission")
        val now = System.currentTimeMillis()
        val ask = AlertQuestion(q, asked.kind, width())
        post(asked, WAITING, Shown(null, asked.program, "Test", now, true), program(asked), "${asked.program} needs you", listOf(Said(body(ask, ""), now, false)), answers(ask, asked))
    }

    /** What happened, as one would say it, and short enough for the width of a pop-up. */
    private fun news(who: String, state: ActivityState, kind: String?) = when (state) {
        ActivityState.Blocked -> when (kind) {
            "question" -> "$who is asking"
            "auth" -> "$who needs sign-in"
            else -> "$who needs you"
        }
        ActivityState.Error -> "$who failed"
        ActivityState.Done -> "$who is done"
        else -> "$who: ${activityLabel(state, kind)}"
    }

    /** How many letters of an alert surely fit in a line, on this screen and with this size of text. */
    private fun width() = app.resources.configuration.let { (32 * (it.smallestScreenWidthDp / 411f).coerceIn(0.5f, 1f) / it.fontScale.coerceAtLeast(1f)).toInt() }

    /** What it's about comes first, because a pop-up only has room for one line. A choice says it all in the question. */
    private fun body(a: AlertQuestion, told: String) = SpannableStringBuilder().apply {
        fun line(s: CharSequence, vararg looks: Any) {
            if (isNotEmpty()) append('\n')
            val from = length
            append(s)
            looks.forEach { setSpan(it, from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        // Android takes the terminal's font out on some phones, and bold still sets it apart.
        fun code(s: String) = line(s, TypefaceSpan("monospace"), StyleSpan(android.graphics.Typeface.BOLD))
        if (a.free) line(a.question.ask, StyleSpan(android.graphics.Typeface.BOLD))
        if (a.whole) a.about.forEach { if (a.free) line(it) else code(it) } else {
            var room = width() * 4
            for (l in a.about) {
                code(if (l.length > room) l.take(room).trimEnd() + "…" else l)
                room -= l.length
                if (room <= 0) break
            }
            line("It goes on. Open it to read the rest.", StyleSpan(android.graphics.Typeface.ITALIC))
        }
        if (a.blind && told.isNotEmpty()) line(told)
        if (!a.free) line(a.question.ask)
        a.legend.forEach { line(it) }
    }

    // ---- Answers ----

    /** Those whose answer is on its way. What Android shows of them meanwhile isn't news. */
    private val answering = HashMap<String, Any>()

    /** The last question that an answer went out to, by when it was asked. A second tap on it can still be on its way. */
    private val over = HashMap<String, Long>()

    /**
     * Says that an answer is on its way, and takes the buttons away so that it can't be given twice. Null when it's not to be sent.
     * The result shows what became of it, unless something newer took the alert's place.
     */
    internal fun answer(a: Asked, words: String): Any? {
        // One that was pressed just as the next question took its place answers neither.
        if (a.id in answering || a.hostId.isNotEmpty() && over[a.id] == a.at || shown[a.id]?.let { it.state != null && it.stamp != a.at } == true) return null
        val turn = Any()
        answering[a.id] = turn
        outcome(a, listOf(Said(gist(a), a.at, false), Said(words, System.currentTimeMillis(), true)), emptyList(), 60_000, quiet = true)
        return turn
    }

    /** What to say about an answer, and what to offer after it. */
    internal class Result(val text: String, val about: String = "", val retry: PendingIntent? = null, val open: Boolean = true, val lasts: Long = 60_000)

    internal fun answered(turn: Any, a: Asked, r: Result) {
        if (r.retry == null) over[a.id] = a.at
        if (answering[a.id] !== turn) return
        answering -= a.id
        val text = SpannableStringBuilder(r.text)
        if (r.about.isNotEmpty()) text.append("\n").append(r.about)
        val actions = listOfNotNull(r.retry?.let { action("Try again", it).build() }, if (r.open && a.hostId.isNotEmpty()) opens(a) else null)
        outcome(a, listOf(Said(text, System.currentTimeMillis(), false)), actions, r.lasts, quiet = false)
    }

    /** Keeps a message to an agent in its alert until the agent works again. */
    internal fun said(turn: Any, a: Asked, agent: String, text: String) {
        over[a.id] = a.at
        if (answering[a.id] !== turn) return
        answering -= a.id
        val now = System.currentTimeMillis()
        val talk = talks[a.id].orEmpty().ifEmpty { listOfNotNull(agent.takeIf { it.isNotEmpty() }?.let { Said(it, a.at, false) }) } + Said(text, now, true)
        talks[a.id] = talk.takeLast(6)
        post(a, DONE, Shown(ActivityState.Done, a.program, "You: $text", now, true, a.at), program(a), a.program, talk, listOf(opens(a)), quiet = true)
    }

    /** What the alert has as the agent's last words. */
    internal fun lastWords(a: Asked): String = shown[a.id]?.line.orEmpty()

    private fun gist(a: Asked) = a.question?.let { q -> SpannableStringBuilder().apply {
        AlertQuestion(q, a.kind, width()).takeIf { !it.free }?.about?.firstOrNull()?.let { append(it, TypefaceSpan("monospace"), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE).append("\n") }
        append(q.ask)
    } } ?: lastWords(a).ifEmpty { "${a.program} is done" }

    private fun outcome(a: Asked, talk: List<Said>, actions: List<NotificationCompat.Action>, lasts: Long, quiet: Boolean) {
        val line = shown[a.id]?.line ?: a.program
        val what = Shown(null, a.program, line, System.currentTimeMillis(), true, timeout = lasts)
        // Start a new notification for the result of a choice. Android counts each update as
        // another unread message in the conversation.
        post(a, ANSWERS, what, program(a), a.program, talk, actions, quiet, fresh = !quiet && a.question != null)
    }

    /** By its name, because that's all that an alert from before a restart still has. */
    private fun program(a: Asked) = runCatching { Programs.named(a.program) }.getOrNull() ?: Programs.shell.copy(name = a.program, tile = null)

    private fun answers(q: AlertQuestion, a: Asked): List<NotificationCompat.Action> =
        // Without the time of the question, nothing could tell it from the next one.
        q.buttons.takeIf { a.at > 0 }.orEmpty().map { b ->
            action(b.label, AlertActions.answer(app, a, b))
                .setSemanticAction(with(AlertQuestion) { if (b.choice.declines) NotificationCompat.Action.SEMANTIC_ACTION_THUMBS_DOWN else NotificationCompat.Action.SEMANTIC_ACTION_NONE }).build()
        } + listOfNotNull(if (q.more && a.hostId.isNotEmpty() || q.buttons.isEmpty()) opens(a) else null)

    private fun reply(a: Asked) = action("Reply", AlertActions.reply(app, a)).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
        .addRemoteInput(androidx.core.app.RemoteInput.Builder(AlertActions.TEXT).setLabel("Message to ${a.program}").build()).build()

    /** An answer or a message can run commands on a computer, so Android asks to unlock the phone first, and proposes nothing of its own. */
    private fun action(label: String, intent: PendingIntent) = NotificationCompat.Action.Builder(0, label, intent)
        .setAuthenticationRequired(true).setAllowGeneratedReplies(false).setShowsUserInterface(false)

    private fun opens(a: Asked) = NotificationCompat.Action.Builder(0, "Open", tap(a)).setShowsUserInterface(true).build()

    private fun tap(a: Asked) = if (a.hostId.isEmpty()) home(app) else open(app, a.hostId, a.sessionId, a.blockId)

    // ---- The shade ----

    private fun post(
        a: Asked, channel: String, what: Shown, program: Program, title: String, talk: List<Said>, actions: List<NotificationCompat.Action>, quiet: Boolean = false, fresh: Boolean = false,
    ) {
        if (!allowed()) return
        val id = a.id
        if (what.state != null) answering -= id
        val previous = shown.put(id, what)
        if (previous != null && (fresh || previous.notificationId != what.notificationId)) manager.cancel(id, previous.notificationId)
        // A program can change its state as fast as it can write. The news still shows, but only the first makes a sound.
        val now = android.os.SystemClock.elapsedRealtime()
        alerted.values.removeAll { now - it > 60_000 }
        val news = channel != ANSWERS
        val silent = quiet || news && alerted[id]?.let { now - it < 8_000 } == true
        if (!silent && news) alerted[id] = now

        // As a message from the program, so that Android puts the program's own icon where a person's picture goes.
        val icon = IconCompat.createWithAdaptiveBitmap(face(program))
        val sender = Person.Builder().setName(title).setKey(title).setIcon(icon).build()
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("You").build())
        talk.forEach { style.addMessage(it.text, it.at, if (it.mine) null else sender) }
        val color = when (if (channel == MESSAGES) null else channel) {
            WAITING -> AMBER
            FAILED -> RED
            DONE -> GREEN
            else -> COLOR
        }
        val b = NotificationCompat.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(talk.last().text)
            .setStyle(style)
            .setShortcutId(contact(title, icon))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(tap(a))
            .setDeleteIntent(AlertActions.gone(app, id))
            .setColor(color)
            .setWhen(what.at).setShowWhen(true)
            .setSortKey(urgency(what))
            .setAutoCancel(true)
            .setSilent(silent)
            .setAllowSystemGeneratedContextualActions(false)
            .addExtras(Bundle().apply { putString(NAME, what.name); putString(STATE, what.state?.name); putString(LINE, what.line.take(600)); putBoolean(AGENT, what.agent); putLong(STAMP, what.stamp) })
            // Terminal text can be private, so a locked screen shows only that there's news.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(plain(channel, color).build())
        actions.forEach(b::addAction)
        if (a.hostId.isNotEmpty()) b.setGroup(a.hostId).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
        if (what.timeout > 0) {
            b.setTimeoutAfter(what.timeout)
            main.postDelayed({ if (shown[id] === what) gone(id) }, what.timeout)
        }
        manager.notify(id, what.notificationId, b.build())
        group(a.hostId)
    }

    private fun plain(channel: String, color: Int) = NotificationCompat.Builder(app, channel).setSmallIcon(R.drawable.ic_stat).setColor(color).setContentTitle("Rexile").setContentText(
        when (channel) {
            WAITING -> "A program needs you"
            FAILED -> "A program failed"
            DONE -> "A program is done"
            else -> "A session has news"
        },
    )

    private fun urgency(s: Shown) = "${when (s.state) { ActivityState.Blocked -> 0; ActivityState.Error -> 1; ActivityState.Done -> 2; else -> 3 }}${Long.MAX_VALUE - s.at}"

    private val groups = HashMap<String, String>()

    /** One line over the alerts of a host. Android shows it once there are two, and folds them under it. */
    private fun group(hostId: String) {
        if (hostId.isEmpty()) return
        val mine = shown.filterKeys { it.startsWith("$hostId/") }.values.sortedBy(::urgency)
        if (mine.isEmpty()) {
            groups -= hostId
            return manager.cancel(GROUP + hostId, 0)
        }
        val title = headline(mine.map { it.state }, mine.all { it.agent })
        val lines = mine.map { s -> SpannableStringBuilder().append(s.name, StyleSpan(android.graphics.Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE).append("  ").append(s.line) }
        val now = title + lines.joinToString("\n")
        if (groups.put(hostId, now) == now) return
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        lines.take(6).forEach(style::addLine)
        val urgent = mine.first()
        val channel = channelFor(urgent.state)
        manager.notify(
            GROUP + hostId, 0,
            NotificationCompat.Builder(app, channel).setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(lines.first()).setSubText(app.graph.hub(hostId)?.host?.name)
                .setStyle(style).setGroup(hostId).setGroupSummary(true).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN).setSortKey(urgency(urgent)).setWhen(urgent.at).setShowWhen(true)
                .setColor(if (urgent.state == ActivityState.Blocked) AMBER else COLOR).setContentIntent(home(app)).setAutoCancel(false).setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(plain(channel, COLOR).setContentText(title).build()).build(),
        )
    }

    private fun channelFor(s: ActivityState?) = when (s) {
        ActivityState.Done -> DONE
        ActivityState.Error -> FAILED
        null -> MESSAGES
        else -> WAITING
    }

    private fun drop(id: String) {
        manager.cancel(id, shown[id]?.notificationId ?: 0)
        gone(id)
    }

    /** Someone swiped it away, or its time was up. */
    internal fun gone(id: String) {
        if (shown.remove(id) != null) group(id.substringBeforeLast('/'))
    }

    /**
     * Android shows a large picture only for senders that it knows, and it knows them by a shortcut, whose label becomes
     * the alert's title. That's why the sender is what happened, as in "Claude Code is done". Android keeps a copy for
     * as long as an alert uses it, so the shortcut leaves the launcher's menu again right after.
     */
    private fun contact(name: String, icon: IconCompat): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val id = CONTACT + name
        return runCatching {
            val shortcuts = app.getSystemService(ShortcutManager::class.java)
            if (shortcuts.getShortcuts(ShortcutManager.FLAG_MATCH_CACHED).none { it.id == id }) {
                shortcuts.pushDynamicShortcut(
                    ShortcutInfo.Builder(app, id).setShortLabel(name).setLongLived(true).setIcon(icon.toIcon(app)).setRank(9)
                        .setPerson(android.app.Person.Builder().setName(name).setKey(name).build())
                        .setIntent(Intent(Intent.ACTION_MAIN, null, app, MainActivity::class.java)).build(),
                )
                main.postDelayed({ runCatching { shortcuts.removeDynamicShortcuts(listOf(id)) } }, 3_000)
            }
            id
        }.getOrNull()
    }

    private val faces = object : android.util.LruCache<String, Bitmap>(4 shl 20) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun trim() = faces.evictAll()

    /** A program's tile, filling the round frame that Android gives a sender. */
    private fun face(p: Program): Bitmap = faces.get(p.name) ?: run {
        val side = (108 * app.resources.displayMetrics.density).toInt()
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val tile = p.tile?.let { BitmapFactory.decodeResource(app.resources, it, BitmapFactory.Options().apply { inScaled = false }) }
        // Android cuts the outer sixth away on each side, so what matters stays in the middle.
        val seen = side * 2 / 3f
        val behind = tile?.let { it.getPixel(it.width / 2, it.height / 12) to it.getPixel(it.width / 2, it.height - 1 - it.height / 12) } ?: (p.from.toInt() to p.to.toInt())
        paint.shader = LinearGradient(0f, side / 6f, 0f, side * 5 / 6f, behind.first or OPAQUE, behind.second or OPAQUE, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, side.toFloat(), side.toFloat(), paint)
        paint.shader = null
        if (tile != null) {
            // Without its rim, which would draw a second frame inside the round one.
            val inset = tile.height / 9
            val from = Rect(inset, inset, tile.width - inset, tile.height - inset)
            val h = seen * 0.8f
            val w = h * from.width() / from.height()
            canvas.drawBitmap(tile, from, RectF((side - w) / 2, (side - h) / 2, (side + w) / 2, (side + h) / 2), paint)
        } else {
            paint.color = -1
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = seen * 0.5f
            paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
            canvas.drawText(p.name.take(1).ifEmpty { ">" }, side / 2f, side / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        }
        out.also { faces.put(p.name, it) }
    }

    /** Takes back what someone has dealt with elsewhere, such as an approval given on the computer. */
    fun settle(hub: HostHub, blocks: Map<String, BlockInfo>) {
        // A dropped connection says nothing about its terminals.
        if (shown.isEmpty() || hub.state.value.link != LinkState.Online) return
        val prefix = "${hub.host.id}/"
        shown.entries.filter { it.key.startsWith(prefix) && it.value.state != null }.forEach { (id, was) ->
            val now = blocks[id.removePrefix(prefix)]
            // After a restart of the app, the panes are there before what their programs say, and an alert may still hold.
            if (now?.main == null && id in restored && hub.state.value.findBlock(id.removePrefix(prefix)) != null) return@forEach
            restored -= id
            if (now?.main?.state != was.state) drop(id)
        }
    }

    /** Takes back what's about a pane that's on screen now. The rest stays until someone gets to it. */
    fun seen(hub: HostHub, blockId: String) {
        val id = "${hub.host.id}/$blockId"
        talks -= id
        if (id in shown) drop(id)
    }

    /** Takes back everything from a host that's no longer in the app. */
    fun forget(hostId: String) = shown.keys.filter { it.startsWith("$hostId/") }.forEach { talks -= it; drop(it) }

    /** Titles can start with a spinner or an icon from the terminal's font, which the system would draw as a box. */
    private fun withoutIcons(title: String) = title.codePoints()
        .filter { Character.getType(it) != Character.PRIVATE_USE.toInt() && Character.getType(it) != Character.OTHER_SYMBOL.toInt() }
        .collect({ StringBuilder() }, { b, c -> b.appendCodePoint(c) }, { a, b -> a.append(b) }).toString().trim()

    companion object {
        const val WAITING = "waiting"
        const val FAILED = "failed"
        const val DONE = "finished"
        const val MESSAGES = "terminal"
        const val ANSWERS = "answers"
        const val CONNECTION = "background"

        /** What the ids of the shortcuts for senders start with. */
        const val CONTACT = "program:"
        internal const val SAMPLE = "sample"
        private const val PROGRAMS = "programs"
        private const val REST = "rest"
        private const val GROUP = "group:"
        private const val NAME = "rexile.name"
        private const val STATE = "rexile.state"
        private const val LINE = "rexile.line"
        private const val AGENT = "rexile.agent"
        private const val STAMP = "rexile.stamp"
        internal const val COLOR = 0xFF7A3FF2.toInt()
        internal const val AMBER = 0xFFE09A1B.toInt()
        private const val RED = 0xFFD9483B.toInt()
        private const val GREEN = 0xFF2F9E5B.toInt()
        private const val OPAQUE = 0xFF shl 24

        fun home(c: Context): PendingIntent = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun open(c: Context, hostId: String, sessionId: String, blockId: String): PendingIntent = PendingIntent.getActivity(
            c, blockId.hashCode(),
            Intent(Intent.ACTION_VIEW, Uri.parse("rex://session?host=${Uri.encode(hostId)}&session=${Uri.encode(sessionId)}&block=${Uri.encode(blockId)}"), c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
