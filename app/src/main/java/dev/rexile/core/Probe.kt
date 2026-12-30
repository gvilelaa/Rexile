package dev.rexile.core

import dev.rexile.data.Host
import dev.rexile.net.Address
import dev.rexile.net.Route
import dev.rexile.net.Router
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/** How an address did when someone tried it. */
sealed interface Probe {
    data class Works(val way: String, val ms: Long) : Probe
    data class Fails(val why: String) : Probe
}

/** Goes the ways to [address] in the order that a real connection takes, up to the server's greeting. */
internal suspend fun probe(router: Router, host: Host, address: String, me: ClientInfo): Probe {
    var first: Throwable? = null
    val ways = runCatching { Address.candidates(address) }.getOrElse { return Probe.Fails(it.message ?: "That doesn’t look like an address.") }
    for (way in ways) {
        var route: Route? = null
        var conn: ControlConnection? = null
        try {
            route = router.open(host, way, mayStart = false)
            val at = System.nanoTime()
            conn = ControlConnection.dial(route, 12_000)
            conn.greet(me, null, 8_000)
            return Probe.Works(route.description, (System.nanoTime() - at) / 1_000_000)
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            // Once connected, the network can't be what's in the way.
            first = first ?: if (conn == null) router.explain(e, host, way) else e
        } finally {
            conn?.close(clean = true)
            route?.close()
        }
    }
    return Probe.Fails(readable(first!!, host.name.ifEmpty { "it" }))
}
