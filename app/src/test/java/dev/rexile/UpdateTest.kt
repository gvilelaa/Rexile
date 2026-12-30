package dev.rexile

import dev.rexile.data.Settings
import dev.rexile.data.decodeSettings
import dev.rexile.net.Advice
import dev.rexile.net.Release
import dev.rexile.net.Updates
import dev.rexile.net.Updates.Answer
import dev.rexile.net.Updates.Failure
import dev.rexile.net.Version
import dev.rexile.net.advise
import dev.rexile.net.parseReleases
import dev.rexile.net.plainNotes
import dev.rexile.ui.Verdict
import dev.rexile.ui.verdict
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class UpdateTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val open = ArrayList<ServerSocket>()

    @After fun tearDown() {
        scope.cancel()
        open.forEach { it.close() }
    }

    private fun v(name: String) = checkNotNull(Version.of(name)) { name }
    private fun release(name: String, preview: Boolean = v(name).preview) = Release(v(name), preview, "", true)
    private fun json(tag: String, prerelease: Boolean = "-" in tag, extra: String = "") = """{"tag_name":"$tag","draft":false,"prerelease":$prerelease$extra}"""

    // ---- Versions ----

    @Test fun versionsComeInTheOrderOfTheirReleases() {
        val order = listOf(
            "0.9.1", "0.9.10", "0.10.0-alpha.1", "0.10.0-alpha.12", "0.10.0-beta.1", "0.10.0-rc.1", "0.10.0-rc.2", "0.10.0-rc.10", "0.10.0", "0.10.1-alpha.1", "0.10.1",
            "0.11.0-beta.3", "1.0.0-rc.1", "1.0.0", "10.0.0",
        )
        assertEquals(order, order.shuffled().map(::v).sorted().map { it.toString() })
        assertTrue(v("0.10.0-rc.2") < v("0.10.0-rc.10"))
        assertEquals(0, v("0.10.0").compareTo(v("0.10.0")))
        // The app's own version has to be one of these, or About has no check.
        assertEquals(BuildConfig.VERSION_NAME, v(BuildConfig.VERSION_NAME).toString())
    }

    @Test fun whatIsNoVersionIsRefused() {
        for (name in listOf("", "1", "1.0", "1.0.0.0", "v1.0.0", "1.0.0-", "1.0.0-rc", "1.0.0-rc.", "1.0.0-rc2", "1.0.0-RC.2", "1.0.0-dev.1", "01.0.0", "1.0.0-rc.02", "1.0.0+5", "1.0.0 ", "-1.0.0", "99999999999.0.0", "1.0.0/../../x", "١.0.0", "1.0.0\n"))
            assertNull(name, Version.of(name))
    }

    // ---- Channels ----

    @Test fun eachChannelIsOfferedOnlyWhatIsNewerInIt() {
        val all = listOf("0.10.0-rc.10", "0.9.1", "0.10.0-rc.2", "0.9.0").map(::release)
        fun update(installed: String, previews: Boolean) = (advise(v(installed), all, previews) as? Advice.Update)?.release?.version?.toString()
        assertEquals("0.9.1", update("0.9.0", false))
        assertEquals("0.10.0-rc.10", update("0.9.0", true))
        assertEquals("0.10.0-rc.10", update("0.10.0-rc.2", true))
        assertEquals(Advice.Latest(v("0.9.1")), advise(v("0.9.1"), all, false))
        assertEquals(Advice.Latest(v("0.10.0-rc.10")), advise(v("0.10.0-rc.10"), all, true))
        // A candidate is ahead of the last stable version, and that isn't something to go back to.
        assertEquals(Advice.Ahead(v("0.9.1")), advise(v("0.10.0-rc.2"), all, false))
        assertEquals(Advice.Ahead(v("0.10.0-rc.10")), advise(v("0.10.0"), all, true))
        assertEquals("0.10.0", (advise(v("0.10.0-rc.10"), all + release("0.10.0"), false) as Advice.Update).release.version.toString())
        assertEquals(Advice.NoRelease, advise(v("0.9.0"), emptyList(), true))
        assertEquals(Advice.NoRelease, advise(v("0.9.0"), listOf(release("0.10.0-rc.1")), false))
        // One that GitHub marks as a pre-release is a preview, whatever its name.
        assertEquals(Advice.Latest(v("0.9.1")), advise(v("0.9.1"), all + release("0.11.0", preview = true), false))
    }

    @Test fun noPairOfVersionsLeadsBackOrToAnUnwantedPreview() {
        val names = listOf("0.9.0", "0.9.1", "0.10.0-alpha.1", "0.10.0-beta.2", "0.10.0-rc.2", "0.10.0-rc.10", "0.10.0", "1.0.0-rc.1")
        for (installed in names) for (a in names) for (b in names) for (previews in listOf(false, true)) {
            val r = (advise(v(installed), listOf(release(a), release(b)), previews) as? Advice.Update)?.release ?: continue
            assertTrue("$installed to ${r.version}", r.version > v(installed) && (previews || !r.preview))
        }
    }

    @Test fun theChannelIsStableUnlessSomeoneChanged() {
        assertFalse(Settings().updatePreviews)
        assertFalse(decodeSettings("""{"developerMode":true}""").updatePreviews)
    }

    // ---- GitHub's list ----

    @Test fun readsTheListAndMakesItsOwnAddresses() {
        val apk = ""","body":"Notes","html_url":"https://evil.example/","assets":[{"name":"rexile-0.9.1-arm64-v8a.apk","state":"uploaded","browser_download_url":"https://evil.example/a.apk"}]"""
        val r = parseReleases("[${json("v0.9.1", extra = apk)}]")!!.single()
        assertEquals("https://github.com/gvilelaa/Rexile/releases/tag/v0.9.1", r.page)
        assertEquals("https://github.com/gvilelaa/Rexile/releases/download/v0.9.1/rexile-0.9.1-arm64-v8a.apk", r.download)
        assertTrue(r.hasApk && !r.preview && r.notes == "Notes")
        for (assets in listOf("[]", """[{"name":"rexile-0.9.0-arm64-v8a.apk","state":"uploaded"}]""", """[{"name":"rexile-0.9.1-arm64-v8a.apk","state":"starter"}]"""))
            assertFalse(assets, parseReleases("[${json("v0.9.1", extra = ""","assets":$assets""")}]")!!.single().hasApk)
    }

    @Test fun skipsWhatItCannotReadUnlessThatIsEverything() {
        val mixed = parseReleases("""[${json("nightly")},{"name":"no tag"},7,${json("v0.9.1", extra = ""","body":null""")},${json("0.9.2")},${json("v0.9.3", extra = ""","body":{}""")},{"tag_name":"v0.9.4","draft":true}]""")
        assertEquals(listOf("0.9.1"), mixed!!.map { it.version.toString() })
        assertEquals(emptyList<Release>(), parseReleases("[]"))
        for (bad in listOf("", "null", "{}", "<html>Sign in</html>", "[${json("nightly")}]", "[1,2]", """[{"tag_name":"v0.9.1"}""", "[".repeat(200_000))) assertNull(bad.take(40), parseReleases(bad))
    }

    @Test fun notesAreOnlyText() {
        assertEquals(
            "Added\n\n• Bold code and a link\n  • nested image <b>x</b>\n#tag",
            plainNotes("### Added\r\n\r\n- **Bold** `code` and [a link](https://evil.example)\n  * nested ![image](http://evil.example/p.png) <b>x</b>\n#tag\n"),
        )
        assertEquals("gpj.apk 👩‍💻", plainNotes("\u202Egpj.apk\u0000\u200B 👩‍💻"))
        assertEquals(20_001, plainNotes("a".repeat(50_000)).length)
        val began = System.nanoTime()
        plainNotes("[".repeat(50_000))
        assertTrue(System.nanoTime() - began < 2_000_000_000)
    }

    // ---- Asking ----

    /** Answers each connection with the next of [answers], and then with the last one again. */
    private inner class Fake(vararg answers: (OutputStream) -> Unit) {
        val asked = CopyOnWriteArrayList<List<String>>()
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { open += it }
        val url = "http://127.0.0.1:${socket.localPort}/repos/gvilelaa/Rexile/releases?per_page=30"

        init {
            thread(isDaemon = true) {
                while (true) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    val lines = ArrayList<String>()
                    s.getInputStream().bufferedReader().run { while (true) lines += readLine()?.ifEmpty { null } ?: break }
                    asked += lines
                    val answer = answers[minOf(asked.size, answers.size) - 1]
                    thread(isDaemon = true) { runCatching { s.use { answer(it.getOutputStream()) } } }
                }
            }
        }
    }

    private fun reply(status: String, body: String = "", vararg headers: String): (OutputStream) -> Unit = { out ->
        out.write((listOf("HTTP/1.1 $status", "Content-Length: ${body.toByteArray().size}", "Connection: close") + headers).joinToString("\r\n", postfix = "\r\n\r\n$body").toByteArray())
        out.flush()
    }

    private var time = 0L
    private fun updates(url: String, timeoutMs: Long = 5_000) = Updates(scope, url.toHttpUrl(), timeoutMs) { time }

    private fun Updates.ask(): Answer = runBlocking {
        assertTrue("It didn't ask", check())
        withTimeout(10_000) { state.first { !it.checking }.answer!! }
    }

    private fun Updates.fails() = (ask() as Answer.Failed).why

    @Test fun theRequestSaysNothingAboutThePhone() {
        val fake = Fake(reply("200 OK", "[${json("v0.9.1")}]", "Set-Cookie: id=1; Path=/", "ETag: \"abc\""))
        val u = updates(fake.url)
        assertEquals("0.9.1", (u.ask() as Answer.Listed).releases.single().version.toString())
        time += 60_000
        u.ask()
        val host = fake.url.toHttpUrl().run { "$host:$port" }
        val expected = listOf(
            "GET /repos/gvilelaa/Rexile/releases?per_page=30 HTTP/1.1", "User-Agent: Rexile", "Accept: application/vnd.github+json", "X-GitHub-Api-Version: 2022-11-28",
            "Host: $host", "Connection: Keep-Alive", "Accept-Encoding: gzip",
        )
        // The second one doesn't carry the cookie or the ETag either.
        assertEquals(listOf(expected, expected), fake.asked.toList())
    }

    @Test fun asksOnceAMinuteAndAgainAfterAFailure() {
        val fake = Fake(reply("500 Oops"), reply("200 OK", "[]"))
        val u = updates(fake.url)
        assertEquals(Failure.Refused(500), u.fails())
        assertEquals(emptyList<Release>(), (u.ask() as Answer.Listed).releases)
        time += 59_999
        assertFalse(u.check())
        assertEquals(2, fake.asked.size)
        time += 1
        u.ask()
        assertEquals(3, fake.asked.size)
    }

    @Test fun waitsAsLongAsGitHubAsks() {
        // GitHub's clock counts, and not the phone's. This one says ten minutes.
        val date = "Date: Wed, 30 Dec 2026 05:58:07 GMT"
        val fake = Fake(
            reply("403 rate limit exceeded", "{}", "X-RateLimit-Remaining: 0", "X-RateLimit-Reset: ${1798610287 + 600}", date),
            reply("429 Too Many Requests", "{}", "Retry-After: 120"), reply("429 Too Many Requests", "{}", "Retry-After: 99999999999"),
            reply("403 Forbidden", "{}", "Retry-After: soon"), reply("403 Forbidden", "{}", "X-RateLimit-Remaining: 12"),
        )
        val u = updates(fake.url)
        for (seconds in listOf(600, 120, 3_600, 60)) {
            val left = (u.fails() as Failure.Limited).until - System.currentTimeMillis()
            assertTrue("$left for $seconds", left in seconds * 1000L - 5_000..seconds * 1000L)
            time += seconds * 1000L - 1
            assertFalse(u.check())
            time += 1
        }
        assertEquals(Failure.Refused(403), u.fails())
        assertEquals(5, fake.asked.size)
    }

    @Test fun followsRedirectsOnlyOnTheSameServer() {
        val other = Fake(reply("200 OK", "[${json("v9.9.9")}]"))
        for (to in listOf("Location: ${other.url}", "Location: https://api.github.com/x", "Location: http://localhost:1/", "Location: file:///etc/hosts", "X-Location: none"))
            assertEquals(to, Failure.Invalid, updates(Fake(reply("302 Found", "", to), reply("200 OK", "[]")).url).fails())
        assertEquals(0, other.asked.size)
        val renamed = Fake(reply("301 Moved", "", "Location: /repositories/1/releases?per_page=30"), reply("200 OK", "[${json("v0.9.1")}]"))
        assertEquals(1, (updates(renamed.url).ask() as Answer.Listed).releases.size)
        assertEquals("GET /repositories/1/releases?per_page=30 HTTP/1.1", renamed.asked[1][0])
        val loop = Fake(reply("302 Found", "", "Location: /again"))
        assertEquals(Failure.Invalid, updates(loop.url).fails())
        assertEquals(3, loop.asked.size)
    }

    @Test fun badAnswersAreFailuresAndNothingMore() {
        assertEquals(Failure.Refused(404), updates(Fake(reply("404 Not Found", """{"message":"Not Found"}""")).url).fails())
        assertEquals(Failure.Invalid, updates(Fake(reply("200 OK", "<html>Sign in to this Wi-Fi</html>")).url).fails())
        assertEquals(Failure.Offline, updates(Fake({ it.write("nonsense\r\n\r\n".toByteArray()) }).url).fails())
        // Ends before what it announced.
        assertEquals(Failure.Offline, updates(Fake({ it.write("HTTP/1.1 200 OK\r\nContent-Length: 500\r\n\r\n[".toByteArray()) }).url).fails())
    }

    @Test fun aHugeAnswerIsCutOffEvenWhenItComesCompressed() {
        val notes = ""","body":"${"a".repeat(1 shl 20)}""""
        assertEquals(Failure.Invalid, updates(Fake(reply("200 OK", "[${json("v0.9.1", extra = notes)}]")).url).fails())
        val packed = java.io.ByteArrayOutputStream().also { b -> java.util.zip.GZIPOutputStream(b).use { z -> repeat(200) { z.write(ByteArray(1 shl 20) { '['.code.toByte() }) } } }.toByteArray()
        assertTrue(packed.size < 1 shl 20)
        val bomb = Fake({ it.write("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: ${packed.size}\r\n\r\n".toByteArray()); it.write(packed) })
        assertEquals(Failure.Invalid, updates(bomb.url).fails())
        val endless = Fake({ out -> out.write("HTTP/1.1 200 OK\r\n\r\n".toByteArray()); while (true) out.write(ByteArray(8192) { 32 }) })
        assertEquals(Failure.Invalid, updates(endless.url).fails())
    }

    @Test fun slowAndMissingServersEndTheCheck() {
        val silent = Fake({ Thread.sleep(20_000) })
        assertEquals(Failure.Slow, updates(silent.url, 400).fails())
        // Each byte comes in time, but the whole answer never does.
        val trickle = Fake({ out -> out.write("HTTP/1.1 200 OK\r\n\r\n".toByteArray()); while (true) { out.write(32); out.flush(); Thread.sleep(50) } })
        assertEquals(Failure.Slow, updates(trickle.url, 600).fails())
        val gone = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertEquals(Failure.Offline, updates("http://127.0.0.1:$gone/").fails())
    }

    // ---- What it says ----

    @Test fun onlyAnUpdateIsRecommended() {
        val all = listOf(release("0.9.1"), release("0.10.0-rc.2"), release("0.10.0-rc.10"))
        fun say(installed: String, previews: Boolean, list: List<Release> = all) = verdict(Answer.Listed(list, 0), v(installed), previews) { "14:35" }
        assertEquals("0.10.0-rc.10", say("0.10.0-rc.2", true).release!!.version.toString())
        assertTrue("uninstalling" in say("0.9.1", true).text)
        assertFalse("uninstalling" in say("0.9.0", false).text)
        val ahead = say("0.10.0-rc.2", false)
        assertEquals("0.10.0-rc.2 is newer than the latest stable version, 0.9.1. Turn on Include Previews to look for newer previews.", ahead.text)
        // Someone on stable versions never hears about a preview by name.
        for (installed in listOf("0.9.0", "0.9.1", "0.10.0-rc.2")) assertFalse("rc.10" in say(installed, false).run { title + text })
        assertEquals("No stable release yet", say("0.9.0", false, all.drop(1)).title)
        val failures = listOf(Failure.Offline, Failure.Slow, Failure.Limited(0), Failure.Refused(404), Failure.Invalid)
        for (v in listOf(ahead, say("0.9.1", false), say("0.10.0", true), say("0.9.0", true, emptyList()))) assertTrue(v.release == null && v.kind == Verdict.Kind.Fine)
        for (f in failures) verdict(Answer.Failed(f, 0), v("0.9.1"), true) { "14:35" }.let { assertTrue(it.release == null && it.kind == Verdict.Kind.Trouble) }
    }
}
