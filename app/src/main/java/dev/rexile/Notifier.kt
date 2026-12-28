package dev.rexile

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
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
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.graphics.drawable.IconCompat
import dev.rexile.core.ActivityState
import dev.rexile.core.HostHub
import dev.rexile.core.HubSignal
import dev.rexile.core.LinkState
import dev.rexile.core.Program
import dev.rexile.core.Programs
import dev.rexile.core.activityLabel
import dev.rexile.ui.generatedLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Tells you when an agent needs you, while the app is away. */
class Notifier(private val app: Context) {
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val shown = HashSet<String>()

    /** What each status notification was about, so that it can go once that's no longer true. */
    private val waiting = HashMap<String, ActivityState>()
    private val alerted = HashMap<String, Long>()

    init {
        manager.createNotificationChannelGroups(listOf(NotificationChannelGroup(PROGRAMS, "Agents and programs"), NotificationChannelGroup(REST, "Everything else")))
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(WAITING, "Needs you", NotificationManager.IMPORTANCE_HIGH).about(PROGRAMS, "A program has a question or needs approval"),
                NotificationChannel(FAILED, "Failed", NotificationManager.IMPORTANCE_HIGH).about(PROGRAMS, "A program stopped with an error"),
                raised(DONE, "Finished", "done").about(PROGRAMS, "A program is done, with the last thing that it said"),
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

    /** Whether alerts of this kind show up over other apps. The person decides that in Android's settings. */
    fun popsUp(channel: String) = (manager.getNotificationChannel(channel)?.importance ?: 0) >= NotificationManager.IMPORTANCE_HIGH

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

    private fun allowed() = android.os.Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** [said] is the agent's last reply, for a status that has no text of its own. */
    fun status(hub: HostHub, s: HubSignal.Status, said: String? = null) {
        val block = hub.state.value.blocks[s.blockId]
        val program = Programs.find(block)
        waiting["${hub.host.id}/${s.blockId}"] = s.status.state
        val where = listOfNotNull(hub.state.value.views[s.sessionId]?.label, hub.host.name).joinToString(" · ")
        val channel = when (s.status.state) {
            ActivityState.Done -> DONE
            ActivityState.Error -> FAILED
            else -> WAITING
        }
        // Agents rarely say what they finished, but their tab's title does.
        val tab = hub.state.value.findBlock(s.blockId)?.second?.label?.takeIf { it.isNotBlank() && !generatedLabel.matches(it) }
        val text = listOfNotNull(s.status.title, s.status.message).joinToString(": ").ifEmpty { said ?: withoutIcons(tab ?: block?.title.orEmpty()) }
        post(
            hub, s.sessionId, s.blockId, channel, program,
            news(program.name.ifEmpty { "A program" }, s.status.state, s.status.kind),
            text.ifEmpty { where }, where,
        )
    }

    fun message(hub: HostHub, s: HubSignal.Notification) {
        val id = "${hub.host.id}/${s.blockId}"
        // Many agents also send their status as a message. What's there already says more.
        if (id in waiting && id in shown) return
        val program = Programs.find(hub.state.value.blocks[s.blockId])
        post(
            hub, s.sessionId, s.blockId, MESSAGES, program, program.name.ifEmpty { "Terminal" },
            listOf(s.title, s.body).filter { it.isNotBlank() }.joinToString(": ").ifEmpty { hub.host.name }, hub.host.name,
        )
    }

    /** An alert for someone who wants to see how they arrive on this phone. */
    fun sample() {
        if (allowed()) show(SAMPLE, WAITING, Programs.named("Claude Code"), "Claude Code needs you", "This is how an alert looks on this phone.", "Test", PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE), quiet = false)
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

    private fun post(hub: HostHub, sessionId: String, blockId: String, channel: String, program: Program, title: String, text: String, sub: String) {
        if (!allowed()) return
        val id = "${hub.host.id}/$blockId"
        shown += id
        // A program can change its state as fast as it can write. The news still shows, but only the first makes a sound.
        val now = android.os.SystemClock.elapsedRealtime()
        alerted.values.removeAll { now - it > 60_000 }
        val quiet = alerted[id]?.let { now - it < 8_000 } == true
        if (!quiet) alerted[id] = now
        show(id, channel, program, title, text, sub, open(app, hub.host.id, sessionId, blockId), quiet)
    }

    private fun show(id: String, channel: String, program: Program, title: String, text: String, sub: String, tap: PendingIntent, quiet: Boolean) {
        // As a message from the program, so that Android puts the program's own icon where a person's picture goes.
        val icon = IconCompat.createWithAdaptiveBitmap(face(program))
        val sender = Person.Builder().setName(title).setKey(title).setIcon(icon).build()
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("You").build()).addMessage(text, System.currentTimeMillis(), sender)
        manager.notify(
            id, 0,
            NotificationCompat.Builder(app, channel)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setSubText(sub)
                .setStyle(style)
                .setShortcutId(contact(title, icon))
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(tap)
                .setColor(COLOR)
                .setAutoCancel(true)
                .setSilent(quiet)
                // Terminal text can be private, so a locked screen shows only that there's news.
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(NotificationCompat.Builder(app, channel).setSmallIcon(R.drawable.ic_stat).setContentTitle("Rexile").setContentText("A session has news").build())
                .build(),
        )
    }

    private fun drop(id: String) {
        manager.cancel(id, 0)
        shown -= id
    }

    /**
     * Android shows a large picture only for senders that it knows, and it knows them by a shortcut, whose label becomes
     * the alert's title. That's why the sender is what happened, as in "Claude Code is done". Android keeps a copy for
     * as long as an alert uses it, so the shortcut leaves the launcher's menu again right after.
     */
    private fun contact(name: String, icon: IconCompat): String? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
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

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val faces = HashMap<String, Bitmap>()

    /** A program's tile, filling the round frame that Android gives a sender. */
    private fun face(p: Program): Bitmap = faces.getOrPut(p.name) {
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
        out
    }

    /** Takes back what someone has dealt with elsewhere, such as an approval given on the computer. */
    fun settle(hub: HostHub, blocks: Map<String, dev.rexile.core.BlockInfo>) {
        val prefix = "${hub.host.id}/"
        // A dropped connection says nothing about its terminals.
        if (hub.state.value.link != LinkState.Online) return
        waiting.keys.filter { it.startsWith(prefix) }.forEach { id ->
            val now = blocks[id.removePrefix(prefix)]?.main?.state
            if (now == waiting[id]) return@forEach
            waiting -= id
            drop(id)
        }
    }

    /** Takes back what's about a pane that's on screen now. The rest stays until someone gets to it. */
    fun seen(hub: HostHub, blockId: String) {
        val id = "${hub.host.id}/$blockId"
        if (id in shown) drop(id)
        waiting -= id
    }

    /** Titles can start with a spinner or an icon from the terminal's font, which the system would draw as a box. */
    private fun withoutIcons(title: String) = title.codePoints()
        .filter { Character.getType(it) != Character.PRIVATE_USE.toInt() && Character.getType(it) != Character.OTHER_SYMBOL.toInt() }
        .collect({ StringBuilder() }, { b, c -> b.appendCodePoint(c) }, { a, b -> a.append(b) }).toString().trim()

    companion object {
        const val WAITING = "waiting"
        const val FAILED = "failed"
        const val DONE = "finished"
        const val MESSAGES = "terminal"
        const val CONNECTION = "background"

        /** What the ids of the shortcuts for senders start with. */
        const val CONTACT = "program:"
        private const val PROGRAMS = "programs"
        private const val REST = "rest"
        private const val SAMPLE = "sample"
        private const val COLOR = 0xFF7A3FF2.toInt()
        private const val OPAQUE = 0xFF shl 24

        fun open(c: Context, hostId: String, sessionId: String, blockId: String): PendingIntent = PendingIntent.getActivity(
            c, blockId.hashCode(),
            Intent(Intent.ACTION_VIEW, Uri.parse("rex://session?host=${Uri.encode(hostId)}&session=${Uri.encode(sessionId)}&block=${Uri.encode(blockId)}"), c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** Holds the connections open while the app is away, only when Keep Connected is on. */
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || graph.foreground.value || !graph.settings.value.keepConnected) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        running = true
        var last = summary(graph.hubs.value)
        runCatching {
            ServiceCompat.startForeground(this, 1, build(last), if (android.os.Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        }.onFailure {
            stopSelf()
            return START_NOT_STICKY
        }
        CheckUp.schedule(this)
        scope.launch(Dispatchers.Default) {
            graph.hubs.collectLatest { hubs ->
                if (hubs.none { it.host.enabled }) {
                    stopSelf()
                    return@collectLatest
                }
                // Coalesce bursts, and never wake the service for an unchanged summary.
                combine(hubs.map { it.state }) { Unit }.conflate()
                    .map { summary(hubs) }.distinctUntilChanged().collect { next ->
                        if (next != last) {
                            last = next
                            getSystemService(NotificationManager::class.java).notify(1, build(next))
                            delay(2_000)
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    private fun summary(hubs: List<HostHub>): String {
        val names = hubs.filter { it.state.value.link == LinkState.Online }.map { it.host.name }
        return if (names.isEmpty()) "Reconnecting" else "Connected to ${names.joinToString()}"
    }

    private fun build(title: String): Notification {
        return NotificationCompat.Builder(this, Notifier.CONNECTION)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText("Rexile tells you when a program needs you")
            .setOngoing(true)
            .setSilent(true)
            // A quick trip to another app is over before Android shows it.
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(0, "Disconnect", PendingIntent.getService(this, 1, Intent(this, ConnectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    override fun onDestroy() {
        running = false
        CheckUp.cancel(this)
        scope.cancel()
        graph.disconnectAll()
        super.onDestroy()
    }

    companion object {
        private const val STOP = "dev.rexile.STOP"

        @Volatile var running = false
            private set

        fun start(c: Context): Boolean = runCatching { c.startForegroundService(Intent(c, ConnectionService::class.java)) }.isSuccess
        fun stop(c: Context) {
            if (running) c.stopService(Intent(c, ConnectionService::class.java))
        }
    }
}

/**
 * Looks after background connections while the phone sleeps. The app's own timers stand still then, so a connection
 * that died without a word would stay dead. Android picks the moment, and may put it off to save power.
 */
class CheckUp : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ConnectionService.running) return
        schedule(context)
        // Keeps the phone awake until it's done, for 10 seconds at most.
        val pending = goAsync()
        context.graph.scope.launch(Dispatchers.Default) {
            try {
                context.graph.checkUp()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val EVERY = 15 * 60_000L

        private fun intent(c: Context) = PendingIntent.getBroadcast(c, 2, Intent(c, CheckUp::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        fun schedule(c: Context) = c.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + EVERY, intent(c))

        fun cancel(c: Context) = c.getSystemService(AlarmManager::class.java).cancel(intent(c))
    }
}
