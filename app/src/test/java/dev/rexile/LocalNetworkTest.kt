package dev.rexile

import dev.rexile.core.Trouble
import dev.rexile.core.readable
import dev.rexile.data.Host
import dev.rexile.data.ProxyKind
import dev.rexile.data.SshOptions
import dev.rexile.net.Address
import dev.rexile.net.LocalNetwork
import dev.rexile.net.LocalNetworkBlocked
import dev.rexile.net.Prefix
import dev.rexile.net.Router
import dev.rexile.net.SignInRefused
import dev.rexile.net.Surroundings
import dev.rexile.ui.Hints
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class LocalNetworkTest {
    private fun prefix(a: String, bits: Int) = Prefix(InetAddress.getByName(a), bits)
    private val wifi = Surroundings(lan = true, own = listOf(prefix("192.168.1.20", 24), prefix("2001:db8:1:2::20", 64)))
    private fun local(a: String, at: Surroundings = wifi) = LocalNetwork.isLocal(InetAddress.getByName(a), at)

    @Test fun knowsWhatIsLocal() {
        for (a in listOf("10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.0.1", "192.168.255.1", "169.254.3.4", "fe80::1", "febf::1")) assertTrue(a, local(a))
        for (a in listOf("9.255.255.255", "11.0.0.0", "172.15.255.255", "172.32.0.0", "192.167.1.1", "192.169.0.0", "1.1.1.1", "127.0.0.1", "::1", "fec0::1", "2606:4700::1")) assertFalse(a, local(a))
        // The network's own prefix counts too, which is all there is to go by for most of IPv6.
        assertTrue(local("2001:db8:1:2::99"))
        assertFalse(local("2001:db8:1:3::99"))
        val office = Surroundings(lan = true, own = listOf(prefix("203.0.113.2", 29)))
        assertTrue(local("203.0.113.7", office))
        assertFalse(local("203.0.113.8", office))
        // A tailnet, which isn't on the Wi-Fi.
        assertFalse(local("100.101.102.103"))
        assertFalse(local("fd7a:115c:a1e0::1"))
    }

    @Test fun mobileDataAndVpnsAreNotLocal() {
        assertFalse(local("192.168.1.5", Surroundings(lan = false)))
        val split = Surroundings(lan = true, tunnelled = listOf(prefix("100.64.0.0", 10), prefix("10.8.0.0", 24)))
        assertFalse(local("10.8.0.9", split))
        assertTrue(local("10.9.0.9", split))
        assertFalse(local("192.168.1.5", Surroundings(lan = true, tunnelled = listOf(prefix("0.0.0.0", 0)))))
        assertTrue("A tunnel for IPv4 alone", local("fe80::1", Surroundings(lan = true, tunnelled = listOf(prefix("0.0.0.0", 0)))))
    }

    private fun explain(e: Throwable, host: String = "192.168.1.5", denied: Boolean = true, at: Surroundings = wifi) =
        runBlocking { LocalNetwork({ denied }, { at }).explain(e, host) }

    private fun same(e: Throwable, host: String = "192.168.1.5", denied: Boolean = true, at: Surroundings = wifi) = assertSame(e, explain(e, host, denied, at))

    @Test fun blamesAndroidOnlyForSilenceOnTheLocalNetwork() {
        val timeout = SocketTimeoutException("failed to connect to /192.168.1.5 (port 7297) after 15000ms")
        val e = explain(timeout)
        assertTrue(e is LocalNetworkBlocked)
        assertSame(timeout, e.cause)
        // As JSch hands it over, directly and through a proxy.
        assertTrue(explain(IOException("The server took too long to answer.", com.jcraft.jsch.JSchException("timeout: socket is not established", timeout))) is LocalNetworkBlocked)

        same(timeout, denied = false)
        same(timeout, "1.1.1.1")
        same(timeout, "100.101.102.103")
        same(timeout, "127.0.0.1")
        same(timeout, at = Surroundings(lan = false))
        // Something answered, so the packets got there.
        same(ConnectException("Connection refused"))
        same(javax.net.ssl.SSLHandshakeException("no"))
        same(SignInRefused("The sign-in didn’t finish in time.", timeout))
    }

    @Test fun aMulticastNameThatIsNotFoundCounts() {
        val e = UnknownHostException("studio.local")
        assertTrue(explain(e, "studio.local") is LocalNetworkBlocked)
        assertTrue(explain(e, "Studio.LOCAL.") is LocalNetworkBlocked)
        same(e, "studio.local", denied = false)
        same(e, "studio.local", at = Surroundings(lan = false))
        // The DNS server of the network may always be asked, so this name really doesn't exist.
        same(e, "studio.lan")
        same(e, "studio.tail1234.ts.net")
    }

    @Test fun troubleOfItsOwnStaysQuiet() {
        val timeout = SocketTimeoutException()
        runBlocking { assertSame(timeout, LocalNetwork({ error("no such permission") }, { wifi }).explain(timeout, "192.168.1.5")) }
        runBlocking { assertSame(timeout, LocalNetwork({ true }, { error("no network") }).explain(timeout, "192.168.1.5")) }
    }

    @Test fun goesByWhatThePhoneDials() {
        fun hop(address: String, ssh: SshOptions = SshOptions()) = Router.firstHop(Host(name = "studio", addresses = listOf(address), ssh = ssh), Address.candidates(address).first())
        val target = "ssh://you@studio.example:2222"
        assertEquals("192.168.1.5", hop("192.168.1.5:7297"))
        assertEquals("studio.example", hop(target))
        assertEquals("gate.lan", hop(target, SshOptions(jumps = listOf("", "me@gate.lan:22", "next.example"))))
        val proxy = SshOptions(proxy = ProxyKind.Socks5, proxyAddress = "10.0.0.1:1080", jumps = listOf("gate.lan"))
        assertEquals("10.0.0.1", hop(target, proxy))
        assertEquals("gate.lan", hop(target, proxy.copy(proxy = ProxyKind.None)))
        assertEquals("A web address has no use for them", "studio.example", hop("https://studio.example", proxy))
    }

    @Test fun saysSoEverywhere() {
        val e = LocalNetworkBlocked("192.168.1.5", SocketTimeoutException())
        val said = readable(e, "studio")
        assertTrue(said, "local network" in said && "Nearby devices" in said && "192.168.1.5" in said)
        assertEquals(Trouble(Trouble.Kind.LocalNetwork), Trouble.of(e))
        assertFalse("A report has no addresses", "192" in Trouble.of(e).words)
        for (ssh in listOf(true, false)) assertTrue("Nearby devices" in Hints.advice(said, ssh, tailnet = false, byRules = false).first())
    }
}
