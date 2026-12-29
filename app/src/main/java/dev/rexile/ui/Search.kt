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
internal fun match(query: String, text: String): Match? {
    val q = low(query.trim())
    if (q.isEmpty()) return Match(1, IntArray(0))
    val t = low(text)
    whole(q, t, text)?.let { return it }
    val words = q.split(' ').filter { it.isNotEmpty() }
    if (words.size > 1) {
        val each = words.map { whole(it, t, text) ?: strewn(it, t, text) }
        if (each.all { it != null }) return Match(each.sumOf { it!!.score } / each.size - 40, each.flatMap { it!!.at.asList() }.distinct().sorted().toIntArray())
    }
    return strewn(words.joinToString(""), t, text)
}

/** The score alone: 0 for no match, and more for a better one. */
fun fuzzy(query: String, text: String): Int = match(query, text)?.score?.coerceAtLeast(1) ?: 0

// Letter by letter, because lowercasing a whole string can change its length, and with it every place in it.
private fun low(s: String) = String(CharArray(s.length) { s[it].lowercaseChar() })

/** Whether a word starts at [i]. A capital after a small letter starts one too. */
internal fun starts(t: String, i: Int) = i == 0 || !t[i - 1].isLetterOrDigit() || t[i].isUpperCase() && t[i - 1].isLowerCase()

private fun whole(q: String, t: String, text: String): Match? {
    var best = -1
    var score = 0
    var i = t.indexOf(q)
    while (i >= 0) {
        val end = i + q.length
        val s = 1000 - min(i, 300) + (if (starts(text, i)) 320 else 0) + (if (i == 0) 80 else 0) + if (end == t.length || !t[end].isLetterOrDigit()) 60 else 0
        if (s > score) { score = s; best = i }
        i = t.indexOf(q, i + 1)
    }
    return if (best < 0) null else Match(score, IntArray(q.length) { best + it })
}

private fun strewn(q: String, t: String, text: String): Match? {
    val n = t.length
    val m = q.length
    if (m == 0 || m > n) return null
    // The best way to place the first letters of the search with the last of them at each place, and where the one before it is.
    val none = Int.MIN_VALUE / 2
    var last = IntArray(n) { none }
    val from = Array(m) { IntArray(n) { -1 } }
    for (j in 0 until m) {
        val now = IntArray(n) { none }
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
            from[j][i] = if (run >= jump) i - 1 else farAt
        }
        last = now
    }
    val end = last.indices.maxByOrNull { last[it] } ?: return null
    if (last[end] < 0) return null
    val at = IntArray(m)
    var i = end
    for (j in m - 1 downTo 0) { at[j] = i; i = from[j][i] }
    // Three of four letters have to start a word or stand next to another, or all of them be close together from the start of one.
    val held = at.indices.count { k -> starts(text, at[k]) || k > 0 && at[k - 1] == at[k] - 1 || k < m - 1 && at[k + 1] == at[k] + 1 }
    if (held * 4 < m * 3 && !(starts(text, at[0]) && at[m - 1] - at[0] < m * 2 + 2)) return null
    return Match(100 + min(480, last[end] * 24 / m), at)
}
