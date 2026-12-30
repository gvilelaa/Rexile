package dev.rexile.core

import android.os.SystemClock
import dev.rexile.net.Address
import dev.rexile.net.LocalNetworkBlocked
import dev.rexile.net.Route
import dev.rexile.net.SignInRefused
import dev.rexile.net.TailnetBlocked
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** How many events each host keeps. The oldest go first. */
const val HISTORY_LIMIT = 100

/** A stream that breaks again this soon is one more time of the same trouble. */
private const val AGAIN_MS = 60_000L

enum class Carrier(val words: String) { Wifi("Wi-Fi"), Mobile("mobile data"), Ethernet("Ethernet"), Other("another network") }

data class PhoneNetwork(val by: Carrier, val vpn: Boolean) {
    val words get() = by.words + if (vpn) " with a VPN" else ""
}

enum class Way(val words: String) {
    Direct("direct"), BuiltIn("built-in Tailscale"), Ssh("SSH");

    companion object {
        fun of(r: Route) = if (r.address is Address.Ssh) Ssh else if (r.builtIn) BuiltIn else Direct
    }
}

/**
 * What went wrong, from a fixed list and with a number at most. The message of an error can name an address or a person,
 * or quote the server, and people paste this into public issues. So it stops here.
 */
data class Trouble(val kind: Kind, val code: Int? = null) {
    enum class Kind(val words: String) {
        Name("the name wasn’t found"), Silence("nothing answered"), Slow("no answer in time"), Certificate("the certificate isn’t valid"),
        SignIn("the sign-in was refused"), Tailnet("the tailnet keeps this device out"), LocalNetwork("Android keeps the app off the local network"),
        Forbidden("the server doesn’t let this device in"),
        NotRex("the answer wasn’t from Rex"), Closed("the server closed it"), Refused("the server refused the stream"),
        Screen("the screen couldn’t be restored"), Broken("the connection broke"), Other("something else went wrong"),
    }

    val words get() = kind.words + if (code == null) "" else " ($code)"

    companion object {
        fun of(e: Throwable?): Trouble {
            // SSH wraps what happened. A chain of causes can also lead back to itself.
            for (c in generateSequence(e) { it.cause }.take(8)) return known(c) ?: continue
            return Trouble(if (e is IOException) Kind.Broken else Kind.Other)
        }

        private fun known(e: Throwable): Trouble? = when (e) {
            is SignInRefused -> Trouble(Kind.SignIn)
            is TailnetBlocked -> Trouble(Kind.Tailnet)
            is LocalNetworkBlocked -> Trouble(Kind.LocalNetwork)
            is java.net.UnknownHostException -> Trouble(Kind.Name)
            is java.net.ConnectException, is java.net.NoRouteToHostException -> Trouble(Kind.Silence)
            is java.net.SocketTimeoutException, is kotlinx.coroutines.TimeoutCancellationException -> Trouble(Kind.Slow)
            is javax.net.ssl.SSLHandshakeException, is javax.net.ssl.SSLPeerUnverifiedException -> Trouble(Kind.Certificate)
            is Handshake.Rejected -> Trouble(Kind.Refused, e.reason)
            is RexException -> when (e.code) {
                "forbidden" -> Trouble(Kind.Forbidden)
                "http" -> Trouble(Kind.NotRex, e.status)
                "closed" -> if (e.status > 0) Trouble(Kind.Closed, e.status) else Trouble(Kind.Broken)
                "snapshot" -> Trouble(Kind.Screen)
                else -> null
            }
            else -> null
        }
    }
}

/** How a terminal got its screen back. */
sealed interface Return {
    /** The same stream went on, with nothing missing. */
    data object Resumed : Return
    data object First : Return

    /** The stream couldn't go on, so the server sent the screen again. */
    data class Snapshot(val why: Why, val code: Int? = null) : Return

    enum class Why { Late, Refused, Closed, Unknown }
}

/** One thing that happened. None of these can hold text, and the numbers of terminals mean nothing elsewhere. */
sealed interface Event {
    data class Network(val now: PhoneNetwork?, val goneMs: Long? = null) : Event
    data object Away : Event
    data class Back(val awayMs: Long) : Event
    data class Connected(val way: Way, val tries: Int, val tookMs: Long) : Event
    data class Unreached(val tries: Int, val spanMs: Long, val last: Trouble) : Event
    data class Lost(val lastedMs: Long, val why: Trouble) : Event

    /** Rexile hung up. [lastedMs] is null when there was no connection yet. */
    data class Stopped(val lastedMs: Long?, val away: Boolean) : Event

    /** [broke] is whether the stream was lost, rather than paused because nobody was looking. */
    data class Returned(val terminal: Int, val how: Return, val tookMs: Long, val broke: Boolean = false, val tries: Int = 1, val times: Int = 1, val spanMs: Long = 0) : Event
    data class Stuck(val terminal: Int, val tries: Int, val spanMs: Long, val last: Trouble) : Event
    data class Ended(val terminal: Int) : Event
}

/** [block] finds the name of a terminal on this phone's screen. It never goes into a report. */
class HistoryEntry(val id: Long, val at: Long, internal val until: Long, val block: String?, val event: Event)

/**
 * What happened between leaving the app and the return of each terminal, for one host. It lives in memory: writing it
 * down would take work in the background and leave a diary of the phone's use. When Android ends the app, a new history
 * starts, and [since] tells.
 *
 * Only changes of a connection come here, never output or keys, so it costs nothing while all goes well. Retries change
 * one entry instead of adding more.
 */
class History(private val clock: () -> Long = SystemClock::elapsedRealtime, private val wall: () -> Long = System::currentTimeMillis) {
    val since = wall()
    private val list = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val entries: StateFlow<List<HistoryEntry>> = list
    private var ids = 0L

    // The host.
    private var leftAt: Long? = null
    private var offlineAt: Long? = null
    private var beganAt: Long? = null
    private var triedAt = 0L
    private var onlineAt: Long? = null
    private var tries = 0

    private enum class Gap { First, Hidden, Away, Dropped }
    private class Absence(var gap: Gap, var since: Long) {
        var tries = 0
        var snapshot: Return.Snapshot? = null
    }
    private val absent = HashMap<String, Absence>()

    /** Blocks by order of appearance. */
    private val numbers = HashMap<String, Int>()
    private var lastNumber = 0
    private fun number(block: String) = numbers.getOrPut(block) { ++lastNumber }

    private fun add(e: Event, block: String? = null) {
        val all = list.value + HistoryEntry(ids++, wall(), clock(), block, e)
        list.value = all.takeLast(HISTORY_LIMIT)
        if (all.size > HISTORY_LIMIT) {
            val listed = list.value.mapNotNullTo(HashSet()) { it.block }
            numbers.keys.retainAll { it in listed || it in absent }
        }
    }

    /**
     * Changes an earlier entry about the same thing instead of adding one. It has to be from the same stretch: tries before
     * and after a change of network say different things.
     */
    private inline fun <reified T : Event> repeat(block: String?, same: (HistoryEntry, T) -> T?): Boolean {
        val all = list.value
        for (i in all.indices.reversed()) {
            val old = all[i]
            val was = old.event
            if (was is T && old.block == block) same(old, was)?.let { now ->
                list.value = all.toMutableList().also { it[i] = HistoryEntry(old.id, old.at, clock(), block, now) }
                return true
            }
            if (was !is Event.Unreached && was !is Event.Returned && was !is Event.Stuck && was !is Event.Ended) return false
        }
        return false
    }

    @Synchronized fun clear() {
        list.value = emptyList()
        numbers.clear()
        lastNumber = 0
    }

    // ---- The phone ----

    /** The phone's default network, or null without one. */
    @Synchronized fun network(now: PhoneNetwork?) {
        val gone = offlineAt
        offlineAt = if (now == null) gone ?: clock() else null
        if (now != null || gone == null) add(Event.Network(now, if (now != null && gone != null) clock() - gone else null))
    }

    @Synchronized fun leave() {
        if (leftAt != null) return
        leftAt = clock()
        // One that was out of sight already is now away for longer than the switch between two tabs.
        absent.values.forEach { if (it.gap == Gap.Hidden) it.gap = Gap.Away }
        add(Event.Away)
    }

    @Synchronized fun back() {
        val from = leftAt ?: return
        leftAt = null
        add(Event.Back(clock() - from))
    }

    // ---- The host ----

    @Synchronized fun start() {
        beganAt = clock()
        tries = 0
    }

    @Synchronized fun attempt() { triedAt = clock() }

    @Synchronized fun connected(way: Way) {
        val now = clock()
        add(Event.Connected(way, tries + 1, now - (beganAt ?: triedAt)))
        onlineAt = now
        beganAt = null
        tries = 0
    }

    /** A connection ended, or an attempt at one did. */
    @Synchronized fun failed(e: Throwable) {
        val now = clock()
        val why = Trouble.of(e)
        val lasted = onlineAt?.let { now - it }
        if (lasted != null) {
            onlineAt = null
            beganAt = now
            return add(Event.Lost(lasted, why))
        }
        tries++
        val took = now - triedAt
        if (!repeat<Event.Unreached>(null) { old, was -> Event.Unreached(was.tries + 1, was.spanMs + now - old.until, why) }) add(Event.Unreached(1, took, why))
    }

    /** Rexile hangs up by itself while it's [away], and otherwise because someone asked for it. */
    @Synchronized fun stop(away: Boolean) {
        if (onlineAt == null && beganAt == null) return
        add(Event.Stopped(onlineAt?.let { clock() - it }, away))
        onlineAt = null
        beganAt = null
        tries = 0
    }

    // ---- Its terminals ----

    /** Someone looks at a terminal, and waits for its screen from now on. */
    @Synchronized fun wanted(block: String) {
        val a = absent[block]
        if (a != null) a.since = clock() else absent[block] = Absence(Gap.First, clock())
    }

    /** A terminal went out of sight, so its stream pauses. */
    @Synchronized fun parked(block: String) {
        absent.getOrPut(block) { Absence(if (leftAt != null) Gap.Away else Gap.Hidden, clock()) }
    }

    /** A stream broke, with the close [code] if the server ended it. */
    @Synchronized fun dropped(block: String, code: Int = 0) {
        val a = absent.getOrPut(block) { Absence(Gap.Dropped, clock()) }
        if (code > 0) a.snapshot = Return.Snapshot(Return.Why.Closed, code)
    }

    /** A stream can't go on. The server said why in [reason], or it's just too late. */
    @Synchronized fun unresumed(block: String, reason: Int? = null) {
        absent[block]?.snapshot = Return.Snapshot(if (reason == null) Return.Why.Late else Return.Why.Refused, reason)
    }

    /** An attempt at a stream failed. When nothing was wrong before, this is where the trouble began. */
    @Synchronized fun missed(block: String) {
        val a = absent[block]
        if (a != null) a.tries++ else absent[block] = Absence(Gap.Dropped, clock())
    }

    /** A terminal shows that it's out of reach. Attempts go on. */
    @Synchronized fun stuck(block: String, e: Throwable?) {
        val a = absent[block] ?: return
        val closed = a.snapshot?.takeIf { e == null && it.why == Return.Why.Closed }
        val now = Event.Stuck(number(block), maxOf(a.tries, 1), clock() - a.since, if (closed != null) Trouble(Trouble.Kind.Closed, closed.code) else Trouble.of(e))
        if (!repeat<Event.Stuck>(block) { _, _ -> now }) add(now, block)
    }

    /** A terminal is live again, either with the stream it had or with a new one. */
    @Synchronized fun returned(block: String, resumed: Boolean) {
        val a = absent.remove(block) ?: return
        val how = when {
            resumed -> Return.Resumed
            a.gap == Gap.First -> Return.First
            else -> a.snapshot ?: Return.Snapshot(Return.Why.Unknown)
        }
        // Going from one tab to another is no outage, and neither is opening one again after a while.
        val usual = when (a.gap) {
            Gap.First -> block in numbers
            Gap.Hidden -> resumed || (how as? Return.Snapshot)?.why == Return.Why.Late
            else -> false
        }
        if (usual && a.tries == 0) return
        val now = clock()
        val e = Event.Returned(number(block), how, now - a.since, a.gap == Gap.Dropped, a.tries + 1)
        val again = repeat<Event.Returned>(block) { old, was ->
            if (was.how != how || was.broke != e.broke || now - old.until > AGAIN_MS) null
            else e.copy(tookMs = maxOf(was.tookMs, e.tookMs), tries = maxOf(was.tries, e.tries), times = was.times + 1, spanMs = was.spanMs + now - old.until)
        }
        if (!again) add(e, block)
    }

    /** A terminal turned out to be gone when its stream wanted to go on. */
    @Synchronized fun ended(block: String) {
        if (absent.remove(block) != null) add(Event.Ended(number(block)), block)
    }

    /** Nobody waits for this terminal any more. */
    @Synchronized fun forget(block: String) { absent -= block }
}

/** A length of time, short enough for a line. */
internal fun span(ms: Long): String {
    val s = ms / 1_000
    return when {
        ms < 100 -> "under 0.1 s"
        ms < 10_000 -> String.format(Locale.ROOT, "%.1f s", ms / 1_000.0)
        s < 60 -> "$s s"
        s < 3_600 -> "${s / 60} min" + if (s % 60 == 0L) "" else " ${s % 60} s"
        s < 86_400 -> "${s / 3_600} h" + if (s / 60 % 60 == 0L) "" else " ${s / 60 % 60} min"
        else -> "${s / 86_400} d" + if (s / 3_600 % 24 == 0L) "" else " ${s / 3_600 % 24} h"
    }
}

private fun tries(n: Int) = if (n == 1) "1 try" else "$n tries"

/** What happened and the facts about it. The screen and the report share these words. */
internal fun Event.words(): Pair<String, String?> = when (this) {
    is Event.Network -> when {
        now == null -> "Network lost" to null
        goneMs != null -> "Network back" to "${now.words}, after ${span(goneMs)}"
        else -> "Network in use" to now.words
    }
    Event.Away -> "In the background" to null
    is Event.Back -> "Back on screen" to "away for ${span(awayMs)}"
    is Event.Connected -> "Connected" to listOfNotNull(way.words, "in ${span(tookMs)}", if (tries > 1) "on try $tries" else null).joinToString(", ")
    is Event.Unreached -> "Couldn’t connect" to "${tries(tries)} in ${span(spanMs)}, ${last.words}"
    is Event.Lost -> "Connection lost" to "connected for ${span(lastedMs)}, ${why.words}"
    is Event.Stopped -> (if (lastedMs == null) "Stopped trying" else "Disconnected") + (if (away) " in the background" else "") to lastedMs?.let { "connected for ${span(it)}" }
    is Event.Returned -> "Terminal $terminal " + when (how) {
        Return.Resumed -> "resumed"
        Return.First -> "opened"
        is Return.Snapshot -> "reloaded"
    } to listOfNotNull(
        if (times > 1) "$times times in ${span(spanMs)}, up to ${span(tookMs)} each" else "in ${span(tookMs)}" + if (broke && (how as? Return.Snapshot)?.why != Return.Why.Closed) " after its stream broke" else "",
        if (tries > 1) "on try $tries" else null,
        (how as? Return.Snapshot)?.words(),
    ).joinToString(", ")
    is Event.Stuck -> "Terminal $terminal couldn’t connect" to "${tries(tries)} in ${span(spanMs)}, ${last.words}"
    is Event.Ended -> "Terminal $terminal had closed" to null
}

private fun Return.Snapshot.words(): String? = when (why) {
    Return.Why.Late -> "too late to resume"
    Return.Why.Closed -> "the server had closed the stream ($code)"
    Return.Why.Refused -> "resume refused, " + when (code) {
        3 -> "the stream was gone (3)"
        5 -> "the handshake took too long (5)"
        else -> "reason $code"
    }
    Return.Why.Unknown -> null
}

/** [entries] as text for a bug report, oldest first. [host] is only a number, because names and addresses can be personal. */
internal fun historyReport(about: String, host: Int, since: Long, entries: List<HistoryEntry>, zone: TimeZone = TimeZone.getDefault()): String = buildString {
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = zone }
    appendLine(about)
    appendLine("Connection history of host $host since ${time.format(Date(since))}, up to $HISTORY_LIMIT events")
    appendLine()
    if (entries.isEmpty()) append("No events")
    entries.forEach { e ->
        val (what, facts) = e.event.words()
        appendLine(time.format(Date(e.at)) + "  " + what + if (facts == null) "" else ": $facts")
    }
}.trimEnd()
