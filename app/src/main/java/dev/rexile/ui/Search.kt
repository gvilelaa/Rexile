package dev.rexile.ui

import kotlin.math.max
import kotlin.math.min

/** How well a search fits a text, and which of the text's letters it found. */
internal class Match(val score: Int, val at: IntArray)

/**
 * Finds [query] in [text]. Written out in one piece is best, at the start of a word better still. Its words may come in
 * any order, and a word may be abbreviated, as "spr" is for Split Right. Letters that are only strewn over the text don't
 * count, or a long text would fit anything.
 */
internal fun match(query: String, text: String): Match? = SearchQuery(query).find(text)

private val spaces = Regex("""[\s\p{Z}]+""")

/** Split and fold the query once for the entire palette. Keep literal spaces in file names searchable. */
internal class SearchQuery(input: String) {
    val text = low(input.trim())
    val words = when {
        text.isEmpty() -> emptyList()
        text.none { it.isWhitespace() } -> listOf(text)
        else -> text.split(spaces).filter { it.isNotEmpty() }
    }
    private val joined = if (words.size <= 1) text else words.joinToString("")

    fun find(original: String): Match? {
        if (text.isEmpty()) return Match(1, IntArray(0))
        if (original.isEmpty()) return null
        val t = low(original)
        whole(text, t, original)?.let { return it }
        if (words.size > 1) {
            val each = ArrayList<Match>()
            for (w in words) each += matchWord(w, original, t) ?: break
            if (each.size == words.size) return Match(each.sumOf { it.score } / each.size - 40, each.flatMap { it.at.asList() }.distinct().sorted().toIntArray())
        }
        return strewn(joined, t, original)
    }
}

internal fun matchWord(query: String, text: String, folded: String = low(text)): Match? =
    whole(query, folded, text) ?: strewn(query, folded, text)

/** The score alone: 0 for no match, and more for a better one. */
fun fuzzy(query: String, text: String): Int = match(query, text)?.score?.coerceAtLeast(1) ?: 0

// Letter by letter, because lowercasing a whole string can change its length, and with it every place in it.
private fun low(s: String) = String(CharArray(s.length) { s[it].lowercaseChar() })

/** Whether a word starts at [i]. A capital after a small letter starts one too. */
internal fun starts(t: String, i: Int) = i == 0 || !t[i - 1].isLetterOrDigit() || t[i].isUpperCase() && t[i - 1].isLowerCase()

/** Keywords only count from the start of a word. Don't run the abbreviation search over a list of aliases. */
internal fun prefixScore(word: String, aliases: String): Int {
    var i = aliases.indexOf(word, ignoreCase = true)
    while (i >= 0) {
        if (starts(aliases, i)) return wholeScore(aliases, i, i + word.length)
        i = aliases.indexOf(word, i + 1, ignoreCase = true)
    }
    return 0
}

private fun wholeScore(text: String, start: Int, end: Int) =
    1000 - min(start, 300) + (if (starts(text, start)) 320 else 0) + (if (start == 0) 80 else 0) +
        (if (end == text.length || !text[end].isLetterOrDigit()) 60 else 0)

private fun whole(q: String, t: String, text: String): Match? {
    if (q == t) return Match(1800, IntArray(t.length) { it })
    var best = -1
    var score = 0
    var i = t.indexOf(q)
    while (i >= 0) {
        val s = wholeScore(text, i, i + q.length)
        if (s > score) { score = s; best = i }
        i = t.indexOf(q, i + 1)
    }
    return if (best < 0) null else Match(score, IntArray(q.length) { best + it })
}

private fun strewn(q: String, t: String, text: String): Match? {
    val n = t.length
    val m = q.length
    // A pasted command and a remote title can both be very long. Bound the backtracking table, and
    // rule out impossible subsequences before allocating anything for the common case of a miss.
    if (m < 2 || m > n || n > 65_536 / m) return null
    var next = 0
    for (c in q) {
        next = t.indexOf(c, next) + 1
        if (next == 0) return null
    }
    // The best way to place the first letters of the search with the last of them at each place, and where the one before it is.
    val none = Int.MIN_VALUE / 2
    var last = IntArray(n) { none }
    var now = IntArray(n)
    val from = IntArray(m * n)
    for (j in 0 until m) {
        now.fill(none)
        var far = none
        var farAt = -1
        for (i in 0 until n) {
            // Something further back than the letter before costs a little for the gap.
            if (j > 0 && i >= 2 && last[i - 2] >= far) { far = last[i - 2]; farAt = i - 2 }
            if (t[i] != q[j]) continue
            val own = if (starts(text, i)) 12 else 1
            if (j == 0) { now[i] = own; continue }
            val run = if (i > 0) last[i - 1] + 13 else none
            val jump = far - 2
            val before = max(run, jump)
            if (before < 0) continue
            now[i] = own + before
            from[j * n + i] = if (run >= jump) i - 1 else farAt
        }
        val previous = last
        last = now
        now = previous
    }
    val end = last.indices.maxByOrNull { last[it] } ?: return null
    if (last[end] < 0) return null
    val at = IntArray(m)
    var i = end
    for (j in m - 1 downTo 0) { at[j] = i; i = from[j * n + i] }
    // Three of four letters have to start a word or stand next to another, or all of them be close together from the start of one.
    val held = at.indices.count { k -> starts(text, at[k]) || k > 0 && at[k - 1] == at[k] - 1 || k < m - 1 && at[k + 1] == at[k] + 1 }
    if (held * 4 < m * 3 && !(starts(text, at[0]) && at[m - 1] - at[0] < m * 2 + 2)) return null
    return Match(100 + min(480, last[end] * 24 / m), at)
}
