package dev.rexile.core

/** One line of an agent's menu. [current] is what the program marks as in use, which needn't be the highlighted one. */
data class AgentOption(val label: String, val detail: String? = null, val current: Boolean = false)

/**
 * The menu where an agent changes its model or how hard it thinks, as its screen shows it. Only the [options] in view are
 * known, and [above] and [below] say whether there are more. [at] is the highlighted one. [effort] is for programs that
 * have both on one page, and the left and right arrows change it if it [adjusts].
 */
data class AgentMenu(
    val step: Step, val title: String, val note: String?, val options: List<AgentOption>, val at: Int,
    val above: Boolean, val below: Boolean, val effort: String?, val adjusts: Boolean, val accept: Accept,
) {
    enum class Step { Model, Effort }

    /** What takes the highlighted option, going by the program's own hint. It never makes it the default for new sessions. */
    enum class Accept(val key: KeyInput) {
        /** Leads on to another menu. */
        Next(KeyInput("enter")),

        /** Another key would save it as the default, so this one has to be sent as it is. */
        Session(KeyInput.text("s")),

        /** It's the default already. */
        Keep(KeyInput("enter")),
    }

    val highlighted get() = options[at]

    /** Whether [other] is this same menu with the same line highlighted. A resize can change how many lines fit. */
    fun same(other: AgentMenu?) = other != null && other.step == step && other.title == title && other.effort == effort && other.accept == accept &&
        other.highlighted.label == highlighted.label && other.highlighted.current == highlighted.current

    companion object {
        /** Programs whose menus were tried. Others look alike and do something else with the same keys. */
        val programs = setOf("claude", "codex")

        private val numbered = Regex("""^\s*([❯›]\s*)?(\d{1,2})\. (\S.*)$""")
        private val unnumbered = Regex("""^[› ] {5}(\S.*)$""")
        private val gap = Regex(" {2,}")
        private val more = Regex("""^[↑↓](?: \d+ more)?$""")
        private val level = Regex("""^[○◐●◉◈] (\S+) effort\b""")
        private val rule = Regex("""[─━▔]{5,}""")
        private const val CURRENT = "(current)"

        /** The menu that fills the end of [rows], or null unless every part of it is where [logo] puts it. */
        fun read(logo: String?, rows: List<String>): AgentMenu? {
            val claude = logo == "claude"
            if (!claude && logo != "codex") return null
            val lines = rows.dropLastWhile { it.isBlank() }
            val top = lines.indexOfLast { l -> l.trim().let { if (claude) it == "Select model" else it == "Select Model and Effort" || it.startsWith("Select Reasoning Level for") || it == "Advanced Reasoning" } }
            if (top < 0 || lines.drop(top).any(rule::containsMatchIn)) return null
            val body = lines.drop(top)
            val first = body.indexOfFirst { numbered.matches(it) || more.matches(it.trim()) }
            if (first < 1) return null
            val head = body.take(first).map { it.trim() }.filter { it.isNotEmpty() }
            val warning = head.indexOfFirst { it.startsWith("⚠") }
            val end = body.drop(first).indexOfFirst { it.isBlank() || it.trim().startsWith("↓") }.let { if (it < 0) return null else first + it }
            val above = body[first].trim().startsWith("↑")
            val below = body[end].trim().startsWith("↓")
            val list = body.subList(if (above) first + 1 else first, end)
            // What's under the list, in paragraphs. The last one says what the keys do, and without it nothing is certain.
            val rest = body.drop(if (below) end + 1 else end).joinToString("\n") { it.trim() }.split(Regex("\n{2,}")).map { it.replace('\n', ' ').trim() }.filter { it.isNotEmpty() }
            val hint = rest.lastOrNull() ?: return null
            // Keys can be bound to others, and then the hint names those.
            val keys = hint.split(" · ")
            val accept = when {
                claude -> Accept.Session.takeIf { "s to use this session only" in keys && keys.last() == "esc to cancel" }
                keys.last() != "esc back" -> null
                "s session" in keys -> Accept.Session
                keys.first() == "enter session" -> Accept.Keep
                keys.first() == "enter select" -> Accept.Next
                else -> null
            } ?: return null
            // Claude Code has the effort there, and more about the highlighted model if the list has no room for it.
            if (rest.size > if (claude) 3 else 1) return null
            val effort = rest.dropLast(1).firstOrNull { level.containsMatchIn(it) }
            // Its check mark has a column of its own, next to the first line of a name that can go on below.
            val used = list.map { claude && '✔' in it }
            val (options, at) = options(if (claude) list.map { it.replace('✔', ' ').trimEnd() } else list, used, claude, above, rows.maxOf { it.length }) ?: return null
            return AgentMenu(
                if (claude || head.first() == "Select Model and Effort") Step.Model else Step.Effort,
                (if (claude) head.take(1) else if (warning < 0) head else head.take(warning)).joinToString(" "),
                if (warning < 0) null else head.drop(warning).joinToString(" ").removePrefix("⚠").trim(),
                options, at, above, below, effort?.let { level.find(it)!!.groupValues[1] }, effort != null && "←/→ to adjust" in effort, accept,
            )
        }

        private fun options(list: List<String>, used: List<Boolean>, claude: Boolean, above: Boolean, wide: Int): Pair<List<AgentOption>, Int>? {
            class Row(val number: Int?, val marked: Boolean, val used: Boolean) { val label = StringBuilder(); val detail = StringBuilder() }
            val starts = list.map { numbered.matchEntire(it) }
            // The descriptions line up, in a column that starts where the first one does.
            val column = starts.filterNotNull().mapNotNull { m -> m.groups[3]!!.let { g -> gap.find(g.value)?.let { g.range.first + it.range.last + 1 } } }.minOrNull()
            val out = ArrayList<Row>()
            fun StringBuilder.add(s: String) { if (s.isNotBlank()) { if (isNotEmpty()) append(' '); append(s.trim()) } }
            for ((i, line) in list.withIndex()) {
                val m = starts[i]
                // Codex stops numbering after 9, and sets those lines one column further in.
                val plain = if (m == null && !claude && (if (out.isEmpty()) above else out.last().number.let { it == null || it == 9 })) unnumbered.matchEntire(line) else null
                val text = (m?.groups?.get(3) ?: plain?.groups?.get(1))?.range?.first
                if (text != null) {
                    val number = m?.groupValues?.get(2)?.toInt()
                    if (number != null && out.isNotEmpty() && out.last().number != number - 1) return null
                    out += Row(number, line.trimStart().first() in "❯›", used[i])
                } else if (out.isEmpty()) return null
                val from = text ?: 0
                val split = column?.coerceIn(from, maxOf(from, line.length)) ?: line.length
                // A word that crosses the column means that this isn't a table after all.
                if (split in 1 until line.length && line[split - 1] != ' ') return null
                out.last().label.add(line.substring(from, split))
                out.last().detail.add(line.substring(split))
            }
            // Descriptions break inside words where there's hardly any room for them.
            val described = column != null && wide - column >= 12
            val options = out.map { r ->
                val label = plainText(r.label.toString()).trim()
                val current = r.used || !claude && label.endsWith(CURRENT)
                AgentOption((if (claude) label else label.removeSuffix(CURRENT)).trim(), plainText(r.detail.toString()).trim().takeIf { described && it.isNotEmpty() }, current)
            }
            if (options.any { it.label.isEmpty() } || options.distinctBy { it.label }.size != options.size || out.count { it.marked } != 1 || options.count { it.current } > 1) return null
            return options to out.indexOfFirst { it.marked }
        }

        private val saidClaude = Regex("""Model set to (.+?) for this session only""")
        private val saidCodex = Regex("""Model changed to (\S+ \S+)(?: for this session only)?""")
        private val pill = Regex("""[○◐●◉◈] (\S+) · /effort""")

        /** What [logo] says it changed to, each time that [rows] show it. */
        fun confirmations(logo: String?, rows: List<String>): List<String> {
            val text = rows.joinToString(" ") { it.trim() }.replace(gap, " ").replace(Regex("""(?<=\w)- (?=\w)"""), "-")
            return (if (logo == "claude") saidClaude else saidCodex).findAll(text).map { plainText(it.groupValues[1]) }.toList()
        }

        /** The effort that Claude Code shows over its prompt for a while after it changed. */
        fun effortNow(logo: String?, rows: List<String>): String? =
            if (logo != "claude") null else rows.dropLastWhile { it.isBlank() }.takeLast(10).firstNotNullOfOrNull { pill.find(it)?.groupValues?.get(1) }
    }
}

/** A terminal's rows with what's needed to tell a hint in a prompt from something that was typed: whether it's faint. */
internal class PromptRows(vt: String) {
    val text: List<String>
    private val faint: List<BooleanArray>

    init {
        val rows = ArrayList<String>()
        val marks = ArrayList<BooleanArray>()
        var dim = false
        for (line in vt.split('\n')) {
            val out = StringBuilder()
            val on = ArrayList<Boolean>()
            fun put(c: Char, times: Int = 1) = repeat(times) { out.append(c); on += dim }
            var i = 0
            while (i < line.length) {
                val m = if (line[i] == '\u001b') sequence.matchAt(line, i) else null
                if (m == null) {
                    // Codex lets dots of light, which are braille, drift over an empty prompt.
                    if (line[i] >= ' ') put(if (line[i] == '\u00a0' || line[i] in '\u2800'..'\u28ff') ' ' else line[i])
                    i++
                    continue
                }
                i = m.range.last + 1
                val args = m.groupValues[1]
                when (m.groupValues[2]) {
                    "C" -> put(' ', (args.toIntOrNull() ?: 1).coerceAtMost(1_000))
                    "m" -> dim = styled(dim, args)
                }
            }
            val s = out.trimEnd().toString()
            rows += s
            marks += on.take(s.length).toBooleanArray()
        }
        text = rows
        faint = marks
    }

    /** What an agent's prompt has in it, or null if there's none to type at, or something else has the keys. */
    fun prompt(logo: String?): Prompt? {
        val codex = logo == "codex"
        if (!codex && logo != "claude") return null
        // Codex puts its prompt between two rules, or on a tint if it knows the terminal's background.
        fun edge(l: String) = rule(l) || codex && l.isBlank()
        val at = text.indices.lastOrNull { i -> i > 0 && text[i].startsWith(if (codex) '›' else '❯') && edge(text[i - 1]) } ?: return null
        val close = (at + 1 until text.size).firstOrNull { edge(text[it]) } ?: return null
        val under = text.drop(close + 1)
        if (busy.containsMatchIn((text.subList((at - 8).coerceAtLeast(0), at) + under).joinToString("\n"))) return Prompt.Busy
        // Browsing the transcript or searching it leaves the prompt in view, and Escape is the way out of both.
        if (under.any { escape.containsMatchIn(it) }) return null
        // A question marks its first answer the same way.
        if (Question.read(text.joinToString("\n")) != null) return null
        val typed = text[at].drop(1).trim()
        // An empty prompt has a hint in it, in faint letters. Codex always has one, so nothing at all is a line of a longer draft.
        val hint = typed.isNotEmpty() && text[at].indices.all { it == 0 || text[at][it] == ' ' || faint[at][it] }
        return if (hint || typed.isEmpty() && !codex && close == at + 1) Prompt.Empty else Prompt.Draft
    }

    sealed interface Prompt {
        data object Empty : Prompt
        data object Busy : Prompt

        data object Draft : Prompt
    }

    /** Whether Codex offers to run [command], which is typed in its prompt. */
    fun offers(command: String): Boolean {
        fun edge(l: String) = l.isBlank() || rule(l)
        val at = text.indices.lastOrNull { i -> i > 0 && text[i] == "› $command" && edge(text[i - 1]) && text.getOrNull(i + 1)?.let(::edge) == true } ?: return false
        return text.subList((at - 12).coerceAtLeast(0), at).any { it.startsWith("› $command  ") }
    }

    private companion object {
        val sequence = Regex("\u001b(?:\\[([0-?]*)[ -/]*([@-~])|[\\]P_^X][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|[ -/]+[0-~]|[0-~])")
        val busy = Regex("""(?i)\besc to inter""")
        val escape = Regex("""(?i)\besc\b""")
        fun rule(l: String) = l.length >= 10 && l.count { it == '─' || it == '━' } > l.length / 2

        fun styled(dim: Boolean, args: String): Boolean {
            var on = dim
            val codes = args.split(';')
            var i = 0
            while (i < codes.size) {
                when (codes[i]) {
                    "", "0", "22" -> on = false
                    "2" -> on = true
                    // The numbers after these are a color.
                    "38", "48", "58" -> i += if (codes.getOrNull(i + 1) == "5") 2 else 4
                }
                i++
            }
            return on
        }
    }
}
