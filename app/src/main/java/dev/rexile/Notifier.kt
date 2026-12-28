package dev.rexile

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.rexile.core.ActivityState
import dev.rexile.core.HostHub
import dev.rexile.core.HubSignal
import dev.rexile.core.LinkState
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
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(WAITING, "Waiting on you", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(FAILED, "Failed", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(DONE, "Finished work", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(MESSAGES, "Terminal notifications", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(CONNECTION, "Background connection", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
            ),
        )
        // The first one put a badge on the app's icon, which a channel can't take back.
        manager.deleteNotificationChannel("connection")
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
            hub, s.sessionId, s.blockId, channel,
            "${program.name.ifEmpty { "Program" }}: ${activityLabel(s.status.state, s.status.kind)}",
            text.ifEmpty { where }, where,
        )
    }

    fun message(hub: HostHub, s: HubSignal.Notification) =
        post(hub, s.sessionId, s.blockId, MESSAGES, s.title.ifEmpty { "Terminal" }, s.body, hub.host.name)

    private fun post(hub: HostHub, sessionId: String, blockId: String, channel: String, title: String, text: String, sub: String) {
        if (!allowed()) return
        val id = "${hub.host.id}/$blockId"
        shown += id
        // A program can change its state as fast as it can write. The news still shows, but only the first makes a sound.
        val now = android.os.SystemClock.elapsedRealtime()
        alerted.values.removeAll { now - it > 60_000 }
        val quiet = alerted[id]?.let { now - it < 8_000 } == true
        if (!quiet) alerted[id] = now
        manager.notify(
            id, 0,
            NotificationCompat.Builder(app, channel)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setSubText(sub)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open(app, hub.host.id, sessionId, blockId))
                .setAutoCancel(true)
                .setSilent(quiet)
                // Terminal text can be private, so a locked screen shows only that there's news.
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(NotificationCompat.Builder(app, channel).setSmallIcon(R.drawable.ic_stat).setContentTitle("Rexile").setContentText("A session has news").build())
                .build(),
        )
    }

    /** Takes back what someone has dealt with elsewhere, such as an approval given on the computer. */
    fun settle(hub: HostHub, blocks: Map<String, dev.rexile.core.BlockInfo>) {
        val prefix = "${hub.host.id}/"
        // A dropped connection says nothing about its terminals.
        if (hub.state.value.link != LinkState.Online) return
        waiting.keys.filter { it.startsWith(prefix) }.forEach { id ->
            val now = blocks[id.removePrefix(prefix)]?.main?.state
            if (now == waiting[id]) return@forEach
            manager.cancel(id, 0)
            waiting -= id
            shown -= id
        }
    }

    /** Takes back what's about a pane that's on screen now. The rest stays until someone gets to it. */
    fun seen(hub: HostHub, blockId: String) {
        val id = "${hub.host.id}/$blockId"
        if (shown.remove(id)) manager.cancel(id, 0)
        waiting -= id
    }

    /** Titles can start with a spinner or an icon from the terminal's font, which the system would draw as a box. */
    private fun withoutIcons(title: String) = title.codePoints()
        .filter { Character.getType(it) != Character.PRIVATE_USE.toInt() && Character.getType(it) != Character.OTHER_SYMBOL.toInt() }
        .collect({ StringBuilder() }, { b, c -> b.appendCodePoint(c) }, { a, b -> a.append(b) }).toString().trim()

    companion object {
        const val WAITING = "waiting"
        const val FAILED = "failed"
        const val DONE = "done"
        const val MESSAGES = "messages"
        const val CONNECTION = "background"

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
            .setContentText("Tells you when a program needs you")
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
