package dev.rexile

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.ActivityState
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.Rect4
import dev.rexile.core.arr
import dev.rexile.core.int
import dev.rexile.core.objects
import dev.rexile.core.str
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.Links
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import dev.rexile.ui.PalettePage
import dev.rexile.ui.Screen
import java.io.File
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What survives when the window changes under someone's hands: folding, unfolding, turning, and Android making the
 * activity again. Without arguments the window turns. With foldDisplay an emulator takes the sizes of a foldable's two
 * screens. No device here folds.
 */
@RunWith(AndroidJUnit4::class)
class WindowChangeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val context = instrumentation.targetContext
    private val store = context.graph.store
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val folds = arguments.getString("foldDisplay") == "true" && Build.HARDWARE in listOf("ranchu", "goldfish")

    /** A phone's outer screen, and the inner one both ways. At 420 dpi they're 411, 841 and 701 dp wide. */
    private enum class Shape(val w: Int, val h: Int) { Cover(1080, 2424), Inner(2208, 1840), Tall(1840, 2208) }

    private class Resize(val at: Long, val block: String, val cols: Int, val rows: Int) { override fun toString() = "${at % 100_000}ms ${block.takeLast(4)}:${cols}x$rows" }

    private inner class Desk(var activity: MainActivity, var c: Controller, val hub: HostHub, val net: BadNetwork, val sid: String, val bid: String) {
        val resizes = CopyOnWriteArrayList<Resize>()
        val created = CopyOnWriteArrayList<Activity>()

        fun listen() {
            net.heard = { text ->
                if (".resize\"" in text) {
                    fun find(name: String) = Regex("\"$name\":\"?([^\",}]+)").find(text)?.groupValues?.get(1).orEmpty()
                    resizes += Resize(SystemClock.uptimeMillis(), find("block_id"), find("columns").toInt(), find("rows").toInt())
                }
            }
        }

        val problems = ArrayList<String>()

        private fun views(): List<TerminalView> {
            fun all(v: View): List<TerminalView> = if (v is TerminalView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty()
            return all(activity.window.decorView).filter { it.isAttachedToWindow && it.session() != null }
        }

        /** Waits for the view, unless this is the thread that would make it. */
        fun view(block: String = bid): TerminalView {
            val until = if (Looper.getMainLooper().isCurrentThread) 0 else SystemClock.uptimeMillis() + 8_000
            while (true) {
                main { views().firstOrNull { it.session()?.blockId == block } }?.let { return it }
                check(SystemClock.uptimeMillis() < until) { "No view of the pane" }
                SystemClock.sleep(50)
            }
        }

        suspend fun size(block: String = bid) = hub.terminal(sid, block, "size").run { int("columns")!! to int("rows")!! }
        suspend fun screen(block: String = bid) = hub.previewEnd(sid, block, 12_000, "text").orEmpty()
        suspend fun write(text: String, block: String = bid) { hub.terminal(sid, block, "write") { put("data", JsonPrimitive(text)) } }
        suspend fun sees(text: String, block: String = bid, ms: Long = 10_000) {
            if (withTimeoutOrNull(ms) { while (text !in screen(block)) delay(100); true } == null) fail("Didn’t find “$text” in:\n${screen(block)}")
        }

        /** Runs a script in the pane, as [name] if it's to pass for an agent. */
        suspend fun script(text: String, name: String = "bash") =
            write("exec -a $name bash <(echo ${Base64.encodeToString(text.trimIndent().toByteArray(), Base64.NO_WRAP)} | base64 -d)\r")

        /** Counts the lines that arrive, and the bytes of the files that they name. */
        suspend fun listener() {
            script("clear; echo ready; while read -r l; do n=\$((n+1)); echo \"GOT-\$n:<\$l>\"; for f in \$l; do [ -f \"\$f\" ] && echo \"SUM-\$n:\$(cksum < \$f | cut -d' ' -f1-2)\"; done; done")
            sees("ready")
        }

        fun ime() = main { ViewCompat.getRootWindowInsets(activity.window.decorView)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0 }
        suspend fun keyboard(open: Boolean) {
            val v = view()
            withTimeout(12_000) {
                var n = 0
                while ((ime() > 0) != open) {
                    if (n++ % 40 == 0) main { if (open) v.showKeyboard() else v.hideKeyboard() }
                    delay(50)
                }
            }
            delay(1_200)
        }

        fun window() = main { activity.window.decorView.run { width to height } }
        fun wide() = main { activity.window.decorView.width / activity.resources.displayMetrics.density }
        suspend fun ask(shape: Shape) {
            if (folds) shell("wm size ${shape.w}x${shape.h}")
            else main { activity.requestedOrientation = if (shape == Shape.Cover) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        }

        suspend fun arrive(shape: Shape) {
            fun there() = window().let { (w, h) -> if (folds) w == shape.w && h == shape.h else (w > h) == (shape != Shape.Cover) }
            assertTrue("The window stayed at ${window()}", withTimeoutOrNull(8_000) { while (!there()) delay(30); true } == true)
            settle()
        }

        /** Until no size has been asked for in two seconds. A grid that goes back and forth never gets there. */
        suspend fun settle() {
            val from = SystemClock.uptimeMillis()
            while (true) {
                delay(200)
                val now = SystemClock.uptimeMillis()
                if (now - maxOf(from, resizes.lastOrNull()?.at ?: 0) > 2_000) return
                assertTrue("The grid doesn’t settle: $resizes", now - from < 15_000)
            }
        }

        /** The resizes that a change took. */
        suspend fun to(shape: Shape, what: String): List<Resize> {
            resizes.clear()
            ask(shape)
            arrive(shape)
            val all = resizes.toList()
            Log.i("FOLD", "$what to $shape: ${window()} ${wide().toInt()}dp, resizes ${all.size} $all, keyboard ${ime()}, created ${created.size}")
            Log.i("FOLD", "  view ${main { view((c.current as Screen.Terminal).blockId).run { "$width x $height, ${if (isFocused) "with" else "without"} the focus" } }}")
            val shown = main { views().map { it.session()!!.blockId } }
            for ((block, list) in all.groupBy { it.block }) {
                // A busy device can take longer than that to open the keyboard again.
                val agrees = withTimeoutOrNull(5_000) { while (resizes.last { it.block == block }.run { cols to rows } != size(block)) delay(100); true }
                check("$what to $shape: the server has ${size(block)}, after $resizes", agrees == true)
                check("$what to $shape: ${list.size} resizes for ${block.takeLast(4)}", list.size <= MOST)
                // The panes of a split that gives way to a single one would reflow into a sliver of the new window.
                check("$what to $shape: ${block.takeLast(4)} is on screen", block in shown)
            }
            return all
        }

        fun check(what: String, ok: Boolean) { Log.i("FOLD", "${if (ok) "ok" else "PROBLEM"} $what"); if (!ok) problems += what }
        fun <T> same(what: String, want: T, got: T) = check("$what${if (want == got) "" else ": wanted $want, got $got"}", want == got)

        fun input(text: String) { shell("input text $text") }

        private fun node(n: AccessibilityNodeInfo?, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? = when {
            n == null -> null
            n.isVisibleToUser && match(n) -> n
            else -> (0 until n.childCount).firstNotNullOfOrNull { node(n.getChild(it), match) }
        }

        fun find(name: String): AccessibilityNodeInfo? {
            if (Build.VERSION.SDK_INT >= 34) automation.clearCache() else automation.serviceInfo = automation.serviceInfo
            val match = { n: AccessibilityNodeInfo -> n.contentDescription?.toString() == name || n.text?.toString() == name }
            return node(automation.rootInActiveWindow, match) ?: automation.windows.firstNotNullOfOrNull { node(it.root, match) }
        }

        suspend fun await(name: String, ms: Long = 6_000): AccessibilityNodeInfo =
            withTimeoutOrNull(ms) { var f = find(name); while (f == null) { delay(100); f = find(name) }; f } ?: throw AssertionError("No “$name” on screen")

        suspend fun tap(name: String) {
            var n = await(name)
            while (!n.isClickable) n = n.parent
            assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }

        fun capture(name: String) {
            if (arguments.getString("captureWindows") != "true") return
            val image = checkNotNull(automation.takeScreenshot())
            File(context.cacheDir, "window-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 90, it) }
            image.recycle()
        }

        /** Makes the activity again, as Android does for a change that the manifest doesn't list. */
        suspend fun recreate() {
            val old = activity
            created.clear()
            main { old.recreate() }
            withTimeout(10_000) { while (created.isEmpty()) delay(30) }
            follow()
        }

        suspend fun follow() {
            activity = created.last() as MainActivity
            c = withTimeout(10_000) { context.graph.activeWindow.first { it?.context === activity }!! }
            delay(2_500)
        }

        fun draft() = main { c.drafts[hub.host.id to bid] }
    }

    private companion object {
        /** Android can close the keyboard as the window changes and open it again a second later, and move its bars too. */
        const val MOST = 4
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    private fun <T> main(f: () -> T): T {
        if (Looper.getMainLooper().isCurrentThread) return f()
        var out: Result<T>? = null
        instrumentation.runOnMainSync { out = runCatching(f) }
        return out!!.getOrThrow()
    }

    private fun file(name: String, bytes: ByteArray): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", File(File(context.cacheDir, "downloads/windows").apply { mkdirs() }, name).apply { writeBytes(bytes) })

    private fun desk(settings: Settings = Settings(), test: suspend Desk.() -> Unit) = runBlocking {
        assumeTrue("Needs an app without hosts", store.hosts.value.isEmpty())
        val before = store.settings.value
        val at = URI(server)
        val net = BadNetwork(at.host, at.port)
        store.updateSettings { settings.copy(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = before.defaults) }
        val host = Host(name = "Fold", addresses = listOf(net.url))
        store.putHost(host)
        if (folds) { shell("wm size 1080x2424"); shell("wm density 420"); delay(1_500) }
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app = context.applicationContext as Application
        var desk: Desk? = null
        val watch = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, state: Bundle?) { if (a is MainActivity) desk?.created?.add(a) }
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, state: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        }
        app.registerActivityLifecycleCallbacks(watch)
        var sid = ""
        val hub = context.graph.hubs.first { all -> all.any { it.host.id == host.id } }.first { it.host.id == host.id }
        try {
            withTimeout(170_000) {
                assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
                val c = context.graph.activeWindow.first { it?.context === activity }!!
                val made = hub.newSession("Fold test")
                sid = made.first
                hub.state.first { it.findBlock(made.second) != null }
                if (!folds) main { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                main { c.open(hub, sid, made.second) }
                delay(2_500)
                val d = Desk(activity, c, hub, net, sid, made.second)
                desk = d
                d.listen()
                d.write("PS1='$ '; clear\r")
                delay(700)
                d.test()
                assertTrue(d.problems.joinToString("\n", "\n"), d.problems.isEmpty())
            }
        } finally {
            net.up = true
            app.unregisterActivityLifecycleCallbacks(watch)
            if (folds) { shell("wm size reset"); shell("wm density reset") }
            runCatching { withTimeout(5_000) { hub.closeSession(sid) } }
            main { ((desk?.created.orEmpty()) + activity + listOfNotNull(desk?.activity)).toSet().forEach { it.finish() } }
            store.removeHost(host.id)
            store.updateSettings { before }
            net.close()
            File(context.cacheDir, "downloads/windows").deleteRecursively()
            delay(600)
        }
    }

    private val tour = listOf(Shape.Inner, Shape.Cover) + if (folds) listOf(Shape.Tall, Shape.Inner, Shape.Tall, Shape.Cover) else emptyList()

    // ---- The same activity ----

    @Test fun onePaneAtRestAndWithTheKeyboard() = desk {
        write("seq 1 400\r")
        delay(700)
        for (open in listOf(false, true)) {
            keyboard(open)
            for (shape in tour) {
                val name = if (open) "keyboard" else "rest"
                val n = to(shape, name)
                // A gesture bar of another height can still cost a row once it has moved.
                if (!open) check("$name $shape: ${n.size} resizes", n.size <= 2)
                same("$name $shape: activities made", 0, created.size)
                same("$name $shape: pane", Screen.Terminal(hub.host.id, sid, bid), main { c.current })
                same("$name $shape: terminal focused", true, view().isFocused)
                same("$name $shape: at the end", true, main { view().atEnd })
                same("$name $shape: keyboard open", open, ime() > 0)
            }
        }
        input("echo+one".replace("+", "%s"))
        shell("input keyevent 66")
        sees("\none")
    }

    @Test fun historyStaysWhereItWas() = desk {
        write("clear; seq -f 'row %g' 1 400\r")
        delay(900)
        val v = view()
        main { v.scrollPages(-4f) }
        delay(600)
        fun first() = main {
            val v = view()
            fun field(name: String) = TerminalView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(v)
            Links.screenText(field("frame") as NativeTerminal.Frame, field("painterFor") as NativeTerminal?).lines().firstOrNull { it.startsWith("row") }
        }
        val was = first()
        for (shape in tour) {
            to(shape, "history")
            same("history $shape: still in it", false, main { view().atEnd })
            same("history $shape: the first row", was, first())
        }
    }

    @Test fun aWordBeingComposedArrivesOnce() = desk {
        listener()
        var n = 0
        for (shape in tour) {
            n++
            keyboard(true)
            val v = view()
            val at = main { v.onCreateInputConnection(EditorInfo())!!.also { it.commitText("a$n ", 1); it.setComposingText("wor$n", 1) } }
            to(shape, "composing")
            // The keyboard may still be at the word, or have been told to start over.
            main { if (view() === v) at.finishComposingText() }
            main { view().run { commitTyping(); pressReturn() } }
            sees("GOT-$n:")
            val line = Regex("GOT-$n:<(.*)>").find(screen())?.groupValues?.get(1)
            same("composing $shape", "a$n wor$n", line)
        }
    }

    @Test fun aDraftKeepsItsFilesAndTheCursor() = desk {
        listener()
        var n = 0
        val bytes = Random(1).nextBytes(20_000)
        for (shape in tour) {
            n++
            val was = view()
            main { was.requestFocus(); c.terminal!!.openComposer("draft$n") }
            await("Message draft")
            main { c.shares = listOf(file("note$n.txt", bytes)) }
            delay(1_500)
            to(shape, "draft")
            same("draft $shape: text", "draft$n", draft()?.text)
            same("draft $shape: files", 1, main { draft()?.files?.size })
            check("draft $shape: composer open", find("Message draft") != null)
            input("more")
            delay(800)
            same("draft $shape: what's typed next", "draft${n}more", draft()?.text)
            if (find("Send") == null) main { c.terminal!!.openComposer() }
            capture("draft-$shape")
            tap("Send")
            sees("GOT-$n:")
            sees("SUM-$n:", ms = 5_000)
            val text = screen().replace("\n", "")
            check("draft $shape: arrives with its file: ${Regex("GOT-$n:<[^>]*>").find(text)?.value}", "draft$n" in text && Regex("SUM-$n:\\d+ 20000").containsMatchIn(text))
        }
        delay(1_000)
        check("no more messages", "GOT-${n + 1}" !in screen())
    }

    @Test fun aSearchGoesOn() = desk {
        write("clear; seq 1 300; echo needle; seq 1 300\r")
        delay(900)
        for (shape in tour) {
            main { c.terminal!!.find() }
            await("Find in history")
            delay(600)
            input("needle")
            delay(900)
            to(shape, "search")
            check("search $shape: still open", find("Stop finding") != null)
            check("search $shape: its words", find("needle") != null)
            // A reflow forgets which match was chosen, and a shorter screen can leave it out. One step finds it again.
            tap("Older match")
            delay(400)
            same("search $shape: its match on screen", true, main { view().session()!!.terminal.value!!.findRow() >= 0 })
            capture("search-$shape")
            if (find("Stop finding") != null) tap("Stop finding")
            delay(900)
        }
        check("nothing typed in the terminal", "needleneedle" !in screen())
    }

    @Test fun anUploadGoesOnAndArrivesOnce() = desk {
        listener()
        val bytes = Random(2).nextBytes(1_500_000)
        main { c.terminal!!.openComposer("with a file") }
        await("Message draft")
        main { c.shares = listOf(file("big.bin", bytes)) }
        delay(1_500)
        net.uplink = 150_000
        tap("Send")
        delay(800)
        for (shape in tour.take(2)) {
            to(shape, "upload")
            Log.i("FOLD", "upload $shape: progress ${draft()?.progress}, ${net.bytesUp} up, error ${draft()?.error}")
        }
        net.uplink = 0
        sees("SUM-1:", ms = 20_000)
        check("upload arrives once", "1500000" in screen() && "GOT-2" !in screen() && "with a file" in screen().replace("\n", ""))
        same("upload: files left", 0, main { draft()?.files?.size ?: 0 })
        same("upload: text left", "", draft()?.text.orEmpty())
    }

    @Test fun aQuestionIsAnsweredOnce() = desk {
        // What was answered stays above the next question.
        script("""
            i=0
            while :; do i=${'$'}((i+1)); printf "\033[2J\033[H${'$'}log\n"
            cat <<'X'

            ${"─".repeat(30)}
             Bash command

               npm test

             Do you want to proceed?
             ❯ 1. Yes
               2. No, and tell Claude what to do differently
            X
            printf '\033]7501;state=blocked:app=claude:kind=permission\033\\'
            read -rsn1 k; printf '\033]7501;state=working:app=claude\033\\'
            log="${'$'}log ${'$'}i-${'$'}k"; printf "\033[2J\033[H${'$'}log\n"
            while read -rsn1 -t 2 x; do log="${'$'}log EXTRA"; done
            done
        """, "claude")
        var answers = ""
        var n = 0
        suspend fun asked() {
            withTimeout(10_000) { hub.state.first { it.blocks[bid]?.status?.state == ActivityState.Blocked } }
            await("Yes")
            delay(500)
        }
        for (shape in tour) {
            asked()
            to(shape, "question")
            capture("question-$shape")
            tap("Yes")
            answers += " ${++n}-1"
            sees(answers)
            // And with the window on its way while the answer is.
            asked()
            tap("Yes")
            answers += " ${++n}-1"
            to(if (shape == Shape.Cover) Shape.Inner else Shape.Cover, "answer")
            sees(answers)
            same("question $shape: answers", answers.trim(), screen().trim().lines().first().trim())
        }
    }

    @Test fun typingDuringAnOutageArrivesOnce() = desk {
        listener()
        var n = 0
        for (shape in tour) {
            n++
            net.up = false
            net.cut()
            withTimeout(8_000) { hub.state.first { it.link != LinkState.Online } }
            main { view().session()!!.type("out-$n") }
            ask(shape)
            delay(1_500)
            main { view().session()!!.type("age\n") }
            net.up = true
            hub.nudge()
            withTimeout(15_000) { hub.state.first { it.link == LinkState.Online } }
            arrive(shape)
            delay(700)
            val left = draft()?.text
            if (!left.isNullOrEmpty()) {
                // The window changed between the two halves, so nothing says that they were typed at the same screen.
                same("outage $shape: kept as a draft", "out-${n}age", left.trim())
                check("outage $shape: not sent as well", "GOT-$n" !in screen())
                main { draft()?.field?.edit { replace(0, length, "") } }
                write("out-${n}age\r")
            }
            sees("GOT-$n:<out-${n}age>")
            check("outage $shape: once", "GOT-${n + 1}" !in screen())
            same("outage $shape: size", size(), main { view().session()!!.let { s -> s.javaClass.getDeclaredField("grid").apply { isAccessible = true }.get(s) as kotlinx.coroutines.flow.StateFlow<*> }.value.let { it as dev.rexile.core.GridSize }.run { cols to rows } })
        }
    }

    @Test fun dialogsSheetsAndMenusStay() = desk {
        for (shape in tour) {
            main { c.palette = PalettePage.Commands }
            delay(1_000)
            input("split")
            delay(800)
            to(shape, "palette")
            check("palette $shape: open", main { c.palette != null })
            check("palette $shape: its words", find("split") != null)
            main { c.palette = null }
            delay(600)
            main { c.run("session.rename") }
            delay(1_000)
            input("abc")
            delay(500)
            to(shape, "rename")
            Log.i("FOLD", "rename $shape: open ${main { c.rename != null }} abc ${find("abc") != null || find("Fold testabc") != null}")
            main { c.rename = null }
            delay(600)
            // A low window has no header while the keyboard is open.
            main { view().hideKeyboard() }
            delay(1_200)
            tap("More actions")
            await("Pane details…")
            to(if (shape == Shape.Cover) Shape.Inner else Shape.Cover, "menu")
            Log.i("FOLD", "menu $shape: open ${find("Pane details…") != null}")
            if (find("Pane details…") != null) { shell("input keyevent 4"); delay(800) }
            same("menu $shape: pane", Screen.Terminal(hub.host.id, sid, bid), main { c.current })
            to(shape, "menu, back")
        }
    }

    @Test fun splitsAndAFloatingPane() = desk {
        val b = hub.split(sid, bid, horizontal = true)
        val cc = hub.split(sid, bid, horizontal = false)
        val d = hub.split(sid, b, horizontal = false)
        delay(1_500)
        for (floating in listOf(false, true)) {
            val all = ArrayList(listOf(bid, b, cc, d))
            var chosen = d
            if (floating) {
                val tab = hub.state.value.findBlock(bid)!!.second.id
                chosen = hub.newFloating(sid, tab)
                all += chosen
                delay(1_000)
            }
            main { c.switchTo(chosen) }
            delay(1_500)
            for (open in listOf(false, true)) {
                if (open) {
                    main { view(chosen).showKeyboard() }
                    delay(2_500)
                    if (ime() == 0) { Log.i("FOLD", "no keyboard over the split"); main { view(chosen).showKeyboard() }; delay(2_000) }
                }
                for (shape in tour) {
                    val name = "${if (floating) "floating" else "splits"}${if (open) ", keyboard" else ""}"
                    to(shape, name)
                    same("$name $shape: pane", chosen, main { (c.current as Screen.Terminal).blockId })
                    same("$name $shape: focus", true, main { view(chosen).isFocused })
                    same("$name $shape: keyboard", open, ime() > 0)
                    capture("$name-$shape")
                }
            }
            main { view(chosen).hideKeyboard() }
            delay(1_500)
        }
    }

    // ---- A new activity ----

    @Test fun aNewActivityKeepsTheDraft() = desk {
        listener()
        val bytes = Random(3).nextBytes(20_000)
        main { c.terminal!!.openComposer("kept") }
        await("Message draft")
        main { c.shares = listOf(file("kept.txt", bytes)) }
        delay(1_200)
        recreate()
        same("new activity: pane", Screen.Terminal(hub.host.id, sid, bid), main { c.current })
        same("new activity: text", "kept", draft()?.text)
        same("new activity: files", 1, main { draft()?.files?.size ?: 0 })
        check("new activity: composer open", find("Message draft") != null)
        check("nothing sent", "GOT" !in screen())
    }

    @Test fun aNewActivitySendsAnUploadOnce() = desk {
        listener()
        val bytes = Random(4).nextBytes(900_000)
        main { c.terminal!!.openComposer("half way") }
        await("Message draft")
        main { c.shares = listOf(file("half.bin", bytes)) }
        delay(1_200)
        net.uplink = 150_000
        tap("Send")
        delay(1_200)
        recreate()
        net.uplink = 0
        val arrived = withTimeoutOrNull(15_000) { while ("SUM-1:" !in screen()) delay(200); true } == true
        Log.i("FOLD", "upload over a new activity: arrived $arrived, draft ${draft()?.text} ${main { draft()?.files?.size }} ${draft()?.progress}")
        check("upload over a new activity: sent or kept", arrived != (draft()?.text == "half way" && main { draft()?.files?.size } == 1))
        delay(1_000)
        check("upload over a new activity: once", "GOT-2" !in screen())
    }

    /** Another app needed the memory, or the developer option not to keep activities is on. The process lives on. */
    @Test fun anActivityThatAndroidDroppedKeepsTheDraft() = desk {
        listener()
        main { c.terminal!!.openComposer("dropped") }
        await("Message draft")
        main { c.shares = listOf(file("dropped.txt", ByteArray(3_000) { 65 })) }
        delay(1_200)
        val old = activity
        shell("input keyevent 3")
        delay(1_500)
        created.clear()
        val released = withTimeoutOrNull(5_000) { while (!main { old.releaseInstance() }) delay(200); true }
        assumeTrue("Android holds on to the activity", released == true)
        withTimeout(10_000) { while (!main { old.isDestroyed }) delay(50) }
        assertFalse(old.isFinishing)
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        withTimeout(10_000) { while (created.isEmpty()) delay(30) }
        follow()
        same("dropped activity: pane", Screen.Terminal(hub.host.id, sid, bid), main { c.current })
        same("dropped activity: text", "dropped", draft()?.text)
        same("dropped activity: files", 1, main { draft()?.files?.size ?: 0 })
        input("more")
        delay(700)
        same("dropped activity: what's typed next", "droppedmore", draft()?.text)
        tap("Send")
        sees("SUM-1:")
        check("dropped activity: sent once", "GOT-2" !in screen() && "3000" in screen())
    }

    @Test fun aNewActivityStillAsksForTheSizeOfAPhoto() = desk {
        listener()
        // Large enough to be asked about, and quick to make.
        val photo = Bitmap.createBitmap(4000, 3000, Bitmap.Config.RGB_565).let { b ->
            val random = Random(5)
            for (y in 0 until 3000 step 8) for (x in 0 until 4000 step 8) b.setPixel(x, y, random.nextInt())
            java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 95, it); b.recycle() }.toByteArray()
        }
        var done = 0
        main { c.sendFiles(hub, sid, bid, listOf(file("photo.jpg", photo))) { done++ } }
        await("Send this photo?")
        to(Shape.Inner, "photo")
        check("photo Inner: still asked", find("Send this photo?") != null)
        to(Shape.Cover, "photo")
        check("photo Cover: still asked", find("Send this photo?") != null)
        recreate()
        check("photo, new activity: still asked", find("Send this photo?") != null)
        same("photo: nothing sent yet", 0, done)
        tap("Send")
        withTimeout(15_000) { while (done == 0) delay(50) }
        delay(500)
        write("\r")
        sees("SUM-1:")
        check("photo: sent once", "${photo.size}" in screen() && "GOT-2" !in screen())
        same("photo: finished", 1, done)
    }

    @Test fun aNewActivityInTheMiddleOfAWord() = desk {
        listener()
        keyboard(true)
        val at = main { view().onCreateInputConnection(EditorInfo())!! }
        main { at.commitText("two ", 1); at.setComposingText("words", 1) }
        delay(300)
        recreate()
        main { view().pressReturn() }
        sees("GOT-1:")
        check("word, new activity: ${Regex("GOT-1:<.*").find(screen())?.value}", "GOT-1:<two words>" in screen())
    }

    // ---- Two windows ----

    /** Each window has a draft of its own for the same pane. On a phone Android puts them in halves of the screen. */
    @Test fun twoWindowsKeepTheirOwn() = desk {
        val first = activity
        val one = c
        main { one.terminal!!.openComposer("first") }
        await("Message draft")
        created.clear()
        val other = hub.split(sid, bid, horizontal = true)
        main { WorkspaceActivity.launch(first, Screen.Terminal(hub.host.id, sid, other)) }
        withTimeout(10_000) { while (created.isEmpty()) delay(30) }
        val second = created.last() as MainActivity
        val two = withTimeout(10_000) { context.graph.activeWindow.first { it?.context === second }!! }
        delay(3_000)
        main { two.terminal!!.openComposer("second") }
        delay(1_500)
        fun words(c: Controller, block: String) = main { c.drafts[hub.host.id to block]?.text }
        for (shape in tour) {
            resizes.clear()
            ask(shape)
            delay(3_000)
            settle()
            Log.i("FOLD", "windows $shape: ${listOf(first, second).map { a -> main { a.window.decorView.run { "$width x $height ${if (a.hasWindowFocus()) "in front" else ""}" } } }}, resizes $resizes")
            capture("two-$shape")
            same("windows $shape: activities made", 1, created.size)
            same("windows $shape: panes", listOf(bid, other), main { listOf(one, two).map { (it.current as Screen.Terminal).blockId } })
            same("windows $shape: drafts", listOf<String?>("first", "second", null, null), listOf(words(one, bid), words(two, other), words(one, other), words(two, bid)))
        }
        main { second.finish() }
        withTimeout(10_000) { context.graph.activeWindow.first { it === one } }
        delay(1_500)
        same("windows: the first after the second", "first", words(one, bid))
        check("windows: its composer", find("Message draft") != null)
    }

    /** Next to the sessions list a terminal is narrower than on its own, and settings take the whole window. */
    @Test fun settingsOverAWideWindowResizeNothing() = desk {
        to(Shape.Inner, "settings")
        assumeTrue("Needs room for the sessions list at the side", wide() >= 840)
        resizes.clear()
        main { c.push(Screen.Settings()) }
        settle()
        main { c.back() }
        settle()
        same("settings, there and back: resizes", emptyList<Resize>(), resizes.toList())
    }

    // ---- Floating panes ----

    /** Reads, drags and reads again, with one pane in the layer and with splits in it. */
    @Test fun aDraggedFloatingPaneKeepsItsSize() = desk(Settings(sidebar = false)) {
        to(Shape.Inner, "floating")
        assumeTrue("Needs a wide window", wide() >= 600)
        val tab = hub.state.value.findBlock(bid)!!.second.id
        val shell = buildJsonObject { putJsonObject("block") { put("flavor", "com.superlogical.terminal.shell") } }
        val halves = buildJsonObject { putJsonObject("split") { put("direction", "horizontal"); put("before", shell); put("after", shell) } }
        for ((name, layout) in listOf("one pane" to shell, "two panes" to halves)) {
            val made = hub.call("session.new_layer") {
                put("session_id", sid); put("window_id", tab); put("layout", layout); put("focus", true)
                putJsonArray("bounds") { listOf(0.1, 0.2, 0.65, 0.6).forEach { add(it) } }
            }
            val block = made.arr("block_ids").first().jsonPrimitive.content
            suspend fun bounds(): List<Double> = hub.call("session.view") { put("session_id", sid) }.arr("windows").objects().flatMap { it.arr("layers").objects() }
                .first { it.str("layer_id") == made.str("layer_id") }.arr("bounds").map { it.jsonPrimitive.double }
            hub.state.first { it.findBlock(block) != null }
            main { c.switchTo(block) }
            delay(2_000)
            fun pane() = hub.state.value.findBlock(block)!!.third
            same("$name: as read", Rect4(0.1f, 0.2f, 0.65f, 0.6f), pane().bounds)
            val before = size(block)
            val density = activity.resources.displayMetrics.density
            /** By the title over the terminal, away from the program's icon and the buttons. */
            suspend fun drag(dx: Float, dy: Float) {
                val at = IntArray(2)
                main { view(block).getLocationInWindow(at) }
                val x = at[0] + 24 * density
                val y = at[1] - 20 * density
                val from = SystemClock.uptimeMillis()
                for (i in 0..12) {
                    main {
                        val action = if (i == 0) MotionEvent.ACTION_DOWN else if (i == 12) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                        MotionEvent.obtain(from, SystemClock.uptimeMillis(), action, x + dx * minOf(i, 11) / 11, y + dy * minOf(i, 11) / 11, 0).let { activity.window.decorView.dispatchTouchEvent(it); it.recycle() }
                    }
                    delay(20)
                }
                delay(1_500)
            }
            var last = bounds()
            for ((dx, dy) in listOf(60f to 40f, -40f to -60f)) {
                drag(dx * density, dy * density)
                val now = bounds()
                Log.i("FOLD", "$name: dragged from $last to $now")
                check("$name: it moved", now[0] != last[0] && now[1] != last[1])
                check("$name: its size, $now", abs(now[2] - 0.65) < 1e-4 && abs(now[3] - 0.6) < 1e-4)
                same("$name: read again", now.map { it.toFloat() }, pane().bounds.run { listOf(x, y, w, h) })
                last = now
            }
            // As far as it goes. The server refuses what sticks out.
            drag(2_000 * density, 0f)
            check("$name: at the right edge, ${bounds()}", abs(bounds().let { it[0] + it[2] } - 1.0) < 1e-4 && abs(bounds()[2] - 0.65) < 1e-4)
            same("$name: the grid", before, size(block))
            capture(name.replace(' ', '-'))
            hub.call("session.close_layer") { put("session_id", sid); put("layer_id", made.str("layer_id")!!) }
            delay(800)
        }
    }
}
