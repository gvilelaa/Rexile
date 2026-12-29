package dev.rexile.ui

import dev.rexile.core.HostHub.DirEntry
import dev.rexile.core.plainText

internal fun quote(path: String) =
    if (path.all { it.isLetterOrDigit() || it in "/._-~+@%:=," }) path else "'" + path.replace("'", "'\\''") + "'"

// A single unsafe name must never turn a batch into multiple lines of terminal input.
internal fun insertable(path: String) = path.isNotEmpty() && plainText(path) == path &&
    path.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }

internal fun shellPaths(paths: Collection<String>): String? =
    paths.takeIf { it.isNotEmpty() && it.all(::insertable) }?.joinToString(" ", transform = ::quote)

private fun drive(path: String) = path.getOrNull(1) == ':' && path[0].lowercaseChar() in 'a'..'z'

/** A Windows server also accepts forward slashes, but a backslash on Unix is a legal filename. */
internal fun browserPath(path: String): String =
    if (drive(path) && (path.getOrNull(2) == '/' || path.getOrNull(2) == '\\') || path.startsWith("\\\\")) path.replace('\\', '/') else path

/** A selected folder has the same key when seen from its parent or from inside it. */
internal fun browserFolder(path: String): String {
    val clean = browserPath(path).trimEnd('/')
    return when {
        clean.isEmpty() -> "/"
        clean.length == 2 && drive(clean) -> "$clean/"
        else -> clean
    }
}

/** Only the unfinished name is a filter. Leave resolution of relative paths and symlinks to the host. */
internal data class BrowserQuery(val folder: String, val filter: String)

internal fun browserQuery(query: String): BrowserQuery {
    val path = browserPath(query)
    if (path == "~" || path == ".." || path.endsWith("/..")) return BrowserQuery("$path/", "")
    val start = path.lastIndexOf('/') + 1
    return BrowserQuery(path.substring(0, start), path.substring(start))
}

/** A relative folder leads back to the working directory (the empty query), never to the server root. */
internal fun parentPath(path: String): String? {
    val clean = path.trimEnd('/')
    if (clean.isEmpty() || clean.length == 2 && drive(clean)) return null
    if (clean.startsWith("//") && clean.count { it == '/' } <= 3) return null
    return clean.substring(0, clean.lastIndexOf('/') + 1)
}

/** Each step leads to a folder. Replace the home prefix only at a complete path boundary. */
internal fun crumbs(path: String, home: String): List<Pair<String, String>> {
    val out = ArrayDeque<Pair<String, String>>()
    val base = home.trimEnd('/')
    var at: String? = path.trimEnd('/') + "/"
    while (!at.isNullOrEmpty()) {
        val clean = at.trimEnd('/')
        if (base.isNotEmpty() && clean == base) { out.addFirst("~" to "$clean/"); break }
        val up = parentPath(at)
        out.addFirst((if (up == null) clean.ifEmpty { "/" } else clean.substringAfterLast('/')) to at)
        at = up
    }
    return out
}

/** A server prefix search can find names beyond the first page, but miss fuzzy matches we already have. */
internal fun browserHits(entries: List<DirEntry>, more: List<DirEntry>, filter: String, hidden: Boolean): List<Pair<DirEntry, Match>> {
    val all = if (more.isEmpty()) entries else (more + entries).distinctBy { it.name }
    val showDots = hidden || filter.startsWith('.')
    val unfiltered = if (filter.isEmpty()) Match(1, IntArray(0)) else null
    val hits = all.mapNotNull { entry ->
        if (!showDots && entry.name.startsWith('.')) return@mapNotNull null
        val hit = unfiltered ?: match(filter, entry.name) ?: return@mapNotNull null
        entry to hit
    }
    // Return opens the first match. A pasted path must win even over a similarly named folder.
    return hits.sortedWith(
        compareByDescending<Pair<DirEntry, Match>> { it.first.name == filter }
            .thenByDescending { it.first.name.equals(filter, ignoreCase = true) }
            .thenByDescending { it.second.score }
            .thenBy { it.first.file }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.first.name }
            .thenBy { it.first.name },
    )
}

internal fun browserAutoSelect(filter: String, first: String?, incomplete: Boolean) =
    filter.isNotEmpty() && first != null && (!incomplete || first == filter)
