package dev.rexile

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Tells you when an agent needs you, while the app is away. */
class Notifier(private val app: Context) {
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val shown = HashSet<Int>()

    init {
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(WAITING, "Waiting on you", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(DONE, "Finished work", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(MESSAGES, "Terminal notifications", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(CONNECTION, "Background connection", NotificationManager.IMPORTANCE_LOW),
            ),
        )
    }

    private fun allowed() = android.os.Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun status(hub: HostHub, s: HubSignal.Status) {
        val block = hub.state.value.blocks[s.blockId]
        val program = Programs.find(block)
        val blocked = s.status.state != ActivityState.Done
        val where = listOfNotNull(hub.state.value.views[s.sessionId]?.label, hub.host.name).joinToString(" · ")
        post(
            hub, s.sessionId, s.blockId, if (blocked) WAITING else DONE,
            "${program.name.ifEmpty { "Program" }}: ${activityLabel(s.status.state, s.status.kind)}", s.status.message ?: s.status.title ?: where, where,
        )
    }

    fun message(hub: HostHub, s: HubSignal.Notification) =
        post(hub, s.sessionId, s.blockId, MESSAGES, s.title.ifEmpty { "Terminal" }, s.body, hub.host.name)

    private fun post(hub: HostHub, sessionId: String, blockId: String, channel: String, title: String, text: String, sub: String) {
        if (!allowed()) return
        val id = blockId.hashCode()
        shown += id
        manager.notify(
            id,
            NotificationCompat.Builder(app, channel)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setSubText(sub)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open(app, hub.host.id, sessionId, blockId))
                .setAutoCancel(true)
                // Terminal text can be private, so a locked screen shows only that there's news.
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(NotificationCompat.Builder(app, channel).setSmallIcon(R.drawable.ic_stat).setContentTitle("Rexile").setContentText("A session has news").build())
                .build(),
        )
    }

    fun clearSeen() {
        shown.forEach(manager::cancel)
        shown.clear()
    }

    companion object {
        const val WAITING = "waiting"
        const val DONE = "done"
        const val MESSAGES = "messages"
        const val CONNECTION = "connection"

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
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        runCatching {
            ServiceCompat.startForeground(this, 1, build(), if (android.os.Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        }.onFailure {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.launch {
            while (true) {
                delay(30_000)
                getSystemService(NotificationManager::class.java).notify(1, build())
            }
        }
        return START_NOT_STICKY
    }

    private fun build(): Notification {
        val on = graph.hubs.value.filter { it.state.value.link == LinkState.Online }
        val waiting = on.sumOf { h -> h.state.value.blocks.values.count { it.status?.state == ActivityState.Blocked } }
        val working = on.sumOf { h -> h.state.value.blocks.values.count { it.status?.state == ActivityState.Working } }
        val text = listOfNotNull(
            "$waiting waiting".takeIf { waiting > 0 }, "$working working".takeIf { working > 0 },
        ).joinToString(" · ").ifEmpty { "Watching for activity" }
        return NotificationCompat.Builder(this, Notifier.CONNECTION)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (on.isEmpty()) "Reconnecting" else "Connected to ${on.joinToString { it.host.name }}")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(0, "Disconnect", PendingIntent.getService(this, 1, Intent(this, ConnectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    override fun onDestroy() {
        running = false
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
