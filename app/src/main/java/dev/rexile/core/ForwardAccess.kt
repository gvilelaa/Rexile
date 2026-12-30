package dev.rexile.core

import dev.rexile.data.Host
import java.net.InetAddress
import kotlin.random.Random

/** A decision covers one destination. Traffic and repeated links cannot extend its lifetime. */
internal class ForwardAccess(private val host: Host, val port: Int, opened: Long, keep: Boolean) {
    companion object { const val MINUTES = 30 }

    // Give each listener a separate browser host, including for cookies (which ignore ports).
    // This address is public. It is never used as a credential.
    val loopback: InetAddress = InetAddress.getByAddress(Random.nextBytes(4).apply {
        this[0] = 127
        this[1] = Random.nextInt(1, 255).toByte()
    })

    @Volatile var until: Long? = if (keep) null else opened + MINUTES * 60_000L
        private set

    fun keep() { until = null }
    fun expired(now: Long) = until?.let { now >= it } == true

    fun matches(current: Host) = current.enabled && current.id == host.id &&
        current.addresses == host.addresses && current.ssh == host.ssh
}
