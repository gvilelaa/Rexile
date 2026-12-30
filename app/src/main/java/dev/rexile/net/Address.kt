package dev.rexile.net

import java.net.URI
import java.net.URLDecoder

/** One way to reach a server, parsed from what a person typed or scanned. */
sealed interface Address {
    data class Web(val https: Boolean, val host: String, val port: Int) : Address {
        override fun toString() = "${if (https) "https" else "http"}://${hostPart(host)}:$port"
    }

    data class Ssh(val user: String?, val host: String, val port: Int, val socket: String?) : Address

    companion object {
        const val REX_PORT = 7297

        private fun hostPart(h: String) = if (':' in h) "[$h]" else h

        private val SOCKET_PATH = Regex("/[A-Za-z0-9._/@+-]*")
        const val SOCKET_PATH_RULE = "Use only letters, digits and . _ / @ + - in the socket’s path."

        /** A socket path that every login shell reads the same way inside single quotes, fish and tcsh included. */
        fun isSocketPath(path: String) = SOCKET_PATH.matches(path)

        private fun checkedUri(text: String): URI {
            // URI syntax exceptions contain the input, which can include a pasted password.
            val uri = try { URI(text) } catch (_: java.net.URISyntaxException) {
                throw IllegalArgumentException("That doesn’t look like an address.")
            }
            require(uri.rawAuthority?.endsWith(':') != true && (uri.port == -1 || uri.port in 1..65535)) { "Choose a port from 1 to 65535." }
            require(uri.userInfo == null || uri.scheme == "ssh" && ':' !in uri.userInfo) {
                "Keep passwords out of the address. For SSH, use the password field."
            }
            return uri
        }

        /**
         * A bare host name tries HTTPS on 443, HTTPS on 7297, then HTTP on 7297, as the rex CLI does. [anySocket] lets
         * through socket paths that [isSocketPath] refuses, for addresses saved before it did. No shell gets to see them.
         */
        fun candidates(text: String, anySocket: Boolean = false): List<Address> {
            val t = text.trim().trimEnd('/')
            require(t.isNotEmpty() && !t.endsWith(":")) { "Enter an address." }
            if (t.startsWith("ssh://")) return listOf(parseSsh(t, anySocket))
            if ("://" in t) {
                val u = checkedUri(t)
                val host = u.host?.trim('[', ']') ?: throw IllegalArgumentException("That address has no host name.")
                return when (u.scheme.lowercase()) {
                    "https", "wss" -> listOf(Web(true, host, if (u.port > 0) u.port else 443))
                    "http", "ws" -> listOf(Web(false, host, if (u.port > 0) u.port else 80))
                    "tailnet" -> listOf(Web(false, host, if (u.port > 0) u.port else REX_PORT))
                    else -> throw IllegalArgumentException("Rexile can’t use ${u.scheme}:// addresses.")
                }
            }
            val u = checkedUri("x://$t")
            val host = u.host?.trim('[', ']') ?: throw IllegalArgumentException("That doesn’t look like an address.")
            if (u.port > 0) return listOf(Web(false, host, u.port), Web(true, host, u.port))
            return listOf(Web(true, host, 443), Web(true, host, REX_PORT), Web(false, host, REX_PORT))
        }

        fun parseSsh(t: String, anySocket: Boolean = false): Ssh {
            val u = checkedUri(t)
            val host = u.host?.trim('[', ']') ?: throw IllegalArgumentException("That SSH address has no host name.")
            val socket = u.path?.takeIf { it.length > 1 }
            require(anySocket || socket == null || isSocketPath(socket)) { SOCKET_PATH_RULE }
            return Ssh(
                user = u.userInfo,
                host = host,
                port = if (u.port > 0) u.port else 22,
                socket = socket,
            )
        }

        /**
         * Makes an ssh:// address of how people write a login: you@host, you@host:2222, or a whole ssh command.
         * Throws with something to tell them when it can't.
         */
        fun fromLogin(text: String): String {
            val words = text.trim().removePrefix("ssh://").split(Regex("\\s+")).filter { it.isNotEmpty() }.let { if (it.firstOrNull() == "ssh") it.drop(1) else it }
            val flag = words.indexOf("-p")
            val port = if (flag >= 0) words.getOrNull(flag + 1)?.toIntOrNull() ?: throw IllegalArgumentException("The port after -p isn’t a number.") else null
            val login = words.filterIndexed { i, _ -> flag < 0 || i != flag && i != flag + 1 }.singleOrNull() ?: throw IllegalArgumentException("Enter a login, such as you@studio.")
            require('@' in login && !login.startsWith("@")) { "Include a user name, as in you@studio." }
            val address = "ssh://" + login.trimEnd('/') + if (port != null) ":$port" else ""
            require(!parseSsh(address).user.isNullOrBlank()) { "Enter a login, such as you@studio." }
            return address
        }

        fun isTailnet(host: String): Boolean {
            if (host.endsWith(".ts.net")) return true
            val p = host.split('.').map { it.toIntOrNull() ?: return host.startsWith("fd7a:115c:a1e0:") }
            return p.size == 4 && p[0] == 100 && p[1] in 64..127
        }
    }
}

/** What a scanned code or an opened link asks for. */
sealed interface RexLink {
    data class Server(val address: String, val name: String) : RexLink
    data class Session(val sessionId: String, val blockId: String?, val hostId: String?) : RexLink

    /** A relay pairing link. The handshake inside its tunnel has no public specification. */
    data class RelayPairing(val name: String) : RexLink

    companion object {
        fun parse(raw: String): RexLink? {
            val t = raw.trim()
            if (t.startsWith("rex://")) {
                val u = runCatching { URI(t) }.getOrNull() ?: return null
                val q = query(u.rawQuery)
                return when (u.host) {
                    "pair" -> {
                        val url = q["url"] ?: q["address"] ?: q["endpoint"]
                        if (url == null) RelayPairing(q["n"] ?: "that server")
                        else runCatching { Address.candidates(url) }.getOrNull()?.let { Server(url, q["n"] ?: q["name"] ?: nameOf(url)) }
                    }
                    "session" -> {
                        val id = q["session"] ?: q["id"] ?: u.path.trim('/').substringBefore('/').ifEmpty { return null }
                        Session(prefixed("session", id), q["block"]?.let { prefixed("block", it) }, q["host"])
                    }
                    else -> null
                }
            }
            if (t.startsWith("https://") || t.startsWith("http://") || t.startsWith("ssh://")) {
                return runCatching { Address.candidates(t) }.getOrNull()?.let { Server(t, nameOf(t)) }
            }
            return null
        }

        private fun prefixed(kind: String, id: String) = if (id.startsWith("$kind:")) id else "$kind:$id"

        private fun query(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter { '=' in it }.associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }

        /** A short label from an address, such as "studio" from https://studio-rex.tail1234.ts.net. */
        fun nameOf(address: String): String {
            val host = runCatching { URI(if ("://" in address) address else "x://$address").host }.getOrNull() ?: return address
            if (host.first().isDigit() || ':' in host) return host
            return host.substringBefore('.').removeSuffix("-rex")
        }
    }
}
