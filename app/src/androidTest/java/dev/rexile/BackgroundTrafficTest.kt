package dev.rexile

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.arr
import dev.rexile.core.closeSession
import dev.rexile.core.newSession
import dev.rexile.core.newTab
import dev.rexile.core.objects
import dev.rexile.core.str
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the whole app transfers for each host: on opening, off screen, after drops and on coming back. The numbers go to
 * the log as COST. Skipped without `traffic`, because each run takes minutes. See docs/testing.md.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundTrafficTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val server = URI(rexServer)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val graph = context.graph

    /** Without a relay there's nothing in between that Android's own counters would count twice. */
    private val direct = args.getString("trafficDirect") == "true"

    private fun log(s: String) { Log.i("COST", s) }

    private fun osc(status: String) = "printf '\\033]7501;state=$status:app=claude\\033\\\\'"
    private fun title(name: String) = "printf '\\033]0;%s $name\\007'"
    private val spin = "s=(⠂ ⠐); n=0; spin() { ${title("Fix the login test")} \"\${s[n++%2]}\"; read -rst 1; }"

    /** Scripts that stand in for programs. They wait with `read`, because a new process would be one more event. */
    private val loads = mapOf(
        "rest" to null,
        "titles" to "$spin; while :; do spin; done",
        "progress" to "n=0; while :; do printf '\\033]9;4;1;%d\\007' \$((n++ % 100)); read -rst 1; done",
        "output" to "while :; do head -c 7500 /dev/urandom | base64; read -rst 1; done",
        // One turn a minute, with a question and a reply, as an agent that reports its status and has worked for a while.
        "agent" to """
            $spin
            for i in {1..900}; do echo "${'$'}i: ${'$'}RANDOM lines changed in src/module-${'$'}RANDOM/file-${'$'}i.kt, ${'$'}RANDOM left"; done
            while :; do
            ${osc("working")}; printf '\033]9;4;3\007'
            for i in {1..38}; do echo "reading file ${'$'}i"; spin; done
            printf '\033[2J\033[H\n${"─".repeat(50)}\n Bash command\n\n   npm test\n\n Do you want to proceed?\n ❯ 1. Yes\n   2. No\n'
            ${osc("blocked:kind=permission")}; read -rst 10
            ${osc("working")}
            for i in {1..8}; do spin; done
            printf '\n● All tests passed\n\n'; printf '\033]9;4;0\007'
            ${osc("done")}; read -rst 4
            done
        """.trimIndent(),
        // Two turns a minute of one that only shows it in its title.
        "silent" to """
            while :; do
            for i in {1..25}; do ${title("Print a test | work")} ⠸; read -rst 1; done
            printf '\033[2J\033[H• Tests passed.\n\n  Worked for 10s • 19:41\n'; printf '\033]0;Print a test | work\007'
            read -rst 5
            done
        """.trimIndent(),
    )

    private inner class Side(spec: String, val number: Int) {
        val load = spec.substringBefore('@')
        val ssh = spec.endsWith("+ssh")
        private val port = spec.substringAfter('@', "").removeSuffix("+ssh").toIntOrNull() ?: server.port
        private val web = "http://${server.host}:$port"
        val tally = WireTally()
        var net: BadNetwork? = null
        lateinit var host: Host
        lateinit var pane: Pair<String, String>
        private var made = emptyList<String>()

        val phone get() = checkNotNull(graph.hub(host.id))

        /** When each alert of this host was posted. Most are gone again a few seconds later. */
        val alerts: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        private suspend fun <T> atComputer(work: suspend (HostHub) -> T): T {
            val hub = HostHub(Host(name = "computer", addresses = listOf(web)), Router(AppStore(context), Tailscale(context), SshPrompts()), { ClientInfo("Rexile", "test", "test") }, scope)
            hub.start()
            withTimeout(10_000) { hub.state.first { it.link == LinkState.Online } }
            // Its own traffic mustn't count, so it leaves as soon as it's done.
            return try { work(hub) } finally { hub.stop(clean = true) }
        }

        suspend fun prepare(first: Side?) = atComputer { hub ->
            // Several hosts can share one server, and see the same sessions.
            if (first != null) pane = first.pane else {
                val sessions = List(4) { hub.newSession("traffic-$it").also { (s, _) -> hub.newTab(s) } }
                made = sessions.map { it.first }
                pane = sessions[0]
                delay(800)
                loads.getValue(load)?.let { script ->
                    val name = if (load == "silent") "codex" else "claude"
                    hub.ensureAttached(pane.first)
                    hub.terminal(pane.first, pane.second, "write") {
                        put("data", "exec -a $name bash <(echo ${Base64.encodeToString(script.toByteArray(), Base64.NO_WRAP)} | base64 -d)\r")
                    }
                }
            }
            val address = if (!ssh) URI(web) else {
                val socket = hub.call("server.status").arr("listeners").objects().firstNotNullOf { it.str("endpoint")?.takeIf { e -> e.startsWith("unix://") } }.removePrefix("unix://")
                URI(checkNotNull(args.getString("sshAddress")) { "scripts/test-ssh.sh prints sshAddress" }).let { URI(it.scheme, it.userInfo, it.host, it.port, socket, null, null) }
            }
            val to = if (direct) address else {
                val relay = BadNetwork(address.host, address.port, tally = tally).also { net = it }
                URI(address.scheme, address.userInfo, "127.0.0.1", URI(relay.url).port, address.path, null, null)
            }
            host = Host(name = "host $number", addresses = listOf("$to"))
        }

        /** One line for a phase, with the kinds of message in it. The next one starts from zero. */
        fun report(phase: String, seconds: Double, times: Int = 1) {
            val net = net ?: return
            val up = net.bytesUp.get()
            val down = net.bytesDown.get()
            val kinds = tally.take().entries.sortedByDescending { it.value.bytes }.joinToString { "${it.key} ×${it.value.messages}=${it.value.bytes}B" }
            log("traffic phase=$phase host=$number load=$load ssh=$ssh s=%.1f times=$times up=${up}B down=${down}B KBh=%.1f conns=${net.connections} alerts=${alerts.size} | $kinds".format(Locale.ROOT, seconds, (up + down) * 3.6 / seconds))
            net.reset()
            alerts.clear()
        }

        suspend fun clean() {
            if (made.isNotEmpty()) runCatching { atComputer { hub -> made.forEach { hub.closeSession(it) } } }
            net?.close()
        }
    }

    /** What Android counted for this app, with the headers of IP and TCP. It has no idea of hosts. */
    private inner class Uid {
        private fun read() = Process.myUid().let { longArrayOf(TrafficStats.getUidTxBytes(it), TrafficStats.getUidRxBytes(it), TrafficStats.getUidTxPackets(it), TrafficStats.getUidRxPackets(it)) }
        private var last = read()
        fun report(phase: String, seconds: Double) {
            val now = read()
            val (up, down, sent, got) = List(4) { now[it] - last[it] }
            last = now
            log("android phase=$phase direct=$direct s=%.1f up=${up}B down=${down}B packets=$sent/$got KBh=%.1f".format(Locale.ROOT, seconds, (up + down) * 3.6 / seconds))
        }
    }

    private suspend fun until(what: String, ms: Long, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!done()) {
            check(SystemClock.elapsedRealtime() < end) { "Never got to: $what" }
            delay(20)
        }
    }

    private fun shell(command: String) =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }

    private fun show() = context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    @Test fun measuresEachPhase() = runBlocking {
        val specs = args.getString("traffic")
        assumeTrue("Pass -e traffic rest,titles to measure", specs != null)
        assumeTrue("The app has hosts of its own", graph.store.hosts.value.isEmpty())
        val keep = args.getString("trafficKeep") != "false"
        val minutes = args.getString("trafficMinutes")?.toDouble() ?: 8.0
        val cuts = args.getString("trafficCuts")?.toInt() ?: 0
        val doze = args.getString("trafficDoze") == "true"
        val original = graph.store.settings.value
        val sides = ArrayList<Side>()
        val key = args.getString("sshKey")?.let { graph.store.importKey("Traffic", String(Base64.decode(it, Base64.DEFAULT)), "") }
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        val trust = scope.launch { graph.sshPrompts.pending.collect { l -> l.forEach { it.answer.complete(true) } } }
        var activity: android.app.Activity? = null
        try {
            graph.store.updateSettings { Settings(onboardingComplete = true, opening = false, tipsRead = 100, manualKeyboard = true, keepConnected = keep, followRex = args.getString("trafficFollowRex") != "false") }
            specs!!.split(',').forEachIndexed { i, spec ->
                sides += Side(spec, i + 1).apply { prepare(sides.firstOrNull { it.load == load && spec.removeSuffix("+ssh") == specs.split(',')[it.number - 1].removeSuffix("+ssh") }) }
            }
            sides.forEach { it.host = key?.let { k -> it.host.copy(ssh = it.host.ssh.copy(keys = listOf(k.id))) } ?: it.host }
            delay(3_000)
            val uid = Uid()
            var at = SystemClock.elapsedRealtime()
            fun report(phase: String, times: Int = 1) {
                val now = SystemClock.elapsedRealtime()
                val seconds = (now - at) / 1000.0
                at = now
                sides.forEach { it.report(phase, seconds, times) }
                uid.report(phase, seconds)
            }
            log("traffic start keep=$keep minutes=$minutes cuts=$cuts doze=$doze notices=${manager.areNotificationsEnabled()} android=${android.os.Build.VERSION.SDK_INT}")

            scope.launch {
                while (true) {
                    for (n in manager.activeNotifications) sides.firstOrNull { n.tag == "${it.host.id}/${it.pane.second}" }?.alerts?.add(n.postTime)
                    delay(500)
                }
            }
            // The first host's terminal is on screen, as when someone has just used it.
            sides.forEach { graph.store.putHost(it.host) }
            val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
            show()
            activity = checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 10_000))
            val window = withTimeout(10_000) { graph.activeWindow.first { it != null }!! }
            sides.forEach { s -> withTimeout(30_000) { s.phone.state.first { it.link == LinkState.Online && it.findBlock(s.pane.second) != null } } }
            instrumentation.runOnMainSync { sides[0].run { window.open(phone, pane.first, pane.second) } }
            delay(8_000)
            report("open")

            instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            until("the background", 10_000) { !graph.foreground.value }
            // The app hangs up after 20 seconds without Keep Connected.
            delay(25_000)
            assertEquals(keep, ConnectionService.running)
            report("leave")

            // Nothing is left of this once the test ends. It says so in the log if Android refused.
            if (doze) log("traffic doze: ${shell("cmd deviceidle force-idle deep")}, ${shell("cmd deviceidle get deep")}")
            val start = SystemClock.elapsedRealtime()
            val length = (minutes * 60_000).toLong()
            var minute = 1
            while (true) {
                val next = minOf(minute * 60_000L, length)
                delay(start + next - SystemClock.elapsedRealtime())
                if (next == length) break
                log("traffic minute=$minute " + sides.joinToString(" ") { s -> s.net?.let { "${s.number}:${it.bytesUp}/${it.bytesDown}" }.orEmpty() })
                minute++
            }
            if (doze) log("traffic doze at the end: ${shell("cmd deviceidle get deep")}")
            report("away")
            if (doze) shell("cmd deviceidle unforce")

            if (cuts > 0) {
                repeat(cuts) {
                    val before = sides.map { it.phone.state.value.connectedAt }
                    sides.forEach { it.net!!.cut() }
                    sides.forEachIndexed { i, s -> withTimeout(60_000) { s.phone.state.first { it.link == LinkState.Online && it.connectedAt > before[i] } } }
                    // After less than 20 seconds online, the next try would wait longer each time.
                    delay(21_000)
                }
                report("cuts", cuts)
            }

            // Android hands over the alarm for a check when it likes. This is what the check itself does.
            if (keep) {
                delay(21_000)
                report("quiet")
                graph.checkUp()
                delay(500)
                report("check")
            }

            show()
            until("the foreground", 10_000) { graph.foreground.value }
            sides.forEach { s -> withTimeout(30_000) { s.phone.state.first { it.link == LinkState.Online } } }
            delay(10_000)
            report("return")
        } finally {
            trust.cancel()
            if (doze) shell("cmd deviceidle unforce")
            instrumentation.runOnMainSync { activity?.finish(); ConnectionService.stop(context) }
            sides.forEach { s -> runCatching { graph.store.removeHost(s.host.id) } }
            graph.store.updateSettings { original }
            key?.let { graph.store.removeKey(it.id) }
            sides.forEach { it.clean() }
            scope.cancel()
        }
    }
}
