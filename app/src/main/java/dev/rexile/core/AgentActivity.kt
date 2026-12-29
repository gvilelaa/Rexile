package dev.rexile.core

/** Only a known agent in the foreground can supply hints. Any Rex record, even idle, wins. */
internal val BlockInfo.canObserveAgent: Boolean
    get() = process != null && !exited && statuses.isEmpty() && program.agent

/** OpenCode reports idle on success, interruption and error. Keep the record and check its turn footer. */
internal val BlockInfo.openCodeAtRest: Boolean
    get() = !exited && statuses.size == 1 && statuses[""]?.let { it.app == "opencode" && it.state == ActivityState.Idle } == true

internal fun BlockInfo.fromScreen(screen: String): ProgramStatus? {
    val text = AgentActivity.screen(program.logo, screen)
    val mark = AgentActivity.title(program.logo, title, observed?.state)
    // A new turn can start while the old reply is still above the editor.
    return when {
        text?.state == ActivityState.Blocked -> text
        mark?.state == ActivityState.Blocked || mark?.state == ActivityState.Working -> mark
        else -> text ?: mark
    }
}

/** A title animation or another repaint of the same prompt is not a new turn. */
internal fun BlockInfo.observe(next: ProgramStatus?): BlockInfo {
    if (!canObserveAgent && !openCodeAtRest) return this
    val current = if (observed != null && next?.state == observed.state) {
        // A title often arrives just before the question. Give both the same timestamp,
        // so a delayed notification can show the text without alerting a second time.
        if (observed.message != null && next.message == null) return this
        next.copy(updatedAt = observed.updatedAt)
    } else next
    return if (observed == current) this else copy(observed = current)
}

internal fun ProgramStatus.sameObservation(previous: ProgramStatus): Boolean =
    inferred && previous.inferred && state == previous.state && updatedAt == previous.updatedAt

/**
 * Signals from agents that don't publish OSC 7501. Only use recognizable UI elements at the
 * end of the live screen. Never infer work from output volume or completion from a timeout.
 */
internal object AgentActivity {
    private val spinner = Regex("""^[⠁-⣿]\s""")
    private val stop = Regex("""(?i)(?:esc(?:ape)?|ctrl\+c|\^C) (?:again )?(?:to )?(?:interrupt|cancel|stop|inter…|canc…)""")
    private val stopBar = Regex("""(?i)^(?:[■⬝□▪· ]+)?(?:esc|ctrl\+c|\^C) (?:again )?(?:to )?(?:interrupt|stop)\b""")
    private val busy = Regex("""(?i)^(?:[─━]+\s*)?(?:[⠁-⣿•●✽✳✶✻✢·✦*]\s+)(?:working|thinking|generating|reconnecting|running|planning|processing|searching)\b""")
    private val elapsed = Regex("""^(?:▸ )?Worked for \d+[hms]\b|^[✻✽✳✶✢·*] .+ for \d+[hms]\b""")
    private val permission = Regex("""(?i)\b(allow|approv(?:e|al)|permission|proceed|run the following|make (?:these|this) edits?)\b""")
    private val confirm = Regex("""(?i)(?:\[(?:y/n|n/y)]|\((?:y/n|n/y)\)|\(Y\)es/\(N\)o|\[y]es/\[n]o)(?:\s*\[(?:Yes|No|y|n)])?\s*[:?]?$""")
    private val permissionKeys = Regex("""(?i)^[┃│›>\s]*(?:allow once\b.+\b(?:reject|deny)\b|(?:y|a)\s+(?:allow|approve|run)\b.+\b(?:n|d)\s+(?:deny|reject|skip)\b|\[o]nce\b.+\[d]eny\b)""")
    private val error = Regex("""(?i)^(?:[✗✖×]\s+)?(?:api error|request failed|authentication failed|error:|rate limit exceeded)""")
    private val rule = Regex("""^[─━═]{5,}$""")
    private val openCodeFooter = Regex("""^(Build|Plan) · .+ · \d+(?:\.\d+)?(?:ms|s|m|h)(?: · .+)?$""")
    private val menuItem = Regex("""^[┃│\s]*[❯›▶►➤>●◉]?\s*[1-9][.)]\s+""")

    private fun status(state: ActivityState, kind: String? = null, message: String? = null) =
        ProgramStatus("", state, kind, null, null, message, null, System.currentTimeMillis(), inferred = true)

    fun openCodeResult(screen: String): ProgramStatus? {
        val lines = screen.trimEnd().lines().takeLast(32).map(String::trim)
        val footer = lines.indexOfLast { openCodeFooter.matches(it) }
        if (footer < 1 || "interrupted" in lines[footer]) return null
        // A previous footer can still be above a new question. Only accept the one right
        // above the empty editor, never a prompt, a tool result or a partially drawn turn.
        val next = lines.drop(footer + 1).filter(String::isNotEmpty)
        if (next.take(3) != listOf("┃", "┃", "┃") || next.any {
            stop.containsMatchIn(it) || permission.containsMatchIn(it) || confirm.containsMatchIn(it) ||
                permissionKeys.containsMatchIn(it) || menuItem.containsMatchIn(it) || it.endsWith('?')
        }) return null
        var end = footer - 1
        while (end >= 0 && lines[end].isEmpty()) end--
        if (end < 0) return null
        var start = end
        while (start > 0 && lines[start - 1].isNotEmpty() && !openCodeFooter.matches(lines[start - 1])) start--
        val last = lines.subList(start, end + 1)
        if (last.any { it.startsWith('┃') || it.startsWith('│') || it.startsWith("$ ") }) return null
        val words = plainText(last.joinToString(" ")).take(600)
        return when {
            words.startsWith("Error: ") -> status(ActivityState.Error, message = words)
            lines[footer].endsWith(" ttft") && words.isNotBlank() -> status(ActivityState.Done, message = words)
            else -> null
        }
    }

    /** A ready glyph is also the initial state. Only a transition from work can mean completion. */
    fun title(logo: String?, text: String?, previous: ActivityState? = null): ProgramStatus? {
        if (text.isNullOrEmpty()) return null
        return when {
            logo == "codex" && actionRequired.containsMatchIn(text) -> status(ActivityState.Blocked)
            logo == "gemini" || logo == "qwen" -> when (text.first()) {
                '✋' -> status(ActivityState.Blocked)
                '✦' -> status(ActivityState.Working)
                '◇' -> if (previous == ActivityState.Working || previous == ActivityState.Done) status(ActivityState.Done) else null
                else -> null
            }
            spinner.containsMatchIn(text) -> status(ActivityState.Working)
            else -> null
        }
    }

    fun screen(logo: String?, screen: String): ProgramStatus? {
        val text = screen.takeLast(12_000).trimEnd()
        if (text.isEmpty()) return null
        if (logo == "opencode") openCodeResult(text)?.let { return it }
        val tail = text.lines().filter { it.isNotBlank() }.takeLast(12).map { it.trim() }
        if (tail.isEmpty()) return null
        // A numbered menu, including command approvals and the user's own choices.
        val question = Question.read(text)
        if (question != null) {
            val ask = question.ask
            val kind = if (permission.containsMatchIn(ask)) "permission" else "question"
            return status(ActivityState.Blocked, kind, ask.takeIf { it.endsWith('?') }?.take(240))
        }
        // Horizontal menus and line-oriented prompts don't have one numbered option per line.
        val editor = tail.indexOfLast { it.startsWith('›') || it.startsWith('❯') || it == ">" }
        val hasEditor = editor > 0 && rule.matches(tail[editor - 1])
        val transcript = if (hasEditor) tail.take(editor - 1) else tail
        val latestInput = transcript.indexOfLast { it.startsWith("› ") || it.startsWith("❯ ") || it.startsWith("> ") }
        val body = transcript.drop(latestInput + 1)
        val last = body.lastOrNull() ?: return null
        // A prompt can stay in the transcript after it was answered. A newer spinner, error
        // or reply wins. "Esc to cancel" alone can also dismiss a picker.
        for ((i, line) in body.takeLast(6).asReversed().withIndex()) {
            if (stopBar.containsMatchIn(line) || busy.containsMatchIn(line) &&
                (line.startsWith("──") || line.startsWith("━━") || stop.containsMatchIn(line)) ||
                line.first() in '⠁'..'⣿' && stop.containsMatchIn(line)) return status(ActivityState.Working)
            if (line.first() in "•●✦■" || elapsed.containsMatchIn(line) || error.containsMatchIn(line)) break
            if (line.equals("Permission required", true) || line.equals("Waiting for approval", true) ||
                permissionKeys.containsMatchIn(line) || i == 0 && confirm.containsMatchIn(line) &&
                ('?' in line || permission.containsMatchIn(line))) return status(ActivityState.Blocked, "permission")
        }

        if (logo == "codex") {
            if (body.takeLast(3).any { it.startsWith("■ Conversation interrupted") }) return null
            if (body.takeLast(3).any { it.startsWith("■ ") }) {
                lastFailure(text, logo)?.let { return status(ActivityState.Error, message = it) }
            }
        }
        if (error.containsMatchIn(last) || logo == "pi" && body.takeLast(7).any { it.startsWith("Error: ") }) return status(ActivityState.Error)
        val geminiEditor = (logo == "gemini" || logo == "qwen") && tail.takeLast(6).any { it.startsWith("│ >") || it.startsWith("│  >") }
        val timed = elapsed.containsMatchIn(last)
        if (timed || hasEditor || geminiEditor) {
            val reply = lastReply(text, logo)
            if (timed || reply != null) return status(ActivityState.Done, message = reply)
        }
        return null
    }
}
