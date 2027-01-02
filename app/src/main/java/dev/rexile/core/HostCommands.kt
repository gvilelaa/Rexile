package dev.rexile.core

import dev.rexile.data.Host
import java.util.UUID
import kotlinx.serialization.json.*

// What the app asks a server to do with its sessions, tabs and panes. HostHub owns the connection that carries it.

private fun JsonObjectBuilder.shellBlock(host: Host, cwd: String?, command: String?) {
    putJsonObject("block") {
        put("flavor", SHELL_FLAVOR)
        putJsonObject("options") {
            if (!cwd.isNullOrEmpty()) put("cwd", cwd)
            if (host.shell.isNotBlank()) put("shell", host.shell.trim())
            val run = command ?: host.startupCommand.ifBlank { null }
            if (run != null) put("initial_input", run + "\n")
        }
    }
}

/** Returns the new session and its first block. */
suspend fun HostHub.newSession(label: String, cwd: String? = null, command: String? = null): Pair<String, String> {
    val r = call("session.create") {
        if (label.isNotBlank()) put("label", label)
        putJsonArray("initial_windows") { addJsonObject { putJsonObject("layout") { shellBlock(host, cwd, command) } } }
        put("idempotency_key", UUID.randomUUID().toString())
    }
    val block = r.arr("initial_windows").objects().firstOrNull()?.arr("block_ids")?.firstString().orEmpty()
    return r.str("session_id").orEmpty() to block
}

suspend fun HostHub.newTab(sessionId: String, cwd: String? = null, command: String? = null): String = call("session.new_window") {
    put("session_id", sessionId)
    putJsonObject("layout") { shellBlock(host, cwd, command) }
    put("idempotency_key", UUID.randomUUID().toString())
}.arr("block_ids").firstString().orEmpty()

suspend fun HostHub.split(sessionId: String, blockId: String, horizontal: Boolean, before: Boolean = false, cwd: String? = null): String = call("session.new_split") {
    put("session_id", sessionId)
    put("anchor_id", blockId)
    put("direction", if (horizontal) "horizontal" else "vertical")
    put("side", if (before) "before" else "after")
    putJsonObject("layout") { shellBlock(host, cwd, null) }
    put("focus", true)
}.arr("block_ids").firstString().orEmpty()

suspend fun HostHub.newFloating(sessionId: String, tabId: String): String = call("session.new_layer") {
    put("session_id", sessionId)
    put("window_id", tabId)
    putJsonArray("bounds") { listOf(0.15, 0.15, 0.7, 0.7).forEach { add(it) } }
    putJsonObject("layout") { shellBlock(host, null, null) }
    put("focus", true)
}.arr("block_ids").firstString().orEmpty()

/** Opens a client-selected item beside the originating pane. */
suspend fun HostHub.openItem(sid: String, pane: Pane, path: String, file: Boolean): String {
    check(state.value.canOpenItems(pane)) { "This server can’t open a viewer for that pane." }
    // The browser accepts a working directory at creation. Only the viewer accepts open_items.
    if (!file) return call("session.new_split") {
        put("session_id", sid)
        put("anchor_id", pane.blockId)
        put("direction", "horizontal")
        put("side", "after")
        put("focus", true)
        putJsonObject("layout") {
            putJsonObject("block") {
                put("flavor", BROWSER_FLAVOR)
                putJsonObject("options") { put("working_dir", path) }
            }
        }
    }.arr("block_ids").firstString() ?: error("The server didn’t open this folder.")
    return call("session.open_items", 30_000) {
        put("session_id", sid)
        put("opener", pane.blockId)
        put("idempotency_key", UUID.randomUUID().toString())
        put("with", VIEWER_FLAVOR)
        putJsonArray("items") {
            addJsonObject {
                put("kind", "file")
                put("path", path)
            }
        }
    }.str("block_id") ?: error("The server didn’t open this item.")
}

/** Revision 33 replaced the boolean with a lifetime in seconds. */
private fun JsonObjectBuilder.undoable(hub: HostHub) {
    if (hub.apiRevision >= 33) put("undoable_for_secs", 60)
    else put("undoable", true)
}

suspend fun HostHub.closePane(sessionId: String, blockId: String) = call("block.close") {
    put("session_id", sessionId)
    put("block_id", blockId)
    undoable(this@closePane)
}

suspend fun HostHub.closeTab(sessionId: String, tabId: String) = call("session.close_window") {
    put("session_id", sessionId)
    put("window_id", tabId)
    undoable(this@closeTab)
}

suspend fun HostHub.closeSession(sessionId: String) = call("session.destroy") {
    put("session_id", sessionId)
    undoable(this@closeSession)
}

/** Where something came back to. Either ID may be missing, as in a session without tabs. */
data class Reopened(val sessionId: String?, val blockId: String?)

suspend fun HostHub.undoClose(): Reopened =
    call("client.undo_close").let { Reopened(it.str("session_id"), it.str("block_id")) }.also { r -> r.sessionId?.let { forgetAttachment(it) } }

/** Another server that this one's list names, for a person to add here. */
data class ListedHost(val label: String, val endpoints: List<String>, val hostId: String?)

suspend fun HostHub.listedHosts(): List<ListedHost> = call("hosts.list").arr("hosts").objects().map { h ->
    ListedHost(h.str("label").orEmpty(), h.arr("endpoints").mapNotNull { (it as? JsonPrimitive)?.content }, h.str("host_id"))
}

suspend fun HostHub.setLabel(kind: LabelKind, sessionId: String, id: String, label: String) = when (kind) {
    LabelKind.Session -> call("session.set_label") { put("session_id", sessionId); put("label", label) }
    LabelKind.Tab -> call("session.set_window_label") { put("session_id", sessionId); put("window_id", id); put("label", label) }
    LabelKind.Pane -> call("session.set_block_label") { put("session_id", sessionId); put("block_id", id); put("label", label) }
}

suspend fun HostHub.zoom(sessionId: String, blockId: String, on: Boolean) =
    call("session.zoom_block") { put("session_id", sessionId); put("block_id", blockId); put("zoom", on) }

suspend fun HostHub.swap(sessionId: String, a: String, b: String) =
    call("session.swap_blocks") { put("session_id", sessionId); put("block_id", a); put("other_block_id", b) }

suspend fun HostHub.floatPane(sessionId: String, blockId: String) = call("session.float_block") {
    put("session_id", sessionId)
    put("block_id", blockId)
    putJsonArray("bounds") { listOf(0.15, 0.15, 0.7, 0.7).forEach { add(it) } }
}

suspend fun HostHub.moveBlock(sessionId: String, blockId: String, anchor: String, side: Side) = call("session.move_block") {
    put("session_id", sessionId)
    put("block_id", blockId)
    put("anchor_block_id", anchor)
    put("direction", if (side.horizontal) "horizontal" else "vertical")
    put("side", if (side.before) "before" else "after")
}

/** Moves a divider. Dragging sends many of these, so it doesn't wait for an answer. */
fun HostHub.resizePane(sessionId: String, r: Resize) = post("session.resize_pane") {
    put("session_id", sessionId)
    put("direction", if (r.horizontal) "horizontal" else "vertical")
    put("before_block_id", r.before)
    put("after_block_id", r.after)
    put("ratio", r.ratio)
}

fun HostHub.resizeLayer(sessionId: String, layerId: String, b: Rect4) = post("session.resize_layer") {
    put("session_id", sessionId)
    put("layer_id", layerId)
    // The server refuses what sticks out by a hair, as the sum of two rounded numbers can.
    fun even(v: Float) = kotlin.math.round(v.coerceIn(0f, 1f) * 1e5) / 1e5
    val x = even(b.x)
    val y = even(b.y)
    putJsonArray("bounds") { listOf(x, y, minOf(even(b.w), 1 - x), minOf(even(b.h), 1 - y)).forEach { add(it) } }
}

suspend fun HostHub.minimize(sessionId: String, layerId: String, on: Boolean) = call("session.set_layer_state") {
    put("session_id", sessionId)
    put("layer_id", layerId)
    put("state", if (on) "minimized" else "normal")
    if (!on) put("focus", true)
}

/**
 * Gives a pane a tab of its own. A tab can only start with a new block, so one stands in until the pane
 * is there.
 */
suspend fun HostHub.breakOut(sessionId: String, blockId: String) {
    val stand = call("session.new_window") {
        put("session_id", sessionId)
        putJsonObject("layout") { putJsonObject("block") { put("flavor", SHELL_FLAVOR) } }
    }.arr("block_ids").firstString() ?: throw RexException("internal", "The server didn’t create a tab.")
    try {
        moveBlock(sessionId, blockId, stand, Side.Left)
    } finally {
        call("block.close") {
            put("session_id", sessionId)
            put("block_id", stand)
        }
    }
    focusBlock(sessionId, blockId)
}

data class DirEntry(val name: String, val file: Boolean, val symlink: Boolean = false)
class Listing(val path: String, val home: String, val status: String, val entries: List<DirEntry>, val truncated: Boolean)

/** Folders, and optionally files, as a program in the terminal sees them. */
suspend fun HostHub.listDir(sessionId: String, blockId: String, path: String, files: Boolean, prefix: String = ""): Listing {
    val r = terminal(sessionId, blockId, "list_dir") {
        put("path", path)
        put("files", files)
        if (prefix.isNotEmpty()) put("prefix", prefix)
        put("limit", 600)
    }
    return Listing(r.str("path").orEmpty(), r.str("home").orEmpty(), r.str("status").orEmpty(), r.arr("entries").objects().mapNotNull {
        val name = it.str("name") ?: return@mapNotNull null
        if (name.isEmpty() || name == "." || name == ".." || '/' in name) null else DirEntry(name, it.bool("file"), it.bool("symlink"))
    }, r.bool("truncated"))
}

suspend fun HostHub.moveSession(sessionId: String, before: String?) =
    call("session.move") { put("session_id", sessionId); if (before != null) put("before_session_id", before) }

suspend fun HostHub.moveTab(sessionId: String, tabId: String, before: String?) =
    call("session.move_window") { put("session_id", sessionId); put("window_id", tabId); if (before != null) put("before_window_id", before) }

suspend fun HostHub.transferTab(sessionId: String, tabId: String, to: String) =
    call("session.transfer_window") { put("session_id", sessionId); put("window_id", tabId); put("to_session_id", to) }

data class PeerClient(val id: String, val name: String, val kind: String?, val platform: String?, val app: String?)

suspend fun HostHub.clients(): List<PeerClient> = call("client.list").arr("clients").objects().mapNotNull { c ->
    val info = c.obj("info") ?: c
    val id = c.str("client_id") ?: return@mapNotNull null
    PeerClient(id, info.str("label") ?: info.str("name") ?: "Client", info.str("kind"), info.str("platform"), info.str("name"))
}

/** Asks another app, such as Rex on the Mac, to show a pane. */
suspend fun HostHub.handoff(clientId: String, sessionId: String, blockId: String, action: String, args: JsonObject?) = call("client.perform") {
    put("client_id", clientId)
    put("action", action)
    if (args != null) put("args", args)
    put("session_id", sessionId)
    put("block_id", blockId)
}

enum class LabelKind { Session, Tab, Pane }

private fun JsonArray.firstString(): String? = (firstOrNull() as? JsonPrimitive)?.content
