package dev.rexile.ui

import dev.rexile.net.RexLink
import java.net.URI
import java.net.URLDecoder

/** Decides what a link from a terminal may do. Whatever a program prints is untrusted. */
object LinkPolicy {
    sealed interface Kind {
        data object Web : Kind

        /** A web address behind text that names another one. */
        data object Disguised : Kind
        data object Mail : Kind
        data class Rex(val link: RexLink) : Kind

        /** A file on the server, to download. */
        data class File(val path: String) : Kind

        /** A link that opens some other app, once a person agrees. */
        data object App : Kind
        data object Blocked : Kind
    }

    /** Schemes that reach into this phone's apps and files, or run code. No question makes them safe. */
    private val blocked = setOf("intent", "android-app", "content", "javascript", "data", "about", "blob", "view-source", "package", "market-install")
    private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    fun sort(link: String, shown: String? = null): Kind {
        val name = scheme.find(link)?.value?.dropLast(1)?.lowercase() ?: return Kind.Blocked
        return when (name) {
            "http", "https" -> if (shown != null && !sameSite(link, shown)) Kind.Disguised else Kind.Web
            "mailto" -> Kind.Mail
            "rex" -> (RexLink.parse(link) as? RexLink.Session)?.let(Kind::Rex) ?: Kind.Blocked
            "file" -> path(link)?.let(Kind::File) ?: Kind.Blocked
            in blocked -> Kind.Blocked
            else -> Kind.App
        }
    }

    /** Change only the authority. The browser and service still speak directly over TCP. */
    data class Local(val port: Int, private val scheme: String, private val suffix: String) {
        fun url(authority: String) = "$scheme://$authority$suffix"
    }

    fun local(link: String): Local? {
        val u = runCatching { URI(link) }.getOrNull() ?: return null
        val scheme = u.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (u.host?.trim('[', ']')?.lowercase() !in setOf("localhost", "127.0.0.1", "0.0.0.0", "::1")) return null
        val port = if (u.port != -1) u.port else if (scheme == "https") 443 else 80
        val suffix = u.rawPath.orEmpty() + u.rawQuery?.let { "?$it" }.orEmpty() + u.rawFragment?.let { "#$it" }.orEmpty()
        return Local(port, scheme, suffix)
    }

    /** The path in file://host/path or file:///path. The host is the server's own name, which this phone can't check. */
    fun path(link: String): String? {
        val rest = link.substring("file:".length)
        val raw = if (rest.startsWith("//")) rest.drop(2).let { it.indexOf('/').let { i -> if (i < 0) return null else it.substring(i) } } else rest
        // A plus sign stands for itself in a path, though not in a query.
        val path = runCatching { URLDecoder.decode(raw.substringBefore('#').substringBefore('?').replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        return path.takeIf { it.length > 1 && it.startsWith("/") && '\u0000' !in it }
    }

    private fun host(s: String) = runCatching { URI(s).host }.getOrNull()?.lowercase()?.removePrefix("www.")

    /** Text cut short by the screen still names the same host. */
    fun sameSite(link: String, shown: String): Boolean {
        val b = host(shown) ?: return true
        return host(link) == b
    }
}
