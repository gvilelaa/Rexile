package dev.rexile.core

import android.os.SystemClock
import dev.rexile.data.AppStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** An open port on this phone, and where on a server it leads. */
data class Forward(val key: String, val host: String, val remote: Int, val local: String)

/** The ports of servers that are open on this phone: those saved with a host, and those that someone agreed to for a while. */
internal class PortForwards(private val store: AppStore, private val hubs: StateFlow<List<HostHub>>, private val scope: CoroutineScope) {
    private val forwards = HashMap<String, PortForwarder>()
    private val access = mutableMapOf<String, ForwardAccess>()
    private var expiry: Job? = null
    private val mutable = MutableStateFlow<Map<String, Int>>(emptyMap())
    val active: StateFlow<Map<String, Int>> = mutable

    fun sync() {
        val want = hubs.value.flatMap { h -> h.host.forwards.filter { it.enabled && h.host.enabled }.map { Triple("${h.host.id}/${it.id}/${it.localPort}/${it.remoteHost}/${it.remotePort}", h, it) } }
        for ((key, grant) in access.toMap()) {
            if (hubs.value.none { grant.matches(it.host) }) close(key)
        }
        forwards.keys.filter { it !in access && want.none { w -> w.first == it } }.forEach { forwards.remove(it)?.close() }
        for ((key, hub, f) in want) if (key !in forwards) {
            runCatching { PortForwarder(hub, f.remoteHost, f.remotePort, f.localPort, scope) }.getOrNull()?.let { forwards[key] = it }
        }
        mutable.value = forwards.mapValues { it.value.localPort }
    }

    fun list(): List<Forward> = forwards.map { (key, f) -> Forward(key, f.hostName, f.remotePort, f.authority) }.sortedWith(compareBy({ it.host }, { it.remote }))

    fun expire() {
        val now = SystemClock.elapsedRealtime()
        access.filterValues { it.expired(now) }.keys.forEach { close(it) }
    }

    private fun scheduleExpiry() {
        expiry?.cancel()
        val next = access.values.mapNotNull { it.until }.minOrNull() ?: return
        expiry = scope.launch {
            delay((next - SystemClock.elapsedRealtime()).coerceAtLeast(1))
            expiry = null
            expire()
            scheduleExpiry()
        }
    }

    /** Reusing a link must never create a listener or silently renew permission. */
    fun at(hub: HostHub, port: Int): String? {
        expire()
        val key = "auto/${hub.host.id}/$port"
        return forwards[key]?.authority?.takeIf { access[key]?.matches(hub.host) == true }
    }

    fun open(hub: HostHub, grant: ForwardAccess): String {
        check(hubs.value.firstOrNull { it.host.id == hub.host.id } === hub && grant.matches(hub.host)) { "The host changed. Open the port again." }
        expire()
        val port = grant.port
        val key = "auto/${hub.host.id}/$port"
        val f = forwards.getOrPut(key) {
            PortForwarder(hub, "127.0.0.1", port, 0, scope, grant.loopback) {
                !grant.expired(SystemClock.elapsedRealtime())
            }.also { access[key] = grant }
        }
        if (grant.until == null) access.getValue(key).keep()
        scheduleExpiry()
        mutable.value = forwards.mapValues { it.value.localPort }
        return f.authority
    }

    /** A failed browser launch must not leave a newly created port open. */
    fun revoke(grant: ForwardAccess) {
        access.entries.firstOrNull { it.value === grant }?.key?.let(::close)
    }

    /** Closes a port. One that's saved with its host is turned off there, so that it stays closed. */
    fun close(key: String) {
        if (key.startsWith("auto/")) {
            access.remove(key)
            forwards.remove(key)?.close()
            mutable.value = forwards.mapValues { it.value.localPort }
            return
        }
        val (hostId, id) = key.split('/')
        val host = store.hosts.value.firstOrNull { it.id == hostId } ?: return
        store.putHost(host.copy(forwards = host.forwards.map { if (it.id == id) it.copy(enabled = false) else it }))
    }
}
