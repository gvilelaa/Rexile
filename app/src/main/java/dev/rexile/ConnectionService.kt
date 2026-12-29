package dev.rexile

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Typeface
import android.os.Build
import android.os.IBinder
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.rexile.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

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
        val notices = getSystemService(NotificationManager::class.java)
        var last = glance(graph.hubs.value)
        runCatching {
            ServiceCompat.startForeground(this, 1, build(last), if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        }.onFailure {
            running = false
            stopSelf()
            return START_NOT_STICKY
        }
        scope.launch {
            graph.network.collect { up ->
                if (up) CheckUp.schedule(this@ConnectionService) else CheckUp.cancel(this@ConnectionService)
            }
        }
        scope.launch(Dispatchers.Default) {
            graph.hubs.collectLatest { hubs ->
                if (hubs.none { it.host.enabled }) {
                    stopSelf()
                    return@collectLatest
                }
                // Coalesce bursts, and never wake the service for a notice that would say the same.
                combine(hubs.map { h -> h.state.map { (it.link == LinkState.Online) to Glance.of(h.host.id, it) }.distinctUntilChanged() }) { glance(hubs) }
                    .distinctUntilChanged().conflate().collect { next ->
                        if (next != last) {
                            last = next
                            // Someone who has hidden it doesn't need it drawn.
                            if (graph.notifier.arrives(Notifier.CONNECTION)) notices.notify(1, build(next))
                            delay(2_000)
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    private fun glance(hubs: List<HostHub>): Glance {
        val all = hubs.filter { it.host.enabled }.map { it.host to it.state.value }
        // What an unreachable host said last may no longer hold.
        return Glance.of(all.map { (h, s) -> h.name to (s.link == LinkState.Online) }, all.filter { it.second.link == LinkState.Online }.flatMap { (h, s) -> Glance.of(h.id, s) })
    }

    private fun build(g: Glance): Notification {
        val first = g.first
        val tap = if (first == null || first.sessionId.isEmpty()) Notifier.home(this) else Notifier.open(this, first.hostId, first.sessionId, first.blockId)
        val b = NotificationCompat.Builder(this, Notifier.CONNECTION)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(g.title)
            .setContentText(g.text)
            .setColor(if (first?.state == ActivityState.Blocked) Notifier.AMBER else Notifier.COLOR)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            // A quick trip to another app is over before Android shows it.
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(this, Notifier.CONNECTION).setSmallIcon(R.drawable.ic_stat).setColor(Notifier.COLOR).setContentTitle("Rexile stays connected").build())
            .setContentIntent(Notifier.home(this))
            .addAction(0, "Open", tap)
            .addAction(0, "Disconnect", PendingIntent.getService(this, 1, Intent(this, ConnectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE))
        val run = g.running
        if (run != null) {
            // With a known end it's what Android's live updates are for. Before Android 16 this is a plain progress bar.
            b.setContentTitle(if (g.lines.size == 1) "${run.name} is working" else g.title).setContentText("${run.what} · ${run.progress}%")
                .setStyle(NotificationCompat.ProgressStyle().setProgress(run.progress!!)).setProgress(100, run.progress, false)
                .setRequestPromotedOngoing(true).setShortCriticalText("${run.progress}%")
        } else if (g.lines.size > 1) {
            val style = NotificationCompat.InboxStyle()
            g.lines.take(LINES).forEach { l ->
                style.addLine(SpannableStringBuilder().append(l.name, StyleSpan(Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE).append(if (l.state == ActivityState.Blocked) "  Needs you: " else "  ").append(l.what))
            }
            if (g.lines.size > LINES) style.setSummaryText("${g.lines.size - LINES} more")
            b.setStyle(style)
        } else b.setStyle(NotificationCompat.BigTextStyle().bigText(g.text))
        return b.build()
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
        private const val LINES = 6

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
        if (!ConnectionService.running || !context.graph.network.value || context.graph.foreground.value) return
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
