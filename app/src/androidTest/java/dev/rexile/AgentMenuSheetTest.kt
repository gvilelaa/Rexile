package dev.rexile

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.HostHub
import dev.rexile.core.KeyInput
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import java.io.File
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The sheet for an agent's model and effort, against a real server and stand-ins that draw the menus of Claude Code and
 * Codex. They show every key they got in their first row. With [agents], a command on the server's computer that starts the
 * agent it's given the name of, the real menus are used where a test can.
 */
@RunWith(AndroidJUnit4::class)
class AgentMenuSheetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val arguments = InstrumentationRegistry.getArguments()
    private val server = arguments.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val agents = arguments.getString("agents")
    private val graph = context.graph
    private val original = graph.settings.value
    private val told = CopyOnWriteArrayList<String>()
    private var activity: Activity? = null
    private var net: BadNetwork? = null
    private lateinit var c: Controller
    private lateinit var hub: HostHub
    private val sessions = ArrayList<String>()
    private var session = ""
    private var block = ""

    private suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }

    @Before fun open() = runBlocking {
        assumeTrue("Hosts of its own", graph.store.hosts.value.isEmpty())
        automation.setOnAccessibilityEventListener { e -> if (e.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) told += e.text.joinToString(" ") }
        graph.store.updateSettings { Settings(onboardingComplete = true, setupFinished = true, opening = false, tipsRead = 100, defaults = 3, manualKeyboard = true) }
        val at = URI(server)
        net = BadNetwork(at.host, at.port)
        graph.store.putHost(Host(name = "bench", addresses = listOf(net!!.url)))
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        hub = withTimeout(8_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
        c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
        start()
    }

    private suspend fun start() {
        val made = hub.newSession("menus")
        sessions += made.first
        session = made.first
        block = made.second
        withTimeout(8_000) { hub.state.first { it.findBlock(block) != null } }
        ui { c.open(hub, session, block) }
        withTimeout(10_000) { view().session()!!.state.first { it == StreamState.Live } }
        sees("$")
    }

    @After fun close() = runBlocking {
        automation.setOnAccessibilityEventListener(null)
        net?.up = true
        for (s in sessions) runCatching { withTimeout(8_000) { hub.closeSession(s) } }
        activity?.let { a -> instrumentation.runOnMainSync { a.finish() } }
        if (activity != null) {
            graph.store.hosts.value.forEach { graph.store.removeHost(it.id) }
            graph.store.updateSettings { original }
        }
        net?.close()
        delay(300)
    }

    private suspend fun view(): TerminalView {
        fun all(v: View): TerminalView? = (v as? TerminalView)?.takeIf { it.session()?.blockId == block } ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { all(g.getChildAt(it)) } }
        return withTimeout(8_000) {
            var v: TerminalView? = null
            while (v == null) { v = ui { all(activity!!.window.decorView) }; if (v == null) delay(50) }
            v
        }
    }

    private suspend fun screen(of: String = block, sid: String = session) = hub.previewEnd(sid, of, 9_000, "text").orEmpty()
    private suspend fun sees(text: String) {
        if (withTimeoutOrNull(9_000) { while (text !in screen()) delay(50); true } == null) fail("Didn’t find “$text” in:\n${screen()}")
    }

    private suspend fun type(text: String) { val v = view(); ui { v.session()!!.type(text) } }

    /** What another client would send, which this app knows nothing about. */
    private suspend fun elsewhere(k: KeyInput) = hub.call("client.key") { put("session_id", session); put("block_id", block); put("key", k.toJson()) }

    private suspend fun agent(name: String, options: String = "") {
        if (agents != null) type("clear; $agents $name\n")
        else type("cat > ~/menu.sh <<'END'\n$STAND_IN\nEND\ncp \$(command -v bash) ~/$name; clear; LC_ALL=C.UTF-8 $options ~/$name ~/menu.sh $name\n")
        withTimeout(20_000) { hub.state.first { it.blocks[block]?.program?.logo == name } }
        if (agents != null) delay(9_000) else sees("KEYS:|")
        delay(700)
    }

    private suspend fun got() = Regex("KEYS:(.*?)\\|").find(screen())?.groupValues?.get(1)

    /** The keys that arrived, once there was time for one too many. */
    private suspend fun gets(keys: String) {
        withTimeoutOrNull(5_000) { while (got() != keys) delay(50) }
        delay(1_200)
        assertEquals(screen(), keys, got())
    }

    // ---- On the glass ----

    private fun node(n: AccessibilityNodeInfo?, fits: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? = when {
        n == null -> null
        n.isVisibleToUser && fits(n) -> n
        else -> (0 until n.childCount).firstNotNullOfOrNull { node(n.getChild(it), fits) }
    }

    private suspend fun find(name: String, within: Long = 8_000): AccessibilityNodeInfo? = withTimeoutOrNull(within) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) {
            delay(100)
            if (android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache() else automation.serviceInfo = automation.serviceInfo
            val fits = { n: AccessibilityNodeInfo -> n.text?.toString() == name || n.contentDescription?.toString() == name }
            found = automation.windows.firstNotNullOfOrNull { node(it.root, fits) } ?: node(automation.rootInActiveWindow, fits)
        }
        found
    }

    /** What a finger on [name] would press. The row that's highlighted already can't be pressed, and says so. */
    private suspend fun row(name: String): AccessibilityNodeInfo {
        var n = find(name) ?: throw AssertionError("No “$name” on screen, but\n${screen()}")
        while (!n.isClickable && !n.isCheckable && !n.isSelected) n = n.parent ?: throw AssertionError("“$name” can’t be tapped")
        return n
    }

    private suspend fun highlighted(name: String) {
        if (withTimeoutOrNull(9_000) { while (row(name).let { !it.isChecked && !it.isSelected }) delay(100); true } == null) fail("“$name” isn’t highlighted: ${row(name)}")
    }

    private suspend fun tap(name: String) {
        // A row waits while the menu moves.
        withTimeoutOrNull(9_000) { while (!row(name).isEnabled) delay(50) }
        assertTrue(row(name).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private suspend fun shows(text: String) { if (find(text) == null) fail("No “$text” on screen, but\n${screen()}") }
    private suspend fun ask() = ui { c.run("client.agent.model") }
    private suspend fun gone() = withTimeout(9_000) { while (ui { c.agentMenu } != null) delay(50) }
    private suspend fun tells(text: String) {
        if (withTimeoutOrNull(9_000) { while (told.none { text in it }) delay(50); true } == null) fail("Nothing said “$text”, only $told")
    }

    // ---- Choosing ----

    @Test fun claudeKeepsTheDraft() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("claude")
        type("draft")
        gets("draft")
        ask()
        highlighted("Ash-6")
        if (android.os.Build.VERSION.SDK_INT >= 30) assertEquals("Selected, in use", row("Ash-6").stateDescription?.toString())
        capture("claude")
        tap("Oak-5")
        gets("draftPDD")
        tap("More effort")
        shows("High")
        gets("draftPDDR")
        tap("Use for this session")
        gone()
        tells("oak-5 (id-oak-5), high effort")
        gets("draftPDDRs")
        sees("❯ draft")
        // The menu says it, so the sheet does.
        ask()
        highlighted("Oak-5")
    }

    @Test fun codexGoesInTwoSteps() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("codex")
        ask()
        shows("Select Model and Effort")
        capture("codex")
        tap("Oak-5")
        shows("Select Reasoning Level for Oak-5")
        capture("codex-effort")
        tap("High")
        gone()
        tells("oak-5 high")
        gets("/modelNDDNDDs")
        sees("for this session only")
    }

    @Test fun codexNeedsAnEmptyPrompt() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("codex")
        type("draft")
        gets("draft")
        ask()
        shows("There’s text in the prompt")
        capture("draft")
        tap("Go to the terminal")
        gone()
        gets("draft")
    }

    @Test fun aLongListIsReadWhole() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("codex", "ROOM=3")
        ask()
        shows("Oak-5")
        assertNull(find("Fir-4", 500))
        tap("Show more")
        shows("Yew-3")
        tap("Elm-6")
        shows("Select Reasoning Level for Elm-6")
        gets("/modelNDDDDUUUN")
    }

    @Test fun closingLeavesTheMenu() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("codex")
        ask()
        tap("Elm-6")
        shows("Select Reasoning Level for Elm-6")
        tap("Close")
        gone()
        // One for each step, and none after it.
        gets("/modelNDNEE")
        agentAgain()
    }

    private suspend fun agentAgain() {
        sees("Ask anything")
        assertTrue(told.none { "says" in it })
    }

    // ---- What gets in the way ----

    @Test fun anotherClientMovesAndThenAnApprovalComesUp() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("claude")
        ask()
        shows("Ash-6")
        elsewhere(KeyInput("arrow_down"))
        highlighted("Elm-6")
        gets("PD")
        // This one makes the stand-in ask something in place of the menu.
        elsewhere(KeyInput.text("q"))
        shows("The menu changed")
        capture("changed")
        tap("Go to the terminal")
        gone()
        gets("PDq")
        sees("Allow this?")
    }

    @Test fun aKeyFromElsewhereStopsAChoiceInTheMiddle() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        // It goes one line further by itself when it reaches the third, as if someone had pressed a key right then.
        agent("claude", "SKIP=2")
        ask()
        tap("Yew-3")
        shows("The menu changed")
        gets("PDD")
        sees("Select model")
    }

    @Test fun anotherPaneNeverGetsAKey() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("claude")
        val first = session to block
        start()
        agent("codex")
        val second = session to block
        ui { c.open(hub, first.first, first.second) }
        session = first.first
        block = first.second
        withTimeout(9_000) { view().session()!!.state.first { it == StreamState.Live } }
        delay(700)
        ask()
        shows("Ash-6")
        tap("Yew-3")
        ui { c.open(hub, second.first, second.second) }
        gone()
        delay(2_500)
        val keys = got().orEmpty()
        assertTrue("$keys\n${screen()}", keys.startsWith("P") && keys.length < 6 && keys.drop(1).all { it == 'D' })
        sees("Select model")
        assertTrue(screen(second.second, second.first).contains("KEYS:|"))
    }

    @Test fun aLostConnectionEndsIt() = runBlocking {
        assumeTrue("Needs a stand-in", agents == null)
        agent("claude")
        ask()
        shows("Ash-6")
        net!!.up = false
        net!!.cut()
        withTimeout(9_000) { hub.state.first { it.link != LinkState.Online } }
        tap("Oak-5")
        shows("The connection changed")
        net!!.up = true
        ui { hub.nudge() }
        withTimeout(20_000) { hub.state.first { it.link == LinkState.Online } }
        // Neither the choice nor an Escape comes after it.
        tap("Go to the terminal")
        gone()
        delay(2_000)
        gets("P")
        sees("Select model")
    }

    // ---- The real ones ----

    @Test fun realMenus() = runBlocking {
        assumeTrue("Only with agents", agents != null)
        for (name in arguments.getString("agentNames", "claude,codex").split(',')) {
            agent(name)
            if (name == "claude") type("my draft")
            delay(700)
            ask()
            withTimeoutOrNull(12_000) { while (find("In use", 300) == null) delay(100) } ?: fail("$name ${ui { c.agentMenu }} ${hub.state.value.blocks[block]?.status}:\n${screen()}")
            delay(700)
            capture("real-$name")
            android.util.Log.i("AGENT", "$name menu\n${screen()}")
            val second = Regex("""2\. (\S+(?: \S+)*?)(?: {2,}| ✔|\n)""").find(screen())!!.groupValues[1]
            tap(second)
            if (name == "claude") {
                delay(1_500)
                tap("More effort")
                delay(1_500)
                capture("real-$name-2")
                tap("Use for this session")
            } else {
                delay(2_500)
                capture("real-$name-2")
                tap("Medium")
            }
            gone()
            tells("says: ")
            android.util.Log.i("AGENT", "$name told $told\n${screen()}")
            assertTrue(screen(), "for this session only" in screen().replace(Regex("\\s+"), " "))
            if (name == "claude") sees("my draft")
            told.clear()
            start()
        }
    }

    /** With captureMenus, saves the sheet in light and dark. */
    private suspend fun capture(name: String) {
        if (arguments.getString("captureMenus") != "true") return
        val dir = File(context.getExternalFilesDir(null), "menus").apply { mkdirs() }
        for (scheme in listOf(ColorSchemePref.Light, ColorSchemePref.Dark)) {
            graph.store.updateSettings { it.copy(colorScheme = scheme) }
            delay(1_200)
            automation.takeScreenshot()?.let { b -> File(dir, "$name-$scheme.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
    }

    private companion object {
        /** Keeps to 40 columns. Bash reads a carriage return as a line feed. ROOM is how many lines of a list fit, and SKIP makes it move by itself at that line. */
        val STAND_IN = """
who=${'$'}1; stty raw -echo; names=(Ash-6 Elm-6 Oak-5 Fir-4 Yew-3); levels=(Low Medium High); page=0; at=0; eff=1; cur=0; ceff=1; picked=0; keys=; draft=; said=; ask=
r=────────────────────────────────────────; [ ${'$'}who = claude ] && m=❯ || m=›
o() { buf+="${'$'}1"${'$'}'\r\n'; }
draw() {
  buf=${'$'}'\e[?25l\e[H\e[2J'; o "KEYS:${'$'}keys|"; o "${'$'}said"; o ""
  if [ -n "${'$'}ask" ]; then o "Allow this?"; o ""; o "${'$'}m 1. Yes"; o "  2. No"
  elif [ ${'$'}page = 0 ]; then
    [ ${'$'}who = codex ] && [ "${'$'}draft" = /model ] && o "› /model  choose model"
    o ${'$'}r; [ -n "${'$'}draft" ] && o "${'$'}m ${'$'}draft" || o "${'$'}m "${'$'}'\e[2mAsk anything\e[0m'; o ${'$'}r; o "  ~/work"
  else
    if [ ${'$'}page = 1 ]; then l=("${'$'}{names[@]}"); used=${'$'}cur; else l=("${'$'}{levels[@]}"); used=-1; [ ${'$'}picked = ${'$'}cur ] && used=${'$'}ceff; fi
    [ ${'$'}who = claude ] && { o ${'$'}r; o "  Select model"; o "  Your pick is the default."; } || { [ ${'$'}page = 1 ] && o "  Select Model and Effort" || o "  Select Reasoning Level for ${'$'}{names[picked]}"; }
    o ""; n=${'$'}{#l[@]}; room=${'$'}{ROOM:-9}; from=${'$'}((at-room+1)); [ ${'$'}from -lt 0 ] && from=0
    [ ${'$'}from -gt 0 ] && o "↑"
    for ((i=from; i<n && i<from+room; i++)); do
      p=" "; [ ${'$'}i = ${'$'}at ] && p=${'$'}m; u=; [ ${'$'}i = ${'$'}used ] && { [ ${'$'}who = claude ] && u=" ✔" || u=" (current)"; }
      [ ${'$'}who = claude ] && o "  ${'$'}p ${'$'}((i+1)). ${'$'}{l[i]}${'$'}u" || o "${'$'}p ${'$'}((i+1)). ${'$'}{l[i]}${'$'}u"
    done
    [ ${'$'}((from+room)) -lt ${'$'}n ] && o "↓" || o ""
    if [ ${'$'}who = claude ]; then o "  ● ${'$'}{levels[eff]} effort ←/→ to adjust"; o ""; o "  s to use this session only · enter"; o "  to save · esc to cancel"
    elif [ ${'$'}page = 1 ]; then o "  enter select · esc back"; else o "  enter default · s session · esc back"; fi
  fi
  printf %s "${'$'}buf"
}
low() { echo "${'$'}1" | tr A-Z a-z; }
while :; do
  draw; IFS= read -rsN1 k; t=${'$'}k
  if [ "${'$'}k" = ${'$'}'\e' ]; then t=E; if IFS= read -rsN1 -t 0.05 k; then case ${'$'}k in p) t=P;; *) IFS= read -rsN1 k; case ${'$'}k in A) t=U;; B) t=D;; C) t=R;; D) t=L;; esac;; esac; fi
  elif [ "${'$'}k" = ${'$'}'\n' ]; then t=N; fi
  keys+=${'$'}t
  if [ ${'$'}page = 0 ]; then case ${'$'}t in
      P) page=1; at=${'$'}cur; eff=${'$'}ceff;;
      N) [ "${'$'}draft" = /model ] && { page=1; at=${'$'}cur; } || said="SENT ${'$'}draft"; draft=;;
      E) said=INTERRUPTED;;
      *) draft+=${'$'}t;; esac
  else case ${'$'}t in
      D) [ ${'$'}at -lt ${'$'}((n-1)) ] && at=${'$'}((at+1)); [ "${'$'}at" = "${'$'}SKIP" ] && at=${'$'}((at+1));;
      U) [ ${'$'}at -gt 0 ] && at=${'$'}((at-1));;
      R) [ ${'$'}eff -lt 2 ] && eff=${'$'}((eff+1));;
      L) [ ${'$'}eff -gt 0 ] && eff=${'$'}((eff-1));;
      q) ask=1;;
      E) [ ${'$'}page = 2 ] && { page=1; at=${'$'}picked; } || page=0;;
      N) [ ${'$'}who = codex ] && [ ${'$'}page = 1 ] && { picked=${'$'}at; page=2; at=0; } || { said="SAVED AS DEFAULT"; page=0; };;
      s) if [ ${'$'}who = claude ]; then cur=${'$'}at; ceff=${'$'}eff; page=0; b=${'$'}(low ${'$'}{names[at]}); said="∷ Model set to ${'$'}b (id-${'$'}b)"${'$'}'\r\n'"  for this session only"${'$'}'\r\n\r\n'"     ● ${'$'}(low ${'$'}{levels[eff]}) · /effort"
         elif [ ${'$'}page = 2 ]; then cur=${'$'}picked; ceff=${'$'}at; page=0; said="• Model changed to ${'$'}(low ${'$'}{names[cur]})"${'$'}'\r\n'"${'$'}(low ${'$'}{levels[ceff]}) for this session only"; fi;;
    esac; fi
done""".trim()
    }
}
