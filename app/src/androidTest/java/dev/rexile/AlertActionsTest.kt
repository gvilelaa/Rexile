package dev.rexile

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.*
import dev.rexile.data.AppStore
import dev.rexile.data.Host
import dev.rexile.net.Router
import dev.rexile.net.SshPrompts
import dev.rexile.net.Tailscale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Answers alerts from a real server the way Android does. Opt in as for the alerts in [LiveServerTest]. */
@RunWith(AndroidJUnit4::class)
class AlertActionsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val graph get() = context.graph
    private val net = java.net.URI(server).let { BadNetwork(it.host, it.port) }

    /** Someone at the computer. */
    private lateinit var other: HostHub
    private lateinit var phone: HostHub
    private lateinit var activity: android.app.Activity
    private var before = dev.rexile.data.Settings()
    private var session = ""
    private var block = ""

    @Before fun connect() = runBlocking {
        assumeTrue(args.getString("testAlerts") == "true")
        assumeTrue(graph.store.hosts.value.isEmpty() && manager.areNotificationsEnabled())
        before = graph.settings.value
        other = HostHub(Host(name = "test", addresses = listOf(server)), Router(AppStore(context), Tailscale(context), SshPrompts()), { ClientInfo("Rexile", "test", "test") }, scope)
        other.start()
        withTimeout(8_000) { other.state.first { it.link == LinkState.Online } }
        val made = other.newSession("alerts")
        session = made.first
        block = made.second
        activity = InstrumentationRegistry.getInstrumentation().startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        graph.store.updateSettings { it.copy(notifyActivity = true, followRex = false) }
        graph.store.hosts.update { listOf(Host(name = "bench", addresses = listOf(net.url))) }
        phone = withTimeout(5_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        withTimeout(10_000) { phone.state.first { it.link == LinkState.Online && it.findBlock(block) != null } }
        Unit
    }

    @After fun clean() = runBlocking {
        if (session.isEmpty()) return@runBlocking
        runCatching { other.closeSession(session) }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.finish() }
        graph.store.hosts.update { emptyList() }
        graph.store.updateSettings { before }
        other.stop(clean = true)
        net.close()
        scope.cancel()
        manager.cancelAll()
    }

    private suspend fun type(text: String) = other.terminal(session, block, "write") { put("data", text) }
    private suspend fun screen() = other.previewEnd(session, block, 9_000, "text").orEmpty()
    private suspend fun sees(text: String) = withTimeout(8_000) { while (text !in screen()) delay(100) }

    private fun alert() = manager.activeNotifications.firstOrNull { it.tag == "${phone.host.id}/$block" }?.notification
    private fun text() = alert()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
    private fun buttons() = alert()?.actions.orEmpty().map { "${it.title}" }
    private suspend fun shows(ok: () -> Boolean) = runCatching { withTimeout(12_000) { while (!ok()) delay(50) } }.getOrElse { fail("${buttons()} ${text()}") }
    private fun button(label: String) = alert()!!.actions.first { "${it.title}" == label }

    /** Runs [script] as the agent. With [replace] there's no shell to go back to. */
    private suspend fun agent(script: String, replace: Boolean = true) = type(
        "${if (replace) "exec" else "(exec"} -a claude bash <(echo ${android.util.Base64.encodeToString(script.toByteArray(), android.util.Base64.NO_WRAP)} | base64 -d)${if (replace) "" else ")"}\n",
    )
    private fun status(state: String) = "printf '\\033]7501;state=$state:app=claude\\033\\\\'\n"

    /** Asks the same thing as often as it's answered, and says which key each one got. */
    private suspend fun asks(times: String, command: String = "npm test") = agent(
        "for i in $times; do\ncat <<'X'\n\n${"─".repeat(50)}\n Bash command\n\n   $command\n\n Do you want to proceed?\n ❯ 1. Yes\n   2. No\nX\n" +
            status("blocked:kind=permission") + "read -rsn1 k; printf \"\\033[2J\\033[HGOT-\$i-\$k\\n\"\n" + status("working") + "sleep 3\ndone\nsleep 60\n",
    )

    @Test fun answersTheQuestionOnce() = runBlocking {
        asks("A B")
        shows { buttons() == listOf("Yes", "No") }
        val yes = button("Yes")
        if (Build.VERSION.SDK_INT >= 31) {
            assertTrue(yes.actionIntent.isImmutable)
            assertTrue(alert()!!.actions.all { it.isAuthenticationRequired })
        }
        assertTrue(text(), text().startsWith("npm test"))
        yes.actionIntent.send()
        yes.actionIntent.send()
        sees("GOT-A-1")
        shows { text().startsWith("Answered: Yes") }
        // The next question reads the same. The old button doesn't answer it, and leaves its alert alone.
        shows { buttons() == listOf("Yes", "No") }
        yes.actionIntent.send()
        // Wait past the first confirmation's five-second timeout. The second question
        // arrived three seconds after the first answer and must still be actionable.
        delay(2_500)
        assertFalse(screen(), "GOT-B" in screen())
        assertEquals(listOf("Yes", "No"), buttons())
        button("No").actionIntent.send()
        sees("GOT-B-2")
    }

    @Test fun nothingArrivesLate() = runBlocking {
        asks("A B")
        shows { buttons() == listOf("Yes", "No") }
        net.up = false
        net.cut()
        withTimeout(8_000) { phone.state.first { it.link != LinkState.Online } }
        button("Yes").actionIntent.send()
        shows { "out of reach" in text() }
        assertEquals(listOf("Try again", "Open"), buttons())
        val again = button("Try again")
        // Someone answers on the computer, and the agent goes on to ask the same thing again.
        type("2")
        sees("GOT-A-2")
        sees("Do you want to proceed?")
        net.up = true
        phone.nudge()
        withTimeout(15_000) { phone.state.first { it.link == LinkState.Online } }
        again.actionIntent.send()
        delay(4_000)
        assertFalse(screen(), "GOT-B" in screen())
    }

    @Test fun approvesOnlyWhatItShows() = runBlocking {
        asks("A", (1..12).joinToString("\n   ") { "echo step $it" })
        shows { buttons() == listOf("No", "Open") }
        assertTrue(text(), "Open it to read the rest" in text())
    }

    private fun reply(a: Notification.Action, text: String) {
        val i = Intent()
        RemoteInput.addResultsToIntent(a.remoteInputs, i, Bundle().apply { putCharSequence(a.remoteInputs[0].resultKey, text) })
        a.actionIntent.send(context, 0, i)
    }

    @Test fun repliesOnlyToAnAgentAtItsPrompt() = runBlocking {
        agent("printf '\\n● All good\\n\\n'\n" + status("done") + "read -r l; echo HEARD:\$l; sleep 3\n", replace = false)
        shows { buttons() == listOf("Reply") }
        assertEquals("All good", text().lines().first())
        val reply = button("Reply")
        reply(reply, "now the docs")
        sees("HEARD:now the docs")
        // The thread stays, with what was sent as its last word.
        shows { alert()?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }?.messages?.map { "${it.text}" }?.takeLast(2) == listOf("All good", "now the docs") }
        // The agent is gone now, and what's typed there would run.
        delay(4_000)
        reply(reply, "echo RAN\$((40+2))")
        delay(3_000)
        assertFalse(screen(), "RAN" in screen())
    }
}
