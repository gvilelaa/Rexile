package dev.rexile.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

const val TERMINAL = "com.superlogical.terminal"
const val BROWSER_FLAVOR = "com.superlogical.fs.browser"
const val VIEWER_FLAVOR = "com.superlogical.viewer.file"
const val SHELL_FLAVOR = "com.superlogical.terminal.shell"
const val TUNNEL_DIAL = "com.superlogical.tunnel.dial"

/** A fraction of the window: x, y, width, height. */
data class Rect4(val x: Float, val y: Float, val w: Float, val h: Float) {
    /** Where this part of [from] goes when all of that becomes [to]. */
    fun along(from: Rect4, to: Rect4): Rect4 {
        if (from == to || from.w <= 0f || from.h <= 0f) return this
        val kx = to.w / from.w
        val ky = to.h / from.h
        return Rect4(to.x + (x - from.x) * kx, to.y + (y - from.y) * ky, w * kx, h * ky)
    }

    companion object {
        val Full = Rect4(0f, 0f, 1f, 1f)
        fun of(a: JsonArray): Rect4 =
            if (a.size < 4) Full
            else Rect4(a[0].double().toFloat(), a[1].double().toFloat(), a[2].double().toFloat(), a[3].double().toFloat())
    }
}

data class Pane(
    val blockId: String,
    val label: String,
    val creator: String,
    val owner: String?,
    val rect: Rect4,
    val layerId: String,
    val floating: Boolean,
    val minimized: Boolean,
    val flavor: String? = null,
    val hostId: String? = null,
    val isTerminal: Boolean = creator == TERMINAL,
    val unavailable: String? = null,
    /** Its whole floating layer, which can have splits of its own. That's what moves and gets another size. */
    val bounds: Rect4 = rect,
) {
    val displayName: String? get() = when (flavor) {
        BROWSER_FLAVOR -> "Files"
        VIEWER_FLAVOR -> "Viewer"
        else -> if (creator == TERMINAL) null else plainText(label.ifBlank { creator.substringAfterLast('.') })
    }
}

data class Tab(
    val id: String,
    val label: String,
    val focusedBlock: String?,
    val zoomedBlock: String?,
    val panes: List<Pane>,
    /** How the panes that don't float share the space. */
    val layout: LayoutNode? = null,
) {
    /** The pane to open first: the focused one, else the first terminal. */
    val primary: Pane? get() = panes.firstOrNull { it.isTerminal && it.blockId == focusedBlock } ?: panes.firstOrNull { it.isTerminal } ?: panes.firstOrNull()
}

data class SessionView(
    val id: String,
    val label: String,
    val revision: Long,
    val activeTab: String?,
    val tabs: List<Tab>,
) {
    val currentTab get() = tabs.firstOrNull { it.id == activeTab } ?: tabs.firstOrNull()
}

fun parseSessionView(o: JsonObject): SessionView = SessionView(
    id = o.str("session_id").orEmpty(),
    label = o.str("label").orEmpty(),
    revision = o.long("revision") ?: 0,
    activeTab = o.str("active_window_id"),
    tabs = o.arr("windows").objects().map(::parseTab),
)

private fun parseTab(w: JsonObject): Tab {
    val panes = w.arr("layers").objects().flatMap { layer ->
        val bounds = Rect4.of(layer.arr("bounds"))
        val floating = layer.str("kind") != "tiled"
        val rects = HashMap<String, Rect4>()
        layer.obj("layout")?.let { collectRects(it, rects) }
        layer.arr("blocks").objects().map { b ->
            val id = b.str("block_id").orEmpty()
            Pane(
                blockId = id,
                label = b.str("label").orEmpty(),
                creator = b.str("creator_name").orEmpty(),
                owner = b.str("owner"),
                hostId = b.str("host_id"),
                flavor = b.str("flavor"),
                isTerminal = if ("ui" in b) b.arr("ui").any { it == kotlinx.serialization.json.JsonPrimitive("terminal") }
                    else b.str("creator_name") == TERMINAL,
                unavailable = b.obj("availability")?.let { a -> plainText(a.str("message") ?: a.str("reason") ?: "Block unavailable") },
                // A fraction of the window already, also in a floating layer.
                rect = rects[id] ?: bounds,
                bounds = bounds,
                layerId = layer.str("layer_id").orEmpty(),
                floating = floating,
                minimized = layer.str("state") == "minimized",
            )
        }
    }
    return Tab(
        id = w.str("window_id").orEmpty(),
        label = w.str("label").orEmpty(),
        focusedBlock = w.str("focused_block_id"),
        zoomedBlock = w.str("zoomed_block_id"),
        panes = panes,
        layout = w.arr("layers").objects().firstOrNull { it.str("kind") == "tiled" }?.obj("layout")?.let(::parseLayout),
    )
}

/** Leaves carry a block_id and a rect. Walks any nesting, so new split shapes still work. */
private fun collectRects(node: JsonObject, out: MutableMap<String, Rect4>) {
    val id = node.str("block_id")
    if (id != null) {
        out[id] = Rect4.of(node.arr("rect"))
        return
    }
    for (child in node.values) when (child) {
        is JsonObject -> collectRects(child, out)
        is JsonArray -> child.objects().forEach { collectRects(it, out) }
        else -> {}
    }
}

enum class ActivityState(val priority: Int) { Idle(0), Working(2), Done(1), Blocked(4), Error(3) }

data class ProgramStatus(
    val id: String,
    val state: ActivityState,
    val kind: String?,
    val app: String?,
    val title: String?,
    val message: String?,
    val progress: Int?,
    val updatedAt: Long,
    /** Read from the screen or title. This is not a server record and must never authorize remote input. */
    val inferred: Boolean = false,
)

internal val ProgramStatus.notable: Boolean
    get() = state == ActivityState.Done || state == ActivityState.Blocked || state == ActivityState.Error

internal fun ProgramStatus.needsAlertAfter(previous: ProgramStatus?): Boolean =
    !inferred && notable && this != previous && (previous == null || updatedAt >= previous.updatedAt)

/**
 * Claude Code goes on saying it works after its turn, for as long as a shell it left in the background runs, which may
 * be a server that never ends. Only its message tells. One that waits for its subagents has no such message.
 */
private val onlyShells = Regex("""\d+ shells? still running""")

private fun ProgramStatus.settled(): ProgramStatus =
    if (id.isEmpty() && state == ActivityState.Working && (app == "claude-code" || app == "claude") && message?.matches(onlyShells) == true) copy(state = ActivityState.Done, message = null) else this

fun parseProgramStatus(o: JsonObject): ProgramStatus = parseProgramStatus(o, null)

internal fun parseProgramStatus(o: JsonObject, recordId: String?): ProgramStatus = ProgramStatus(
    id = recordId ?: o.str("id").orEmpty(),
    state = when (o.str("state")) {
        "working" -> ActivityState.Working
        "done" -> ActivityState.Done
        "blocked" -> ActivityState.Blocked
        "error" -> ActivityState.Error
        else -> ActivityState.Idle
    },
    kind = o.str("kind"),
    app = o.str("effective_app") ?: o.str("app"),
    title = o.str("title")?.let(::plainText)?.ifEmpty { null },
    message = o.str("msg")?.let(::plainText)?.ifEmpty { null },
    progress = o.int("progress")?.takeIf { it in 0..100 },
    updatedAt = parseTime(o.str("updated_at")),
).settled()

/**
 * Text from a program, made safe to show outside its terminal: no control characters, and none of the invisible ones
 * that reorder or hide what's around them. Joiners stay, because emoji need them.
 */
fun plainText(s: String): String = buildString(s.length) {
    var i = 0
    while (i < s.length) {
        val c = s.codePointAt(i)
        i += Character.charCount(c)
        when {
            c == 0x09 || c == 0x0A || c == 0x0D -> append(' ')
            c < 0x20 || c in 0x7F..0x9F -> {}
            c == 0x061C || c == 0x200B || c == 0x200E || c == 0x200F || c in 0x202A..0x202E || c in 0x2060..0x206F || c == 0xFEFF || c in 0xE0000..0xE007F -> {}
            else -> appendCodePoint(c)
        }
    }
}.trim()

/**
 * Whether two titles differ only in the mark in front of them. Agents turn one while they work, about once a second,
 * and a mark that moves isn't worth drawing the list again for.
 */
fun sameTitle(a: String?, b: String?): Boolean {
    if (a == b) return true
    if (a == null || b == null) return false
    fun rest(s: String) = s.indexOfFirst { it.isLetterOrDigit() }.let { if (it < 0) s else s.substring(it) }
    return a.isNotEmpty() && b.isNotEmpty() && !a[0].isLetterOrDigit() && !b[0].isLetterOrDigit() && rest(a) == rest(b)
}

internal val actionRequired = Regex("""^\[\s*[!.]\s*]\s*Action Required\s*\|\s*""")

/** A title without the mark an agent puts in front, which turns while it works. */
fun withoutMark(title: String): String {
    if (title.startsWith('[')) return title.replaceFirst(actionRequired, "")
    var i = 0
    while (i < title.length) {
        val c = title.codePointAt(i)
        if (!Character.isWhitespace(c) && Character.getType(c).toByte().let { it != Character.OTHER_SYMBOL && it != Character.MATH_SYMBOL && it != Character.PRIVATE_USE } && c != '*'.code && c != '·'.code) break
        i += Character.charCount(c)
    }
    return title.substring(i)
}

/** What a program says with OSC 9;4, the older way to report progress. A null percentage means it's busy. */
data class ProgressReport(val state: ActivityState, val progress: Int?, val paused: Boolean = false)

fun parseProgress(o: JsonObject): ProgressReport? = when (o.str("state")) {
    null, "remove" -> null
    "error" -> ProgressReport(ActivityState.Error, o.int("progress"))
    "indeterminate" -> ProgressReport(ActivityState.Working, null)
    else -> ProgressReport(ActivityState.Working, o.int("progress")?.coerceIn(0, 100), paused = o.str("state") == "pause")
}

fun parseTime(s: String?): Long =
    s?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() } ?: 0L

data class ProcessInfo(val name: String, val path: String, val argv0: String?, val script: String?, val cwd: String?, val invokedPath: String? = null, val pid: Int? = null)

fun parseProcess(o: JsonObject) = ProcessInfo(
    name = o.str("name").orEmpty(),
    pid = o.int("pid"),
    path = o.str("path").orEmpty(),
    argv0 = o.str("argv0"),
    invokedPath = o.str("invoked_path"),
    script = o.str("script"),
    cwd = o.str("cwd"),
)

/** The processes that the one in front runs under, nearest first. The server leaves them out for the pane's own shell. */
internal fun JsonObject.parents(): List<Int> = arr("ancestors").objects().mapNotNull { it.int("pid") }

/** What the app knows about one block beyond the layout. */
data class BlockInfo(
    val title: String? = null,
    val process: ProcessInfo? = null,
    /** The IDs of the processes above [process], nearest first. */
    val parents: List<Int> = emptyList(),
    val pwd: String? = null,
    val home: String? = null,
    val statuses: Map<String, ProgramStatus> = emptyMap(),
    val ports: List<Int> = emptyList(),
    val exited: Boolean = false,
    /** True after something finished or asked for input while the block wasn't on screen. */
    val unread: Boolean = false,
    /** Progress that a program reported without a status. It stands in for one until a status arrives. */
    val report: ProgressReport? = null,
    /** Only for a foreground agent that hasn't reported any status. Kept separate from Rex's records. */
    val observed: ProgramStatus? = null,
) {
    /**
     * The status that matters most, so that a blocked agent is never hidden by a working one. What a program left running,
     * such as an agent's background shell, doesn't make it busy once it says itself that it's done or at rest.
     */
    val status: ProgramStatus? = statuses.values.fold<ProgramStatus, ProgramStatus?>(null) { best, next ->
        when {
            next.state == ActivityState.Idle -> best
            next.state == ActivityState.Working && statuses[""].let { it != null && it.state != ActivityState.Working } -> best
            best == null || next.state.priority > best.state.priority -> next
            next.state == best.state && next.updatedAt > best.updatedAt -> next
            else -> best
        }
    } ?: when {
        exited -> null
        openCodeAtRest -> observed?.takeIf { it.state == ActivityState.Done || it.state == ActivityState.Error }
        statuses.isNotEmpty() -> null
        observed?.state == ActivityState.Blocked && report?.state != ActivityState.Error -> observed
        report != null -> ProgramStatus("", report.state, null, null, null, null, report.progress, 0)
        else -> observed
    }

    /**
     * Whether something here is getting on with its work. A question isn't, and neither is progress that the program
     * paused, although that still shows as working.
     */
    val working: Boolean get() = !exited && status?.state == ActivityState.Working && !(statuses.isEmpty() && report?.paused == true)

    /** What the program itself says. Its helpers, such as an agent's subagents, report under IDs of their own and never alert. */
    val main: ProgramStatus? get() = if (status?.inferred == true) status else statuses[""] ?: status

    /** What runs here. Finding it takes some matching, and most changes elsewhere leave this block as it was. */
    val program: Program by lazy(LazyThreadSafetyMode.PUBLICATION) { Programs.match(this) }

    val cwd: String? get() = (process?.cwd ?: pwd)?.let { shortenHome(it, home) }

    /** Interpreters can keep the same name and PID while the program they run changes. */
    internal fun sameProgram(next: ProcessInfo?) = process?.copy(cwd = null) == next?.copy(cwd = null)
    internal fun withProcess(next: ProcessInfo?, above: List<Int> = emptyList()): BlockInfo = if (sameProgram(next)) copy(process = next, parents = above)
        else copy(process = next, parents = above, observed = null, report = report.takeUnless { endedBy(next, above) }, unread = unread && observed == null)

    /**
     * Whether the report ends when [next] comes to the front. The server doesn't say whose a report is, and it tells of a
     * new program about 100 ms after it starts, which can be after its first report. So a report stays when another
     * program starts, and goes once control is back with a process above. Without that ancestry, any other process ends it.
     */
    private fun endedBy(next: ProcessInfo?, above: List<Int>): Boolean = when {
        next == null -> true
        process == null -> false
        parents.isEmpty() && above.isEmpty() -> next.pid == null || next.pid != process.pid
        else -> next.pid in parents
    }
}

private val homePrefix = Regex("^(/home/|/Users/)[^/]+")

fun shortenHome(path: String, home: String?): String = when {
    home.isNullOrEmpty() -> path.replace(homePrefix, "~")
    path == home -> "~"
    path.startsWith("$home/") -> "~" + path.removePrefix(home)
    else -> path
}

/** Offer each TCP listener once, even if the process binds both IPv4 and IPv6. */
internal fun JsonObject.listeningPorts(): List<Int> = arr("ports").objects().mapNotNull { socket ->
    if (socket.str("protocol") != "tcp") null else socket.int("port")?.takeIf { it in 1..65535 }
}.distinct().sorted()
