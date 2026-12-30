package dev.rexile

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ClientInfo
import dev.rexile.core.GridSize
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import dev.rexile.term.Themes
import dev.rexile.ui.Controller
import dev.rexile.ui.Screen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opens and closes batches of terminals, and tells apart the three things that keep memory in use afterwards: terminals
 * that the app keeps ready, terminals that nobody freed, and memory that malloc holds although it's free. Needs a debug
 * build and a Rex server. See "Memory after closing" in docs/testing.md.
 */
@RunWith(AndroidJUnit4::class)
class TerminalMemoryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val graph = context.graph
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val rounds = arguments.getString("memoryRounds")?.toInt() ?: 2
    private val warm = if (context.getSystemService(ActivityManager::class.java).isLowRamDevice) 2 else 6

    private fun log(s: String) { Log.i("COST", s) }
    private fun counts() = checkNotNull(NativeCounts.now())
    private fun pumps() = Thread.getAllStackTraces().keys.count { it.name == "term-pump" && it.isAlive }

    private suspend fun await(what: String, ms: Long, done: suspend () -> Boolean) {
        withTimeoutOrNull(ms) { while (!done()) delay(20) } ?: throw AssertionError("Waited ${ms}ms for $what: ${counts()} pumps=${pumps()}")
    }

    private fun rest() {
        repeat(2) {
            Runtime.getRuntime().gc()
            Runtime.getRuntime().runFinalization()
            Thread.sleep(100)
        }
    }

    private enum class Size(val command: String, val panes: Int) {
        Small("seq 200", 8),
        Medium("head -c 2700000 /dev/urandom | base64 -w 78", 6),
        Text("head -c 4000000 /dev/urandom | base64 -w 78", 3),
        Images(
            """for i in $(seq 8); do head -c 3145728 /dev/urandom | base64 -w 4096 | awk -v i=${'$'}i 'NR==1{k="a=T,q=2,f=24,s=1024,v=1024,c=40,r=10,i=" i ","}""" +
                """NR>1{printf "\033_G%sm=1;%s\033\\",k,p;k=""}{p=$0}END{printf "\033_G%sm=0;%s\033\\\n",k,p}'; done""",
            2,
        ),
    }

    /** How much of a terminal there is before it's closed. */
    private enum class Until { Asked, Screen, Whole }

    private class Panes(val hub: HostHub, val of: Map<Size, List<Pair<String, String>>>)

    /** A hub of its own, without a window, and panes of each size. */
    private fun panes(vararg sizes: Size, test: suspend Panes.() -> Unit) = runBlocking {
        assumeTrue("Needs a debug build, which counts", NativeCounts.now() != null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val hub = HostHub(Host(name = "memory", addresses = listOf(server)), Router(graph.store, Tailscale(context), SshPrompts()), { ClientInfo("Rexile", "test", "memory") }, scope)
        val made = ArrayList<String>()
        try {
            hub.start()
            withTimeout(10_000) { hub.state.first { it.link == LinkState.Online } }
            val of = sizes.associateWith { size ->
                List(size.panes) { i ->
                    hub.newSession("memory-$size-$i").also { (sid, bid) ->
                        made += sid
                        // The size that they're shown in, so that opening them lays nothing out again.
                        TerminalSession(hub, sid, bid, { Themes.builtIn[0] }, {}, scope, initiallyActive = false).run {
                            setGrid(GRID); setOwning(true); delay(400); close()
                        }
                        hub.terminal(sid, bid, "write") { put("data", JsonPrimitive(size.command + "; echo filled-''up\r")) }
                    }
                }
            }
            for ((sid, bid) in of.values.flatten()) await("a program to finish", 60_000) { hub.previewEnd(sid, bid, 2_000)?.contains("filled-up") == true }
            Panes(hub, of).test()
        } finally {
            NativeCounts.purges(true)
            withContext(Dispatchers.Main) { graph.trimIdle() }
            withTimeoutOrNull(10_000) { made.forEach { sid -> runCatching { hub.call("session.destroy") { put("session_id", JsonPrimitive(sid)) } } } }
            hub.stop(clean = true)
            scope.cancel()
        }
    }

    /** Opens them together, as a split does, and closes nothing. */
    private suspend fun Panes.open(which: List<Pair<String, String>>, until: Until = Until.Whole): List<TerminalSession> {
        val all = withContext(Dispatchers.Main) {
            which.map { (sid, bid) -> graph.terminal(hub, sid, bid) }.onEach { t ->
                t.holders++
                hub.show(t.blockId, true)
                t.setGrid(GRID)
                t.setOwning(true)
                t.stream(true)
            }
        }
        val f = NativeTerminal.Frame()
        if (until == Until.Asked) await("the first stream", 20_000) { counts().owners > 0 }
        else for (t in all) await("a terminal", 90_000) { t.state.value == StreamState.Live && t.terminal.value?.update(f) == true && !(until == Until.Whole && f.restoring) }
        return all
    }

    private suspend fun Panes.leave(all: List<TerminalSession>) = withContext(Dispatchers.Main) {
        for (t in all) {
            hub.show(t.blockId, false)
            t.setOwning(false)
            graph.releaseTerminal(t)
        }
        yield()
    }

    private suspend fun trim() {
        withContext(Dispatchers.Main) { graph.trimIdle() }
        await("everything to be freed", 10_000) { counts().owners == 0L && pumps() == 0 }
    }

    /**
     * Sizes alternate, so that small terminals come to lie in the holes that large ones leave. After each batch there are
     * at most the terminals that the app keeps ready, and after those go too, nothing: whatever is resident then is
     * malloc's. The library's blocks may not grow from round to round either.
     */
    @Test fun batchesLeaveNoTerminalBehind() = panes(Size.Small, Size.Text, Size.Images) {
        val small = of.getValue(Size.Small)
        val text = of.getValue(Size.Text)
        val images = of.getValue(Size.Images)
        class Batch(val name: String, val panes: List<Pair<String, String>>, val until: Until = Until.Whole)
        val batches = listOf(
            Batch("small", small),
            Batch("text", text),
            Batch("images", images),
            Batch("mixed", small.zip(text + images) { a, b -> listOf(a, b) }.flatten()),
            Batch("halfway", images + text, Until.Screen),
            Batch("at once", images + text, Until.Asked),
            Batch("small again", small),
        )
        // Caches and pools fill the first time.
        for (b in batches) leave(open(b.panes, b.until)).also { trim() }
        rest()
        val start = counts()
        val before = NativeCounts.Layers()
        assertTrue("$start", start.none())
        log("memory start $start $before")
        val ends = ArrayList<NativeCounts>()
        repeat(rounds) { round ->
            for (b in batches) {
                val all = open(b.panes, b.until)
                val f = NativeTerminal.Frame()
                val loading = all.count { it.terminal.value?.update(f) == true && f.restoring }
                // A search belongs to its terminal and is still there when that closes.
                if (b.panes === text) all.forEach { it.terminal.value!!.run { find("AB"); findMore(IntArray(2)) } }
                val opened = counts() - start
                // The program can end, which closes the pane under its view.
                val ended = if (b.until == Until.Whole) 0 else 1
                if (ended > 0) withContext(Dispatchers.Main) { graph.closeTerminal(hub.host.id, all[0].blockId) }
                leave(all)
                val ready = minOf(warm, all.size - ended).toLong()
                await("the older ones to go", 10_000) { counts().owners <= ready }
                val kept = counts() - start
                if (b.until != Until.Asked) assertEquals("Kept ready after ${b.name}", ready, kept.owners)
                val held = NativeCounts.Layers()
                trim()
                rest()
                val closed = counts() - start
                log("memory round=$round ${b.name} loading=$loading opened[$opened] kept[$kept $held] closed[$closed ${NativeCounts.Layers()}]")
                assertTrue("Left after ${b.name}: $closed", closed.none())
                ends += closed
            }
        }
        val first = ends.take(batches.size).last()
        val last = ends.last()
        assertTrue("Grows with each round: $first, then $last", last.blocks - first.blocks < rounds * 2L + 8 && last.bytes - first.bytes < 64 * 1024)
    }

    /**
     * Half a dozen panes of a few megabytes leave as much free memory in malloc as a single large one, so closing them has
     * to give it back too. Scudo does that by itself. On a phone with jemalloc about 90 MiB stayed.
     */
    @Test fun severalModestTerminalsGiveTheirMemoryBack() = panes(Size.Medium) {
        val medium = of.getValue(Size.Medium)
        suspend fun close(): NativeCounts.Layers {
            leave(open(medium))
            trim()
            rest()
            return NativeCounts.Layers()
        }
        close()
        NativeCounts.mallopt(NativeCounts.M_PURGE, 0)
        val before = NativeCounts.Layers()
        val start = counts()
        val after = close()
        log("memory modest scudo=${after.scudo} closed[${counts() - start}] before[$before] after[$after]")
        assertTrue("Holds $after, and held $before", after.malloc - before.malloc < 24 * 1024)
    }

    /** What stays while the app keeps its ready terminals: the decoders go once the server would refuse to resume, and the number never grows. */
    @Test fun readyTerminalsStayWithinTheirLimit() = panes(Size.Small, Size.Text, Size.Images) {
        val order = of.values.flatten()
        val start = counts()
        repeat(rounds * 2) { round ->
            for (some in order.shuffled(java.util.Random(round.toLong())).chunked(3)) leave(open(some))
            await("the older ones to go", 10_000) { counts().owners == warm.toLong() }
            log("memory ready round=$round [${counts() - start}] pumps=${pumps()} ${NativeCounts.Layers()}")
        }
        val at = System.nanoTime()
        await("the decoder threads to stop", 120_000) { pumps() == 0 }
        val parked = counts() - start
        log("memory ready parked after ${(System.nanoTime() - at) / 1_000_000}ms [$parked] ${NativeCounts.Layers()}")
        assertEquals(warm.toLong(), parked.terminals)
        assertEquals(0L, parked.decoders)
        trim()
        rest()
        val closed = counts() - start
        log("memory ready closed [$closed] ${NativeCounts.Layers()}")
        assertTrue("$closed", closed.none())
    }

    /**
     * The app itself: panes that go before their history is there, a turn with each of them, thumbnails, and a second
     * window that holds a terminal after the first has left it.
     */
    @Test fun windowsAndTurnsLeaveNoTerminalBehind() = runBlocking {
        assumeTrue("Needs a debug build, which counts", NativeCounts.now() != null)
        val store = graph.store
        assumeTrue("Needs an app without hosts", store.hosts.value.isEmpty())
        val settings = store.settings.value
        store.updateSettings { Settings(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = settings.defaults, manualKeyboard = true, followRex = false, smoothResize = true) }
        val host = Host(name = "Memory", addresses = listOf(server))
        store.putHost(host)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val made = ArrayList<Pair<String, String>>()
        var hub: HostHub? = null
        try {
            val c = graph.activeWindow.first { it != null }!!
            hub = graph.hubs.first { all -> all.any { it.host.id == host.id } }.first { it.host.id == host.id }
            withTimeout(15_000) { hub.state.first { it.link == LinkState.Online } }
            for (size in listOf(Size.Small, Size.Images, Size.Small, Size.Text)) made += hub.newSession("memory $size").also { (sid, bid) ->
                hub.newTab(sid)
                hub.terminal(sid, bid, "write") { put("data", JsonPrimitive(size.command + "; echo filled-''up\r")) }
            }
            for ((sid, bid) in made) await("a program to finish", 60_000) { hub.previewEnd(sid, bid, 2_000)?.contains("filled-up") == true }

            fun views(of: Activity): List<TerminalView> {
                fun all(v: View): List<TerminalView> = if (v is TerminalView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty()
                return all(of.window.decorView)
            }
            suspend fun shows(of: Activity, bid: String) = await("a pane in view", 20_000) {
                withContext(Dispatchers.Main) { views(of).any { v -> v.session()?.let { it.blockId == bid && it.terminal.value != null } == true } }
            }
            suspend fun left() = withContext(Dispatchers.Main) { views(activity).none { it.session() != null } }

            var copies = 0
            var firstLeft = 0
            suspend fun turn(to: Int) { withContext(Dispatchers.Main) { activity.requestedOrientation = to } }

            suspend fun round(number: Int): NativeCounts {
                for ((sid, bid) in made) {
                    withContext(Dispatchers.Main) { c.open(hub, sid, bid) }
                    shows(activity, bid)
                    // Some layouts for a window on its side make a new view for the same terminal.
                    turn(if (number % 2 == 0) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
                    delay(900)
                    // Smooth resizing shows a reflowed copy for a moment, which the view owns. Leave with it on screen.
                    val open = counts().owners
                    store.updateSettings { it.copy(fontSize = if (it.fontSize == 9f) 12f else 9f) }
                    if (withTimeoutOrNull(500) { while (counts().owners <= open) delay(2) } != null) copies++
                    if (number % 3 == 0) turn(if (number % 2 == 0) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
                    withContext(Dispatchers.Main) { c.home() }
                    delay(300)
                }
                val (sid, bid) = made[1]
                withContext(Dispatchers.Main) { c.push(Screen.Overview(hub.host.id, sid)) }
                delay(1_200)
                withContext(Dispatchers.Main) { c.open(hub, sid, bid) }
                shows(activity, bid)
                withContext(Dispatchers.Main) { WorkspaceActivity.launch(activity, Screen.Terminal(hub.host.id, sid, bid)) }
                val second = withTimeout(10_000) { graph.activeWindow.first { it != null && it !== c }!! }.context as Activity
                try {
                    shows(second, bid)
                    // The first window goes elsewhere, and what it kept is dropped. The second still has its terminal.
                    // A window that's covered may not change until it's in view again, so then the second is the first to go.
                    withContext(Dispatchers.Main) { c.home() }
                    if (withTimeoutOrNull(3_000) { while (!left()) delay(20) } != null) firstLeft++
                    withContext(Dispatchers.Main) { graph.trimIdle() }
                    delay(200)
                    val shared = withContext(Dispatchers.Main) { views(second).first { it.session()?.blockId == bid }.session()!! }
                    assertTrue("The second window lost its terminal", shared.terminal.value?.update(NativeTerminal.Frame()) == true)
                } finally {
                    withContext(Dispatchers.Main) { second.finishAndRemoveTask() }
                }
                await("the second window to close", 10_000) { second.isDestroyed }
                await("the first window to let go", 10_000) { left() }
                turn(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
                delay(1_000)
                val kept = counts()
                assertTrue("Kept ready: $kept", kept.owners <= warm)
                trim()
                rest()
                val closed = counts()
                log("memory windows round=$number copies=$copies firstLeft=$firstLeft kept[$kept] closed[$closed ${NativeCounts.Layers()}]")
                assertTrue("Left after closing the windows: $closed", closed.none())
                return closed
            }
            val ends = List(rounds + 1) { round(it) }
            assertTrue("No resize made a copy", copies > 0)
            assertTrue("Grows with each round: ${ends[1]}, then ${ends.last()}", ends.last().blocks - ends[1].blocks < rounds * 2L + 8)
        } finally {
            made.forEach { (sid, _) -> withTimeoutOrNull(5_000) { runCatching { hub?.call("session.destroy") { put("session_id", JsonPrimitive(sid)) } } } }
            withContext(Dispatchers.Main) { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED; activity.finish() }
            store.removeHost(host.id)
            store.updateSettings { settings }
            delay(400)
        }
    }

    /**
     * What malloc keeps after everything is closed, and what gives it back. It only measures: how much depends on the
     * Android version. `-e memoryMalloc true`
     */
    @Test fun whatMallocKeeps() = panes(*Size.entries.toTypedArray()) {
        assumeTrue("Pass -e memoryMalloc true", arguments.getString("memoryMalloc") == "true")
        log("malloc on ${Build.MODEL} Android ${Build.VERSION.RELEASE} scudo=${NativeCounts.Layers().scudo}")
        suspend fun cycle(name: String, panes: List<Pair<String, String>>, times: Int) {
            repeat(times) { leave(open(panes)); trim() }
            val counted = counts()
            rest()
            val now = NativeCounts.Layers()
            delay(3_000)
            rest()
            val later = NativeCounts.Layers()
            val at = System.nanoTime()
            val worked = NativeCounts.mallopt(NativeCounts.M_PURGE, 0)
            val took = (System.nanoTime() - at) / 1_000
            log("malloc $name closed[$counted] at once[$now] after 3 s[$later] purge=$worked in ${took}us [${NativeCounts.Layers()}]")
        }
        val every = of.values.flatten()
        cycle("warm-up", every, 1)
        for (purges in listOf(true, false)) for (decay in listOf(1, 0)) {
            NativeCounts.purges(purges)
            val set = NativeCounts.mallopt(NativeCounts.M_DECAY_TIME, decay)
            val name = "purges=$purges decay=$decay($set)"
            repeat(rounds) {
                cycle("$name small", of.getValue(Size.Small), 3)
                cycle("$name medium", of.getValue(Size.Medium), 2)
                cycle("$name text", of.getValue(Size.Text), 2)
                cycle("$name images", of.getValue(Size.Images), 2)
                cycle("$name all", every, 1)
            }
        }
    }

    private companion object {
        val GRID = GridSize(80, 40, 20, 40)
    }
}
