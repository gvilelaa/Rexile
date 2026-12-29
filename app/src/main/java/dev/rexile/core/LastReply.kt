package dev.rexile.core

private const val BULLETS = "●⏺•✦"
private const val PROMPTS = "❯›>"
private val toolCall = Regex("""^(?:[A-Z]\w*\(|Ran |Running |Edited |Explored\b|Updated Plan\b|Called |Waited for |Reconnecting\.{3})""")
private val listItem = Regex("^([-*•]|\\d+[.)]) .*")
private val turnTime = Regex("""^(?:▸\s*)?Worked for \d+\s*[hms]\b""")
private val rule = Regex("""^[─━═]{5,}$""")

/** A prompt below a horizontal rule belongs to the editor. A later request in the transcript supersedes this reply. */
private fun newerTurn(lines: List<String>, after: Int): Boolean {
    for (n in after + 1 until lines.size) {
        val line = lines[n]
        if (line.startsWith("■ ") || line.length > 2 && line.first() in BULLETS && line[1] == ' ') return true
        if (line.length <= 1 || line.first() !in PROMPTS) continue
        if (rule.matches(lines[n - 1].trim()) || line.startsWith("› Ask Codex")) return false
        return true
    }
    return false
}

/** The last thing an agent said, from the text on its screen. Ignore the input box and what came before the latest turn. */
fun lastReply(screen: String, logo: String? = null): String? {
    val lines = screen.lines().map { it.trimEnd() }
    if (logo == "pi" || logo == "omp") return piReply(lines)
    // Claude, Codex, Copilot and Gemini use a bullet or star, with continuations indented below it.
    val i = lines.indexOfLast { it.length > 2 && it[0] in BULLETS && it[1] == ' ' }
    if (i < 0 || newerTurn(lines, i)) return null
    val head = lines[i].substring(2).trim()
    if (toolCall.containsMatchIn(head) || "esc to interrupt" in head || "esc to cancel" in head) return null
    val out = StringBuilder(head)
    var gap = false
    for (n in i + 1 until lines.size) {
        val line = lines[n]
        if (line.isEmpty()) { gap = true; continue }
        val l = line.trimStart()
        if (line[0] != ' ' || turnTime.containsMatchIn(l) || l.startsWith("└ Tip:") || rule.matches(l)) break
        if (l.startsWith("⎿") || l.startsWith("└")) return null
        // A line can wrap anywhere. Only paragraphs and lists keep their breaks.
        out.append(if (gap || listItem.matches(l)) '\n' else ' ').append(l)
        gap = false
    }
    return out.lines().joinToString("\n") { plainText(it) }.take(600).ifBlank { null }
}

/** Pi doesn't mark speakers in plain text. Only use the last message after a confirmed completion, above its empty editor. */
private fun piReply(lines: List<String>): String? {
    val bottom = lines.indexOfLast { rule.matches(it) }
    if (bottom < 5 || lines.size - bottom > 7 || !lines[bottom - 1].isBlank() || !rule.matches(lines[bottom - 2])) return null
    var end = bottom - 3
    while (end >= 0 && lines[end].isBlank()) end--
    if (end < 3) return null
    var start = end
    while (start > 0 && lines[start - 1].isNotBlank()) start--
    if (start < 3 || !lines[start - 2].isBlank() || !lines[start - 3].startsWith(' ')) return null
    val reply = lines.subList(start, end + 1)
    if (reply.any { !it.startsWith(' ') || it.trimStart().startsWith("Error:") || it.trimStart().startsWith("$ ") }) return null
    return reply.joinToString(" ") { plainText(it) }.take(600).ifBlank { null }
}

/** Codex often reports an error with no message. Its failure line starts with a square, as does a cancelled turn. */
internal fun lastFailure(screen: String, logo: String?): String? {
    if (logo != "codex") return null
    val lines = screen.lines().map { it.trimEnd() }
    val i = lines.indexOfLast { it.startsWith("■ ") }
    if (i < 0 || lines[i].startsWith("■ Conversation interrupted") || newerTurn(lines, i)) return null
    val text = StringBuilder(lines[i].drop(2))
    for (n in i + 1 until lines.size) {
        val line = lines[n]
        if (line.isBlank() || rule.matches(line)) break
        if (line.startsWith("› ") || line.startsWith("• ")) return null
        text.append(' ').append(line.trimStart())
    }
    return plainText(text.toString()).take(600).ifBlank { null }
}
