package dev.rexile.core

import dev.rexile.net.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

/** How many failures in a row it takes to call a server unreachable. Attempts go on after that, further and further apart. */
internal const val GIVE_UP = 3

/**
 * How long to wait before the next attempt, or null when another can't help. Most drops last a moment, so the first
 * attempts come quickly. A server that's off costs less and less. A change of network ends any wait at once.
 */
internal fun reconnectDelay(attempt: Int, fatal: Boolean, background: Boolean): Long? = when {
    fatal -> null
    background -> longArrayOf(1_000, 5_000, 15_000, 60_000, 180_000, 600_000, 900_000)[(attempt - 1).coerceIn(0, 6)]
    else -> longArrayOf(300, 1_500, 4_000, 8_000, 15_000, 30_000, 60_000)[(attempt - 1).coerceIn(0, 6)]
}

/** What went wrong with a connection to the host called [name], in words. */
internal fun readable(e: Throwable, name: String): String = when (e) {
    is java.net.UnknownHostException -> "Can’t find $name. If it’s on a tailnet, turn on Tailscale."
    is java.net.ConnectException, is java.net.NoRouteToHostException -> "Nothing answered at that address."
    is java.net.SocketTimeoutException, is TimeoutCancellationException -> "The server took too long to answer."
    is javax.net.ssl.SSLException -> "The server’s certificate isn’t valid for that address."
    else -> e.message ?: e.javaClass.simpleName
}

/** How long an answer may take. A network that has shown itself to be slow gets longer. */
internal fun patience(rttMs: Long, unansweredBytes: Long, hurry: Boolean): Long =
    (if (hurry) (rttMs * 5).coerceIn(4_000, 12_000) else (rttMs * 10).coerceIn(10_000, 25_000)) + unansweredBytes / 10

enum class LinkState { Off, Connecting, Online, Reconnecting, Failed }

internal typealias BlockEdit = (BlockInfo) -> BlockInfo

data class HostState(
    val link: LinkState = LinkState.Off,
    val error: String? = null,
    /** Whether [error] is the tailnet's access rules keeping this phone out. */
    val blockedByRules: Boolean = false,
    val route: String? = null,
    val serverVersion: String? = null,
    /** Null until the server says. */
    val os: ServerOs? = null,
    val serverHostId: String? = null,
    val apiRevision: Int? = null,
    val hostsRevision: Long = 0,
    val order: List<String> = emptyList(),
    val views: Map<String, SessionView> = emptyMap(),
    val blocks: Map<String, BlockInfo> = emptyMap(),
    val connectedAt: Long = 0,
    val drops: Int = 0,
) {
    fun canOpenItems(pane: Pane) = (apiRevision ?: 0) >= 69 && (pane.hostId == null || pane.hostId == serverHostId)
    val sessions: List<SessionView> by lazy { order.mapNotNull(views::get) }

    /** Apply the whole burst to one private copy. Unchanged titles reuse the old map. */
    internal fun edited(changes: Map<String, Collection<BlockEdit>>, existingOnly: Boolean = false): HostState {
        var updated: MutableMap<String, BlockInfo>? = null
        for ((id, edits) in changes) {
            val old = blocks[id]
            if (existingOnly && old == null) continue
            val next = edits.fold(old ?: BlockInfo()) { b, edit -> edit(b) }
            if (next == old) continue
            if (updated == null) updated = blocks.toMutableMap()
            updated[id] = next
        }
        return if (updated == null) this else copy(blocks = updated)
    }

    fun findBlock(blockId: String): Triple<SessionView, Tab, Pane>? {
        for (s in views.values) for (t in s.tabs) for (p in t.panes) if (p.blockId == blockId) return Triple(s, t, p)
        return null
    }
}

/**
 * Whether [next] looks the same to someone at [blockId] in [sessionId]. Agents in other sessions change their titles and
 * progress several times a second, and none of that shows there.
 */
internal fun HostState.sameWithin(sessionId: String, blockId: String, next: HostState): Boolean {
    if (this === next) return true
    // The layouts are the same object unless one of them changed. A new pane can be there before its layout.
    if (views !== next.views || order !== next.order || blocks[blockId] !== next.blocks[blockId]) return false
    if (blocks !== next.blocks) for (tab in views[sessionId]?.tabs.orEmpty()) for (pane in tab.panes) {
        if (blocks[pane.blockId] !== next.blocks[pane.blockId]) return false
    }
    return copy(blocks = next.blocks) == next
}

/** Something the server asked this app to do or show. */
sealed interface HubSignal {
    data class Perform(val callId: String, val action: String, val args: JsonObject?, val sessionId: String?, val blockId: String?, val requester: String) : HubSignal
    data class Prompt(val callId: String, val prompt: JsonObject, val timeoutMs: Long, val action: String? = null) : HubSignal
    data class PromptEnded(val callId: String) : HubSignal
    data class Status(val sessionId: String, val blockId: String, val status: ProgramStatus) : HubSignal
    data class Clipboard(val blockId: String, val sessionId: String, val text: String?, val id: Long?) : HubSignal
    data class Notification(val sessionId: String, val blockId: String, val title: String, val body: String) : HubSignal

    /** What someone typed during an outage stayed here. [text] is what can be kept of it, and never a password. */
    data class Unsent(val sessionId: String, val blockId: String, val text: String?, val why: dev.rexile.core.Unsent) : HubSignal
}
