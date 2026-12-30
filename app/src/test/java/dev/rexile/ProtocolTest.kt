package dev.rexile

import dev.rexile.core.*
import dev.rexile.ui.TabRow
import dev.rexile.core.ActivityState
import dev.rexile.core.BlockInfo
import dev.rexile.core.Handshake
import dev.rexile.core.KeyInput
import dev.rexile.core.ProcessInfo
import dev.rexile.core.ProgramStatus
import dev.rexile.core.Programs
import dev.rexile.core.RexJson
import dev.rexile.core.listeningPorts
import dev.rexile.core.ago
import dev.rexile.core.parseProgramStatus
import dev.rexile.core.parseSessionView
import dev.rexile.core.shortenHome
import dev.rexile.core.str
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private fun json(s: String) = RexJson.parseToJsonElement(s) as JsonObject

    @Test fun usesTerminalUiEvenForCustomCreators() {
        val view = parseSessionView(json("""{"windows":[{"focused_block_id":"c","layers":[{"blocks":[
            {"block_id":"a","creator_name":"com.superlogical.terminal"},
            {"block_id":"b","creator_name":"com.superlogical.fs","flavor":"com.superlogical.fs.browser","ui":["terminal"]},
            {"block_id":"c","creator_name":"org.example.plugin","ui":["future","terminal"],"availability":{"reason":"offline"}},
            {"block_id":"d","creator_name":"org.example.headless","ui":["other"]}
        ]}]}]}"""))
        val tab = view.tabs.single()
        assertEquals(listOf("a", "b", "c"), tab.panes.filter { it.isTerminal }.map { it.blockId })
        assertEquals("Files", tab.panes[1].displayName)
        assertEquals("offline", tab.primary?.unavailable)
    }

    @Test fun onlyOffersUsableTcpPorts() {
        val r = json("""{"ports":[{"port":8080,"protocol":"tcp"},{"port":0,"protocol":"tcp"},{"port":99,"protocol":"udp"},
            {"port":8080,"protocol":"tcp"},{"port":8081,"protocol":"tcp"},{"port":65536,"protocol":"tcp"}]}""")
        assertEquals(listOf(8080, 8081), r.listeningPorts())
    }

    @Test fun buildsHandshakeMessages() {
        val hello = Handshake.hello("AAECAwQFBgcICQoLDA0ODw")
        assertEquals(17, hello.size)
        assertArrayEquals(byteArrayOf(1, 0, 1, 2, 3), hello.copyOf(5))
        val resume = Handshake.resume(ByteArray(16) { 9 }, 0x0102030405L)
        assertEquals(25, resume.size)
        assertEquals(2, resume[0].toInt())
        assertArrayEquals(byteArrayOf(5, 4, 3, 2, 1, 0, 0, 0), resume.copyOfRange(17, 25))
    }

    @Test fun readsWelcomeAndReject() {
        val m = ByteArray(32)
        m[0] = 0x81.toByte()
        for (i in 1..16) m[i] = i.toByte()
        m[20] = 0x60; m[21] = 0xEA.toByte()
        for (i in 24..31) m[i] = 0xFF.toByte()
        val w = Handshake.parse(m)
        assertEquals(60_000L, w.retainMs)
        // The nonce is unsigned, and the stream spells it in decimal.
        assertEquals("18446744073709551615", w.nonce.toString())
        assertEquals(16, w.token.size)
        val e = assertThrows(Handshake.Rejected::class.java) { Handshake.parse(byteArrayOf(0x82.toByte(), 3)) }
        assertEquals(3, e.reason)
        assertThrows(Exception::class.java) { Handshake.parse(ByteArray(5)) }
    }

    @Test fun readsNestedLayouts() {
        val v = parseSessionView(
            json(
                """{"session_id":"session:a","label":"work","revision":7,"active_window_id":"window:1","future":true,"windows":[{"window_id":"window:1","label":"x","focused_block_id":"block:2",
                "layers":[{"layer_id":"layer:1","kind":"tiled","bounds":[0,0,1,1],"layout":{"rect":[0,0,1,1],"split_id":"s","split":{"direction":"horizontal","before":{"rect":[0,0,0.5,1],"block_id":"block:1"},"after":{"rect":[0.5,0,0.5,1],"block_id":"block:2"}}},
                "blocks":[{"block_id":"block:1","label":"a","creator_name":"com.superlogical.terminal"},{"block_id":"block:2","label":"b","creator_name":"com.superlogical.terminal","owner":"client:9"}]},
                {"layer_id":"layer:2","kind":"floating","bounds":[0.2,0.2,0.5,0.5],"state":"minimized","layout":{"rect":[0.2,0.2,0.5,0.5],"block_id":"block:3"},"blocks":[{"block_id":"block:3","creator_name":"com.superlogical.terminal"}]}]}]}""",
            ),
        )
        val tab = v.tabs.single()
        assertEquals(3, tab.panes.size)
        assertEquals(0.5f, tab.panes[1].rect.x)
        assertEquals("client:9", tab.panes[1].owner)
        assertEquals("block:2", tab.primary?.blockId)
        assertTrue(tab.panes[2].floating && tab.panes[2].minimized)
        assertEquals(0.2f, tab.panes[2].rect.x)
    }

    /** The rects are fractions of the window, as Rex 1.0.1 sends them, and not of the layer. */
    @Test fun readsFloatingPanesWhereTheyAre() {
        fun block(id: String) = """{"block_id":"$id","creator_name":"com.superlogical.terminal"}"""
        val v = parseSessionView(
            json(
                """{"session_id":"s","windows":[{"window_id":"w","layers":[
                {"layer_id":"one","kind":"floating","bounds":[0.15,0.15,0.7,0.7],"layout":{"rect":[0.15,0.15,0.7,0.7],"block_id":"a"},"blocks":[${block("a")}]},
                {"layer_id":"three","kind":"floating","bounds":[0.2,0.1,0.6,0.5],"layout":{"rect":[0.2,0.1,0.6,0.5],"split":{"split_id":"x","direction":"horizontal","ratio":0.25,
                "before":{"rect":[0.2,0.1,0.15,0.5],"block_id":"b"},"after":{"rect":[0.35,0.1,0.45,0.5],"split":{"split_id":"y","direction":"vertical","ratio":0.5,
                "before":{"rect":[0.35,0.1,0.45,0.25],"block_id":"c"},"after":{"rect":[0.35,0.35,0.45,0.25],"block_id":"d"}}}}},"blocks":[${block("b")},${block("c")},${block("d")}]}]}]}""",
            ),
        )
        val (a, b, c, d) = v.tabs.single().panes
        assertEquals(Rect4(0.15f, 0.15f, 0.7f, 0.7f), a.rect)
        assertEquals(a.rect, a.bounds)
        assertEquals(listOf(Rect4(0.2f, 0.1f, 0.15f, 0.5f), Rect4(0.35f, 0.1f, 0.45f, 0.25f), Rect4(0.35f, 0.35f, 0.45f, 0.25f)), listOf(b, c, d).map { it.rect })
        for (p in listOf(b, c, d)) assertEquals(Rect4(0.2f, 0.1f, 0.6f, 0.5f), p.bounds)
        // Half as wide and further down, all of it moves along.
        val to = Rect4(0.5f, 0.4f, 0.3f, 0.5f)
        val at = d.rect.along(d.bounds, to)
        for ((want, got) in listOf(0.575f to at.x, 0.65f to at.y, 0.225f to at.w, 0.25f to at.h)) assertEquals(want, got, 1e-5f)
        assertEquals(d.rect, d.rect.along(d.bounds, d.bounds))
    }

    @Test fun blockedBeatsWorking() {
        fun s(id: String, st: ActivityState, at: Long) = ProgramStatus(id, st, null, null, null, null, null, at)
        val b = BlockInfo(statuses = mapOf("a" to s("a", ActivityState.Working, 9), "b" to s("b", ActivityState.Blocked, 1), "c" to s("c", ActivityState.Idle, 20)))
        assertEquals(ActivityState.Blocked, b.status?.state)
        assertNull(BlockInfo(statuses = mapOf("c" to s("c", ActivityState.Idle, 20))).status)
    }

    /** Records as Claude Code 2.1.358 reports them. */
    private fun claude(root: String, helper: String = "working") = BlockInfo(
        statuses = listOf(
            """{"app":"claude-code","effective_app":"claude-code","updated_at":"2026-12-29T14:18:47.145620194-03:00",$root}""",
            """{"id":"bffnrmkkb","state":"$helper","app":"claude-code","effective_app":"claude-code","title":"Sleep for 600 seconds in background","updated_at":"2026-12-29T14:18:46.031613036-03:00"}""",
        ).map { parseProgramStatus(json(it)) }.associateBy { it.id },
    )

    @Test fun aBackgroundShellDoesNotSpeakForAnAgentAtRest() {
        // Interrupted, with the shell still there.
        assertNull(claude(""""state":"idle"""").status)
        assertEquals(ActivityState.Done, claude(""""state":"done"""").status?.state)
        assertEquals(ActivityState.Working, claude(""""state":"working"""").status?.state)
        // A helper that needs an answer is never hidden.
        assertEquals(ActivityState.Blocked, claude(""""state":"idle"""", helper = "blocked").status?.state)
    }

    @Test fun anAgentWithOnlyAShellLeftIsDone() {
        val finished = claude(""""state":"working","msg":"1 shell still running"""")
        assertEquals(ActivityState.Done, finished.status?.state)
        assertEquals(ActivityState.Done, finished.main?.state)
        // Without a message, the alert shows the agent's last reply.
        assertNull(finished.main?.message)
        assertEquals(ActivityState.Working, finished.statuses["bffnrmkkb"]?.state)
        assertEquals(ActivityState.Working, claude(""""state":"working","msg":"Checking what is still running"""").status?.state)
    }

    @Test fun readsProgramStatus() {
        val s = parseProgramStatus(json("""{"state":"blocked","kind":"permission","app":"claude","msg":"Allow?","updated_at":"2026-12-28T03:48:03.314082611-03:00"}"""))
        assertEquals(ActivityState.Blocked, s.state)
        assertEquals("Allow?", s.message)
        assertTrue(s.updatedAt > 1_798_000_000_000)
        assertEquals(ActivityState.Idle, parseProgramStatus(json("""{"state":"brand-new"}""")).state)
    }

    @Test fun namesPrograms() {
        fun p(name: String, script: String? = null) = Programs.find(BlockInfo(process = ProcessInfo(name, "/usr/bin/$name", null, script, null))).name
        assertEquals("Claude Code", p("claude"))
        assertEquals("Codex", p("node", "/usr/lib/node_modules/.bin/codex.js"))
        assertEquals("Node.js", p("node", "/srv/app/server.js"))
        assertEquals("Shell", p("-zsh"))
        assertEquals("mytool", p("mytool"))
    }

    @Test fun namesTabs() {
        fun row(title: String?, process: String, label: String = "Window 1a2b3c4d"): String {
            val pane = Pane("b", "shell", TERMINAL, null, Rect4.Full, "l", floating = false, minimized = false)
            val info = BlockInfo(title = title, process = ProcessInfo(process, "/usr/bin/$process", null, null, "/home/a/Dev/app"))
            return TabRow(Tab("t", label, "b", null, listOf(pane)), HostState(blocks = mapOf("b" to info)), generated = true).title
        }
        assertEquals("Fix the login", row("✳ Fix the login", "claude"))
        assertEquals("Release", row("✳ Fix the login", "claude", label = "Release"))
        assertEquals("app", row("a@box:~/Dev/app", "zsh"))
        assertEquals("Claude Code", row("", "claude"))
    }

    @Test fun encodesKeys() {
        fun k(s: String) = KeyInput.parse(s)!!.toJson()
        assertEquals("key_c", k("ctrl+c").str("key"))
        assertEquals("ctrl", k("ctrl+c").str("mods"))
        assertEquals("", k("ctrl+c").str("text"))
        assertEquals("shift", k("shift+tab").str("mods"))
        assertEquals("tab", k("shift+tab").str("key"))
        assertEquals("equal", k("ctrl++").str("key"))
        assertEquals("shift+ctrl", k("ctrl++").str("mods"))
        assertEquals("f12", k("f12").str("key"))
        assertNull(KeyInput.parse("hyper+x"))
        assertNull(KeyInput.parse("nonsense"))
        val upper = KeyInput.text("A").toJson()
        assertEquals("shift", upper.str("consumed_mods"))
        assertEquals("97", upper.str("unshifted_codepoint"))
        val word = KeyInput.text("ção").toJson()
        assertEquals("unidentified", word.str("key"))
        assertEquals("ção", word.str("text"))
    }

    @Test fun shortensPaths() {
        assertEquals("~/code", shortenHome("/home/ana/code", "/home/ana"))
        assertEquals("~", shortenHome("/Users/ana", null))
        assertEquals("/home/anabel", shortenHome("/home/anabel", "/home/ana"))
        assertEquals("/etc", shortenHome("/etc", "/home/ana"))
    }

    @Test fun tellsTime() {
        assertEquals("now", ago(1_000, 30_000))
        assertEquals("3m", ago(1_000, 190_000))
        assertEquals("2h", ago(1_000, 7_300_000))
        assertEquals("", ago(0, 5))
    }

    @Test fun textFromProgramsIsDisarmed() {
        assertEquals("Approve rm -rf /tmp/x?", dev.rexile.core.plainText("Approve \u202Erm -rf\u202C\u200B /tmp/x?\u0007"))
        assertEquals("one two", dev.rexile.core.plainText(" one\ntwo "))
        // Joiners hold emoji together.
        assertEquals("👩\u200D💻", dev.rexile.core.plainText("👩\u200D💻"))
    }

    @Test fun progressStandsInForAStatus() {
        fun report(s: String) = dev.rexile.core.parseProgress(RexJson.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject)
        val half = report("""{"state":"set","progress":50}""")
        val info = dev.rexile.core.BlockInfo(report = half)
        assertEquals(dev.rexile.core.ActivityState.Working, info.status?.state)
        assertEquals(50, info.status?.progress)
        assertEquals(null, report("""{"state":"remove"}"""))
        assertEquals(null, report("""{"state":"indeterminate"}""")!!.progress)
        // A real status says more, even an idle one.
        val idle = dev.rexile.core.ProgramStatus("", dev.rexile.core.ActivityState.Idle, null, null, null, null, null, 1)
        assertEquals(null, info.copy(statuses = mapOf("" to idle)).status)
    }

    @Test fun progressLastsUntilItsProgramEnds() {
        fun process(name: String, pid: Int?) = dev.rexile.core.ProcessInfo(name, "/usr/bin/$name", name, null, "/tmp", pid = pid)
        val shell = process("bash", 10)
        val half = dev.rexile.core.ProgressReport(dev.rexile.core.ActivityState.Working, 50)
        val prompt = dev.rexile.core.BlockInfo(report = half).withProcess(shell)
        // The first process that's known of can't have replaced another.
        assertEquals(half, prompt.report)
        val script = prompt.withProcess(process("make", 20), listOf(10))
        assertEquals(half, script.report)
        val child = script.withProcess(process("cc", 30), listOf(20, 10))
        assertEquals(half, child.report)
        // A process group keeps its ID while the program in it changes.
        assertEquals(half, script.withProcess(process("sleep", 20), listOf(10)).report)
        // The next program may have reported before the server told of it.
        assertEquals(half, script.withProcess(process("tar", 40), listOf(10)).report)
        assertEquals(half, prompt.withProcess(shell.copy(cwd = "/")).report)
        assertEquals(half, prompt.withProcess(process("zsh", 10)).report)

        assertEquals(null, script.withProcess(shell).report)
        assertEquals(null, child.withProcess(shell).report)
        assertEquals(null, script.withProcess(null).report)
        // A shell inside another one, or under login on a Mac, has processes above it too.
        assertEquals(null, script.copy(parents = listOf(10, 5)).withProcess(shell, listOf(5)).report)
        // Without the ancestry there's no telling, so a change ends it.
        assertEquals(null, prompt.withProcess(process("make", 20)).report)
        assertEquals(null, prompt.withProcess(process("make", null)).report)
    }
}
