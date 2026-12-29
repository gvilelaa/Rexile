package dev.rexile.core

/**
 * One answer to a question on a program's screen. [key] is the letter that the program shows for it, or null when it
 * only has its [number]. [detail] is what the program says about it. With [writes] it leads to a line to type on.
 */
data class Choice(val number: Int, val label: String, val detail: String? = null, val key: String? = null, val selected: Boolean = false) {
    val writes get() = open.containsMatchIn(label)

    /** Whether it turns the program down, which is safe to offer whatever it's about. */
    val declines get() = no.containsMatchIn(label)

    private companion object {
        val no = Regex("(?i)^(no(?=$|[,.;])|(cancel|reject|deny|decline|abort)\\b|don.t (allow|run|proceed|do)\\b)")
        val open = Regex("""(?i)\b(type (something|your)|tell \w+|chat about|other|provide feedback|what to (do|change))\b""")
    }
}

/**
 * What a program asks, read from its screen: the question itself, what it's [about], such as the command it wants to
 * run, and the answers as the program words them.
 */
data class Question(val ask: String, val about: List<String>, val choices: List<Choice>) {
    /** Only a fixed heading can be set aside. A target, a rationale or part of the command must stay visible. */
    val hasCommandHeading: Boolean
        get() = about.size > 1 && when (about.first()) {
            "Bash command", "Shell command", "PowerShell command" -> true
            else -> false
        }

    /** Whether it's still the one that someone read. The mark on an answer may have moved in the meantime. */
    fun same(other: Question?) = other != null && other.ask == ask && other.about == about &&
        other.choices.size == choices.size && choices.indices.all { i ->
            val there = other.choices[i]
            choices[i].copy(selected = there.selected) == there
        }

    companion object {
        private const val MARKS = "❯›▶►➤>●◉"
        private val option = Regex("""^(\s*)([$MARKS]\s*)?([1-9])[.)]\s+(\S.*)$""")
        private val shortcut = Regex("""\s*\((esc|[a-z])\)$""", RegexOption.IGNORE_CASE)
        /** Another way to give the same answer. Its number is enough. */
        private val also = Regex("""\s*\((shift\+tab|tab|enter|ctrl\+\w)\)$""")
        private val checkbox = Regex("""^(\[[ xX✓✔]?]|[☐☑☒◻◼])\s*""")
        private val visible = Regex("""[^\p{C}\p{M}\p{Z}\u2800]""")
        private val newer = Regex("""^(?:[●⏺•✦■❯›▶▸] |[»❯›>$#]$|[$#>] |[^@\s]+@\S+[$#] |(?:Working|Thinking)\b)""")
        private val clipped = Regex("""(?i)(?:…|\.{3})\s*\+?\d+ (?:more )?lines?\b|(?:ctrl\+\w|tab) to (?:expand|see (?:all|more))""")
        private const val EDGES = "│┃║|▌▏▕"
        private const val RULES = "─━═╌┄╭╮╰╯┌┐└┘├┤▔▁╔╗╚╝"

        /**
         * The question at the end of a [screen], or null when nothing there is clearly one. It has to be a numbered list
         * with a mark on one line of it, and with nothing after it but a hint, so that a list in an agent's answer isn't
         * taken for a menu.
         */
        fun read(screen: String): Question? {
            val lines = screen.lines().map(::bare)
            val last = lines.indexOfLast { option.matches(it) }
            if (last < 0) return null
            // From the last answer up to the first. What's between two of them belongs to the upper one.
            var first = last
            var number = option.matchEntire(lines[last])!!.groupValues[3].toInt()
            var i = last
            while (number > 1 && i > 0) {
                i--
                val m = option.matchEntire(lines[i])
                if (m == null) { if (first - i > 5) return null else continue }
                if (m.groupValues[3].toInt() != number - 1) return null
                number--
                first = i
            }
            if (number != 1 || first == last) return null

            val wide = lines.maxOf { it.length }
            val choices = mutableListOf<Choice>()
            var end = last
            var at = first
            while (at <= last) {
                val m = option.matchEntire(lines[at])!!
                var label = m.groupValues[4].trim()
                // Several can be ticked, and that takes more than one key.
                if (checkbox.containsMatchIn(label)) return null
                val indent = m.groupValues[1].length + m.groupValues[2].length
                var detail = ""
                var before = lines[at]
                at++
                while (at < lines.size && !option.matches(lines[at]) && lines[at].isNotBlank() && !rule(lines[at]) && lines[at].takeWhile { it == ' ' }.length > indent) {
                    val more = lines[at].trim()
                    if (newer.containsMatchIn(more)) return null
                    // A line that had room for the next word ended on purpose.
                    val continues = before.length + 1 + more.substringBefore(' ').length > wide ||
                        shortcut.containsMatchIn(more) || also.containsMatchIn(more)
                    if (detail.isEmpty() && continues) label += " $more" else detail = "$detail $more".trim()
                    before = lines[at]
                    end = at
                    at++
                }
                while (at <= last && !option.matches(lines[at])) at++
                val key = shortcut.find(label)
                if (key != null) label = label.removeRange(key.range)
                label = label.replace(also, "")
                val shortcutKey = key?.groupValues?.get(1)?.let { if (it.equals("esc", true)) "esc" else it }
                choices += Choice(m.groupValues[3].toInt(), plainText(label.trim()), plainText(detail).ifBlank { null }, shortcutKey, m.groupValues[2].isNotBlank())
            }
            if (choices.count { it.selected } != 1 || choices.any { !visible.containsMatchIn(it.label) }) return null
            val keys = choices.mapNotNull { it.key }
            if (keys.distinct().size != keys.size) return null
            // Below it there's room for a hint and the program's status line. More than that is something newer.
            val trailer = lines.drop(maxOf(end, last) + 1).filter { it.isNotBlank() && !rule(it) }
            if (trailer.size > 4 || trailer.any { newer.containsMatchIn(it.trim()) }) return null

            // Codex shows a target environment, a justification (often another question) and then
            // the command. Keep all three, including wrapped lines, even on a narrow terminal.
            val header = (first - 1 downTo maxOf(0, first - 48)).takeWhile {
                !rule(lines[it]) && !lines[it].trimStart().startsWith("› ")
            }.firstOrNull { lines[it].trimStart().startsWith("Would you like to ") }
            if (header != null) {
                val lastLine = (header until minOf(header + 5, first)).firstOrNull { lines[it].endsWith('?') }
                if (lastLine != null) {
                    val ask = (header..lastLine).joinToString(" ") { plainText(lines[it]) }
                    val about = (lastLine + 1 until first).map { lines[it].trim() }.filter { it.isNotEmpty() }
                    if (about.any { it.startsWith("$ ") || it.startsWith("Environment:") || it.startsWith("Reason:") }) {
                        if (about.any { plainText(it) != it || clipped.containsMatchIn(it) }) return null
                        return Question(ask, about, choices)
                    }
                }
            }

            var top = first - 1
            while (top >= 0 && lines[top].isBlank()) top--
            val indent = if (top < 0) 0 else lines[top].takeWhile { it == ' ' }.length
            val ask = ArrayDeque<String>()
            while (top >= 0 && lines[top].isNotBlank() && !rule(lines[top]) && ask.size < 4) ask.addFirst(lines[top--].trim())
            val about = ArrayDeque<String>()
            // Some ask first and then show what it's about.
            if (ask.isNotEmpty() && !ask.last().endsWith('?')) {
                val above = (top downTo maxOf(0, top - 12)).takeWhile { !rule(lines[it]) }.firstOrNull { lines[it].trim().endsWith('?') }
                if (above != null) {
                    about.addAll((above + 1..top).map { lines[it].trim() }.filter { it.isNotBlank() } + ask)
                    ask.clear()
                    top = above
                    while (top >= 0 && lines[top].isNotBlank() && !rule(lines[top]) && ask.size < 4) ask.addFirst(lines[top--].trim())
                }
            }
            // The rest of the box or of what's under the last rule. Without either, it's the conversation and says nothing about this.
            // A rule further in than the question is part of the command, and what's above it matters as much.
            val from = (top downTo maxOf(0, top - 40)).firstOrNull { rule(lines[it]) && lines[it].takeWhile { c -> c == ' ' }.length <= indent }
            if (from != null) for (n in top downTo from + 1) if (lines[n].isNotBlank()) about.addFirst(lines[n].trim())
            // A visually empty prompt can contain only formatting controls. Don't promote its
            // command or its history to the question, and never offer a clipped command.
            val prompt = plainText(ask.joinToString(" "))
            if (!visible.containsMatchIn(prompt) || about.any { plainText(it) != it || clipped.containsMatchIn(it) }) return null
            return Question(prompt, about.toList(), choices)
        }

        /** A line without the sides of the box around it. */
        private fun bare(line: String): String {
            var l = line.trimEnd()
            val start = l.indexOfFirst { it != ' ' }
            if (start < 0 || l[start] !in EDGES) return l
            // A shell pipeline can start or end on a line by itself. An ASCII bar is
            // only a box side if its matching edge is also present.
            val pair = l.lastIndex > start && l.last() == l[start]
            if (!pair && l[start] == '|') return l
            if (pair) l = l.dropLast(1).trimEnd()
            l = " ".repeat(start + 1) + l.substring(start + 1)
            return l
        }

        private fun rule(line: String): Boolean {
            val t = line.trim()
            return t.length > 5 && t.count { it in RULES } > t.length * 0.6
        }
    }
}
