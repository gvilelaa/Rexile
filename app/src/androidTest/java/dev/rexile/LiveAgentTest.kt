package dev.rexile

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ActivityState
import dev.rexile.core.ClientInfo
import dev.rexile.core.HostHub
import dev.rexile.core.HubSignal
import dev.rexile.core.LinkState
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.ui.Answers
import java.net.URI
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** How agents are, on screen and off, and the alerts that come of it. */
@RunWith(AndroidJUnit4::class)
class LiveAgentTest : LiveServer() {
    @Test fun receivesAgentEventsWhileTerminalIsPausedAndRestoresOutput() = runBlocking {
        val t = open()
        try {
            val first = t.terminal.value
            t.stream(false)
            delay(500)
            t.type("echo background-output\n")
            t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude:msg=QWxsb3c/\\033\\\\'\n")
            val state = withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status != null } }
            assertEquals("Allow?", state.blocks[t.blockId]?.status?.message)
            assertTrue("background-output" !in text(t))
            t.stream(true)
            waitFor(t, "background-output")
            // It went on where it stopped, instead of loading everything again.
            assertTrue(t.terminal.value === first)
        } finally {
            t.close()
        }
    }

    /** No OSC 7501 until the very end. The foreground process owns the signals, never the shell. */
    @Test fun followsAnAgentWithoutStatusReports() = runBlocking {
        val t = open()
        val alerts = java.util.concurrent.CopyOnWriteArrayList<ActivityState>()
        val watching = scope.launch {
            hub.signals.collect {
                if (it is HubSignal.Status && it.blockId == t.blockId) alerts += it.status.state
            }
        }
        try {
            val script = """
                read -rsn1 k
                printf '\033]0;⠸ Print a test | work\007'
                read -rsn1 k
                printf '\033[2J\033[HWould you like to proceed?\n› 1. Yes (y)\n  2. No (esc)\n'
                printf '\033]0;[ ! ] Action Required | Print a test | work\007'
                read -rsn1 k
                printf '\033]0;[ . ] Action Required | Print a test | work\007'
                printf '\033]0;⠇ Print a test | work\007'
                read -rsn1 k
                printf '\033[2J\033[H• Tests passed.\n\n  Worked for 10s • 19:41\n'
                printf '\033]0;Print a test | work\007'
                read -rsn1 k
                printf '\033]7501;state=idle:app=codex\007'
                printf '\033]0;⠸ Print a test | work\007'
                read -rsn1 k
            """.trimIndent()
            val encoded = Base64.encodeToString(script.toByteArray(), Base64.NO_WRAP)
            t.type("(exec -a codex bash <(echo $encoded | base64 -d))\n")
            withTimeout(8_000) { hub.state.first { it.blocks[t.blockId]?.program?.logo == "codex" } }
            suspend fun step(state: ActivityState) {
                t.type("x")
                withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status?.let { s -> s.inferred && s.state == state } == true } }
            }
            step(ActivityState.Working)
            step(ActivityState.Blocked)
            assertEquals(null, Answers.read(hub, t.sessionId, t.blockId))
            step(ActivityState.Working)
            step(ActivityState.Done)
            t.type("x")
            withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.statuses?.get("")?.state == ActivityState.Idle } }
            delay(500)
            assertEquals(null, hub.state.value.blocks[t.blockId]?.status)
            assertEquals(listOf(ActivityState.Blocked, ActivityState.Done), alerts.toList())
        } finally {
            watching.cancel()
            t.close()
        }
    }

    /** OpenCode's idle record must survive the separate observation of the final reply. */
    @Test fun followsOpenCodeThroughIdle() = runBlocking {
        val t = open()
        try {
            val script = """
                read -rsn1 k
                printf '\033]7501;state=working:app=opencode\007'
                read -rsn1 k
                printf '\033[2J\033[HAll tests passed.\n\n Build · Test · 2.0s · 2.0s ttft\n\n  ┃\n  ┃\n  ┃\n  ┃  Build · Test\n'
                printf '\033]7501;state=idle:app=opencode\007'
                read -rsn1 k
                printf '\033]7501;state=working:app=opencode\007'
                read -rsn1 k
                printf '\033[2J\033[HStopped.\n\n Build · Test · 1.0s · interrupted\n\n  ┃\n  ┃\n  ┃\n  ┃  Build · Test\n'
                printf '\033]7501;state=idle:app=opencode\007'
                read -rsn1 k
            """.trimIndent()
            val encoded = Base64.encodeToString(script.toByteArray(), Base64.NO_WRAP)
            t.type("(exec -a opencode bash <(echo $encoded | base64 -d))\n")
            withTimeout(8_000) { hub.state.first { it.blocks[t.blockId]?.program?.logo == "opencode" } }
            suspend fun step(state: ActivityState) {
                t.type("x")
                withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.statuses?.get("")?.state == state } }
            }
            step(ActivityState.Working)
            step(ActivityState.Idle)
            val done = withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status?.inferred == true } }.blocks[t.blockId]!!
            assertEquals(ActivityState.Idle, done.statuses[""]?.state)
            assertEquals(ActivityState.Done, done.status?.state)
            assertEquals("All tests passed.", done.status?.message)
            step(ActivityState.Working)
            step(ActivityState.Idle)
            delay(600)
            assertEquals(null, hub.state.value.blocks[t.blockId]?.status)
        } finally {
            t.close()
        }
    }

    /** An agent at work turns its title every second. Away from the screen that costs no update and no request. */
    @Test fun staysQuietInTheBackgroundUntilSomethingMatters() = runBlocking {
        val u = URI(server)
        val net = BadNetwork(u.host, u.port)
        val phone = HostHub(Host(name = "phone", addresses = listOf(net.url)), Router(AppStore(context), Tailscale(context), SshPrompts()), { ClientInfo("Rexile", "test", "phone") }, scope)
        val t = open()
        try {
            phone.start()
            withTimeout(10_000) { phone.state.first { it.blocks[t.blockId]?.process != null } }
            delay(1_000)
            phone.background = true
            var updates = 0
            val count = scope.launch { phone.state.collect { updates++ } }
            delay(200)
            net.reset()
            updates = 0
            t.type("for i in 1 2 3 4 5 6 7 8 9 10; do printf \"\\033]0;Step \$i\\007\"; sleep 0.3; done\n")
            delay(4_500)
            assertEquals(0, updates)
            assertEquals("$net", 0, net.messages)
            // What needs a person comes through at once.
            val alert = scope.async { withTimeout(5_000) { phone.signals.first { it is HubSignal.Status } } }
            delay(100)
            t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude:msg=QWxsb3c/\\033\\\\'\n")
            assertEquals(t.blockId, (alert.await() as HubSignal.Status).blockId)
            // And everything is up to date again once someone looks.
            phone.background = false
            withTimeout(3_000) { phone.state.first { it.blocks[t.blockId]?.title != null } }
            count.cancel()
        } finally {
            phone.stop(clean = true)
            net.close()
            t.close()
        }
    }

    /** Opt in as for the test below. */
    @Test fun openAppPostsAlertsForPanesOffScreen() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testAlerts") == "true")
        val graph = context.graph
        assumeTrue(graph.store.hosts.value.isEmpty())
        val original = graph.settings.value
        val manager = context.getSystemService(NotificationManager::class.java)
        assertTrue(manager.areNotificationsEnabled())
        val t = open()
        val host = hub.host.copy(addresses = listOf(server))
        val activity = launchApp()
        fun alerts(channel: String) = manager.activeNotifications.any { it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == channel }
        try {
            graph.store.updateSettings { it.copy(notifyActivity = true) }
            graph.store.hosts.update { listOf(host) }
            val observer = withTimeout(5_000) { graph.hubs.first { it.isNotEmpty() }.first() }
            withTimeout(10_000) { observer.state.first { it.link == LinkState.Online } }
            assertTrue(graph.foreground.value)
            t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude\\033\\\\'\n")
            withTimeout(5_000) { while (!alerts(Notifier.WAITING)) delay(50) }
            t.type("printf '\\033]7501;state=done:app=claude:msg=RG9uZQ==\\033\\\\'\n")
            withTimeout(5_000) { while (!alerts(Notifier.DONE)) delay(50) }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.finish() }
            graph.store.hosts.update { emptyList() }
            graph.store.updateSettings { original }
            manager.cancel("${host.id}/${t.blockId}", 0)
            t.close()
        }
    }

    /** Opt in only on an empty test install with notification permission. */
    @Test fun backgroundServicePostsAgentAlert() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testAlerts") == "true")
        val graph = context.graph
        assumeTrue(graph.store.hosts.value.isEmpty())
        val original = graph.settings.value
        val manager = context.getSystemService(NotificationManager::class.java)
        assertTrue(manager.areNotificationsEnabled())
        val t = open()
        val net = URI(server).let { BadNetwork(it.host, it.port) }
        val host = hub.host.copy(addresses = listOf(net.url))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screenOff = InstrumentationRegistry.getArguments().getString("testAlertsScreenOff") == "true"
        val power = context.getSystemService(android.os.PowerManager::class.java)
        fun key(name: String) = instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_$name").close()
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            graph.store.updateSettings { it.copy(keepConnected = true, notifyActivity = true) }
            graph.store.hosts.update { listOf(host) }
            val observer = withTimeout(5_000) { graph.hubs.first { it.isNotEmpty() }.first() }
            withTimeout(10_000) { observer.state.first { it.link == LinkState.Online } }
            instrumentation.runOnMainSync { activity.finish() }
            withTimeout(5_000) { while (!ConnectionService.running) delay(50) }
            if (screenOff) {
                key("SLEEP")
                withTimeout(5_000) { while (power.isInteractive) delay(50) }
            }
            t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude:msg=QWxsb3c/\\033\\\\'\n")
            withTimeout(5_000) {
                while (manager.activeNotifications.none {
                    it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == Notifier.WAITING
                }) delay(50)
            }
            val alert = manager.activeNotifications.first { it.tag == "${host.id}/${t.blockId}" }.notification
            assertEquals("Claude Code needs you", alert.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            if (android.os.Build.VERSION.SDK_INT >= 30) assertEquals(Notifier.CONTACT + "Claude Code needs you", alert.shortcutId)
            for (kind in listOf(Notifier.WAITING, Notifier.FAILED, Notifier.DONE, Notifier.MESSAGES)) assertTrue(kind, graph.notifier.popsUp(kind))
            // The agent says the same in a message of its own, which doesn't take the alert's place.
            t.type("printf '\\033]9;Claude is waiting for your input\\007'\n")
            delay(700)
            assertEquals(Notifier.WAITING, manager.activeNotifications.single { it.tag == "${host.id}/${t.blockId}" }.notification.channelId)
            // Approved on the computer, so there's nothing left to tell.
            t.type("printf '\\033]7501;state=working:app=claude\\033\\\\'\n")
            withTimeout(5_000) { while (manager.activeNotifications.any { it.tag == "${host.id}/${t.blockId}" }) delay(50) }
            // A subagent's news isn't the agent's.
            t.type("printf '\\033]7501;state=done:id=sub:app=claude\\033\\\\'\n")
            withTimeout(5_000) { observer.state.first { it.blocks[t.blockId]?.statuses?.containsKey("sub") == true } }
            delay(500)
            assertTrue(manager.activeNotifications.none { it.tag == "${host.id}/${t.blockId}" })
            // The main agent finishes without a message. The service can still fetch its last reply.
            t.type("printf '\\n● All tests passed\\n\\033]7501;state=done:app=claude\\033\\\\'\n")
            withTimeout(7_000) {
                while (manager.activeNotifications.none {
                    it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == Notifier.DONE
                }) delay(50)
            }
            val done = manager.activeNotifications.single { it.tag == "${host.id}/${t.blockId}" }.notification
            assertEquals("Claude Code is done", done.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            // Where it was comes last, on a line of its own.
            assertEquals("All tests passed", done.extras.getCharSequence(Notification.EXTRA_TEXT).toString().lines().first())
            if (screenOff) assertTrue(!power.isInteractive)
            t.type("printf '\\033]7501;state=working:app=claude\\033\\\\'\n")
            withTimeout(5_000) { while (manager.activeNotifications.any { it.tag == "${host.id}/${t.blockId}" }) delay(50) }
            // One that failed says so, and the agent's news outlives what its subagents do next.
            t.type("printf '\\033]7501;state=error:app=claude:msg=T29wcw==\\033\\\\'\n")
            withTimeout(5_000) {
                while (manager.activeNotifications.none { it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == Notifier.FAILED }) delay(50)
            }
            // While disconnected the server advances to Done. Bootstrap must
            // recover that change even if no further events arrive.
            graph.network.value = false
            net.cut()
            withTimeout(5_000) { observer.state.first { it.link != LinkState.Online } }
            manager.cancel("${host.id}/${t.blockId}", 0)
            t.type("printf '\\033]7501;state=done:app=claude:msg=RG9uZQ==\\033\\\\'\n")
            withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status?.state == ActivityState.Done } }
            delay(1_500)
            assertTrue(observer.state.value.link != LinkState.Online)
            graph.network.value = true
            observer.checkUp()
            withTimeout(10_000) {
                while (manager.activeNotifications.none {
                    it.tag == "${host.id}/${t.blockId}" && it.notification.channelId == Notifier.DONE
                }) delay(50)
            }
            if (screenOff) assertTrue(!power.isInteractive)
        } finally {
            if (screenOff) key("WAKEUP")
            graph.network.value = true
            instrumentation.runOnMainSync { activity.finish(); ConnectionService.stop(context) }
            graph.store.hosts.update { emptyList() }
            graph.store.updateSettings { original }
            manager.cancel("${host.id}/${t.blockId}", 0)
            net.close()
            t.close()
            delay(300)
        }
    }

    @Test fun reportsProgramStatus() = runBlocking {
        val t = open()
        t.type("printf '\\033]7501;state=blocked:kind=permission:app=claude:msg=QWxsb3c/\\033\\\\'\n")
        val s = withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.status != null } }.blocks[t.blockId]!!.status!!
        assertEquals("Allow?", s.message)
        assertNotNull(s.app)
        t.close()
    }

    /** The time between a program's report and its removal is the program's. Only its end may shorten it. */
    @Test fun followsProgressReports() = runBlocking {
        val t = open()
        try {
            fun progress() = hub.state.value.blocks[t.blockId]?.status?.progress
            suspend fun shownFor(command: String): Long {
                t.type(command + "\n")
                withTimeout(10_000) { while (progress() != 40) delay(20) }
                val since = System.nanoTime()
                withTimeout(10_000) { while (hub.state.value.blocks[t.blockId]?.status != null) delay(20) }
                return (System.nanoTime() - since) / 1_000_000
            }
            // The shell reports and then starts another program.
            val removed = shownFor("printf '\\033]9;4;1;40\\007'; sleep 2; printf '\\033]9;4;0\\007'")
            // The server says nothing about the progress of a program that dies.
            val killed = shownFor("bash -c 'printf \"\\033]9;4;1;40\\007\"; sleep 2; kill -9 \$\$'")
            Log.i("COST", "progress removed=${removed}ms killed=${killed}ms")
            assertTrue("Shown for $removed ms of 2000", removed in 1_500..3_500)
            assertTrue("Shown for $killed ms of 2000", killed in 1_500..3_500)
        } finally {
            t.close()
        }
    }

    /** In the background edits wait for someone to look, and only the latest of a kind is kept. */
    @Test fun progressIsCurrentAfterTheBackground() = runBlocking {
        val t = open()
        try {
            suspend fun away(command: String, ms: Long): Int? {
                hub.background = true
                t.type(command + "\n")
                delay(ms)
                hub.background = false
                delay(500)
                return hub.state.value.blocks[t.blockId]?.report?.progress
            }
            assertEquals("Kept for a program that died", null, away("bash -c 'printf \"\\033]9;4;1;30\\007\"; sleep 1; kill -9 \$\$'", 2_000))
            assertEquals("Lost for a program that runs", 40, away("bash -c 'printf \"\\033]9;4;1;40\\007\"; sleep 4; true'", 1_500))
            withTimeout(10_000) { while (hub.state.value.blocks[t.blockId]?.report != null) delay(50) }
        } finally {
            hub.background = false
            t.close()
        }
    }
}
