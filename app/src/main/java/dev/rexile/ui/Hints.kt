package dev.rexile.ui

import androidx.compose.ui.graphics.vector.ImageVector
import dev.rexile.net.Address
import dev.rexile.net.RexLink

/** What someone who types an address seems to mean, said while they type. [ssh] is a login that belongs on the other tab. */
internal data class Hinted(val kind: Kind, val text: String, val ssh: String? = null) {
    enum class Kind(val icon: ImageVector) { Tailnet(Glyphs.ShieldCheck), Local(Glyphs.Network), Web(Glyphs.Globe), Name(Glyphs.Desktop), Login(Glyphs.Person), Link(Glyphs.Link), Doubt(Glyphs.TriangleAlert) }
}

internal object Hints {
    private val local = Regex("""^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|169\.254\.|fe80:|f[cd][0-9a-f]{2}:)""", RegexOption.IGNORE_CASE)

    fun address(typed: String): Hinted? {
        val t = typed.trim()
        if (t.length < 2) return null
        if (t.startsWith("rex://")) return if (RexLink.parse(t) != null) Hinted(Hinted.Kind.Link, "A link from Rex. It has the address in it.") else null
        if (t.startsWith("ssh ") || t.startsWith("ssh://") || '@' in t && "://" !in t) return Hinted(Hinted.Kind.Login, "That’s an SSH login.", ssh = t)
        val host = when (val a = runCatching { Address.candidates(t).first() }.getOrNull()) {
            is Address.Web -> a.host
            else -> return null
        }
        return when {
            host == "localhost" || host.startsWith("127.") || host == "::1" -> Hinted(Hinted.Kind.Doubt, "That’s this phone itself. Use the name or address of the computer.")
            Address.isTailnet(host) -> Hinted(Hinted.Kind.Tailnet, "On a tailnet. Rexile gets there through Tailscale, from anywhere.")
            local.containsMatchIn(host) || host.endsWith(".local") || host.endsWith(".lan") -> Hinted(Hinted.Kind.Local, "On a local network. The phone has to be on the same one.")
            "://" in t -> Hinted(Hinted.Kind.Web, "A web address. Rexile uses it as it is.")
            '.' in host -> Hinted(Hinted.Kind.Web, "Rexile tries HTTPS first, and then Rex’s own port, 7297.")
            else -> Hinted(Hinted.Kind.Name, "The name of a computer. Rexile tries HTTPS first, and then Rex’s own port, 7297.")
        }
    }

    fun login(typed: String): Hinted? {
        val t = typed.trim()
        if (t.length < 2) return null
        val at = runCatching { Address.parseSsh(Address.fromLogin(t)) }.getOrNull()
        if (at == null) return if ('@' !in t && ' ' !in t) Hinted(Hinted.Kind.Doubt, "Your user name there goes first, as in you@$t.") else null
        val port = if (at.port != 22) ", on port ${at.port}" else ""
        return Hinted(Hinted.Kind.Login, "Signs in to ${at.host} as ${at.user}$port." + if (Address.isTailnet(at.host)) " It’s on a tailnet." else "")
    }

    /** What to do about a connection that failed, from what's known about it. */
    fun advice(error: String, ssh: Boolean, tailnet: Boolean, byRules: Boolean): List<String> = when {
        byRules -> listOf("The rules of your tailnet keep this phone out. Someone who runs it can let it in.")
        "Nearby devices" in error -> listOf("Open Android’s settings for Rexile, and allow Nearby devices under Permissions.", "Rexile tries again when you come back.")
        "certificate" in error -> listOf("Use the computer’s full name, the way its certificate has it.", "On a network you trust, an address that starts with http:// needs no certificate.")
        "refused the sign-in" in error -> listOf("Check the user name and the password.", "Or go back and send this phone’s key to the computer.")
        "host key" in error -> emptyList()
        "isn’t running" in error -> listOf("Run “rex server start” on the computer, and try again.")
        "isn’t installed" in error -> listOf("Install Rex on the computer, and try again.")
        "Signed in, but" in error -> listOf("The computer let you in, but its Rex server didn’t answer.")
        "Can’t find" in error -> listOf("Look for a typing mistake in the name.", if (tailnet) "See if the computer shows up in your tailnet." else "A name that only works at home needs the home network.")
        "too long" in error || "Nothing answered" in error -> listOfNotNull("See if the computer is awake.", if (ssh) "See if it lets people in over SSH." else "Run “rex server start” there if Rex isn’t running.", if (tailnet) "See if Tailscale is on there." else null)
        else -> listOf("See if the computer is awake, and that Rex is running there.")
    }
}
