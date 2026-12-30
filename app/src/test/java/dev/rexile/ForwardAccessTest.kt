package dev.rexile

import dev.rexile.core.ForwardAccess
import dev.rexile.data.Host
import dev.rexile.ui.LinkPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardAccessTest {
    private val host = Host(name = "Studio", addresses = listOf("ssh://ana@studio"))

    @Test fun onlyLocalWebLinksRequestAForward() {
        assertNull(LinkPolicy.local("https://localhost.example:443/"))
        assertNull(LinkPolicy.local("https://localhost:443@example.org/"))
        assertNull(LinkPolicy.local("file://localhost/path"))
        assertEquals(80, LinkPolicy.local("http://0.0.0.0")!!.port)
        assertEquals(443, LinkPolicy.local("HTTPS://LOCALHOST/")!!.port)
        assertEquals(3000, LinkPolicy.local("http://127.0.0.1:3000")!!.port)
    }

    @Test fun changingThePortPreservesTheSchemeAndRawUrl() {
        val target = LinkPolicy.local("https://[::1]:8443/a%2Fb?q=one+two&x=%23#tab")!!
        assertEquals(8443, target.port)
        assertEquals("https://127.82.1.4:55001/a%2Fb?q=one+two&x=%23#tab", target.url("127.82.1.4:55001"))
        assertEquals("http://localhost:3000?x=2", LinkPolicy.local("http://localhost:3000?x=2")!!.url("localhost:3000"))
    }

    @Test fun linkListenersUseDedicatedLoopbackAddresses() {
        val target = LinkPolicy.local("http://localhost:3000/")!!
        val addresses = List(8) { n ->
            val access = ForwardAccess(host.copy(id = "studio-$n"), 3000, 100L, keep = false)
            assertTrue(access.loopback.isLoopbackAddress)
            assertFalse(access.loopback.hostAddress == "127.0.0.1")
            target.url("${access.loopback.hostAddress}:3000")
        }
        assertTrue(addresses.distinct().size > 1)
    }

    @Test fun temporaryAccessHasAFixedDeadline() {
        val grant = ForwardAccess(host, 8080, 100L, keep = false)
        assertFalse(grant.expired(1_800_099L))
        assertTrue(grant.expired(1_800_100L))
        assertTrue(grant.expired(Long.MAX_VALUE))
    }

    @Test fun keepingAnOpenPortRemovesItsDeadline() {
        val grant = ForwardAccess(host, 8080, 100L, keep = false)
        grant.keep()
        assertFalse(grant.expired(Long.MAX_VALUE))
        assertNull(ForwardAccess(host, 8080, 100L, keep = true).until)
    }

    @Test fun approvalBelongsToOneEnabledDestination() {
        val grant = ForwardAccess(host, 8080, 100L, keep = true)
        assertTrue(grant.matches(host.copy(name = "New label")))
        assertFalse(grant.matches(host.copy(id = "different")))
        assertFalse(grant.matches(host.copy(enabled = false)))
        assertFalse(grant.matches(host.copy(addresses = listOf("other"))))
        assertFalse(grant.matches(host.copy(ssh = host.ssh.copy(jumps = listOf("jump")))))
    }
}
