package dev.rexile.core

private const val BULLETS = "●⏺•"
private const val PROMPTS = "❯›"
private val toolCall = Regex("^[A-Z]\\w*\\(.*")
private val listItem = Regex("^([-*•]|\\d+[.)]) .*")

/**
 * The last thing an agent said, from the text on its screen. Agents say that they're done but not what they answered.
 * Claude Code and Codex both start what they say with a bullet in the first column and indent the rest.
 */
fun lastReply(screen: String): String? {
    val lines = screen.lines().map { it.trimEnd() }
    var i = lines.indexOfLast { it.length > 2 && it[0] in BULLETS && it[1] == ' ' }
    while (i >= 0) {
        val line = lines[i]
        // What came before the person's last message answers something else.
        if (line.isNotEmpty() && line[0] in PROMPTS) return null
        if (line.length > 2 && line[0] in BULLETS && line[1] == ' ') {
            val rest = lines.drop(i + 1).takeWhile { it.isEmpty() || it[0] == ' ' }.map { it.trim() }
            // A tool's output hangs from a corner.
            if (!toolCall.matches(line.substring(2)) && rest.none { it.startsWith("⎿") || it.startsWith("└") }) {
                val out = StringBuilder(line.substring(2).trim())
                var gap = false
                for (l in rest) {
                    if (l.isEmpty()) gap = true
                    else {
                        // The screen wraps lines wherever they end, so only paragraphs and lists keep theirs.
                        out.append(if (gap || listItem.matches(l)) '\n' else ' ').append(l)
                        gap = false
                    }
                }
                return out.lines().joinToString("\n") { plainText(it) }.take(600).ifBlank { null }
            }
        }
        i--
    }
    return null
}
