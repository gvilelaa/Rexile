package dev.rexile.net

import dev.rexile.data.AppStore
import dev.rexile.data.Host
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** An open way to one server. Every control and data connection of a host shares it. */
class Route(
    val url: HttpUrl, val http: OkHttpClient, val description: String, val address: Address, private val closer: () -> Unit = {},
    /** Whether a web address goes through the embedded Tailscale node. */
    val builtIn: Boolean = false,
) {
    /** When anything last arrived this way, by [System.nanoTime]. A big download delays answers without the server being gone. */
    @Volatile var heardAt = System.nanoTime()
        private set

    fun heard() { heardAt = System.nanoTime() }
    fun close() = closer()
}

class Router(private val store: AppStore, private val tailscale: Tailscale, private val prompts: SshPrompts) {
    private val base by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            // Goes on to a name's next address when one doesn't answer, as with IPv6 that leads nowhere.
            .retryOnConnectionFailure(true)
            .build()
    }

    /** The ways to each address that the person entered, in order. */
    fun choices(host: Host): List<List<Address>> = host.addresses.filter { it.isNotBlank() }.map(Address::candidates)

    /** Someone asks for another try, so a refusal to start this host's server no longer counts. */
    fun tryAgain(host: Host) = host.addresses.forEach { a ->
        if (a.trim().startsWith("ssh://")) runCatching { Address.parseSsh(a.trim()) }.onSuccess { prompts.starts.tryAgain(SshLink.serverOf(it, host)) }
    }

    /** [mayStart] is whether a Rex server that isn't running can be started, once someone agrees. */
    suspend fun open(host: Host, address: Address, mayStart: Boolean = true): Route = when (address) {
        is Address.Web -> {
            val url = address.toString().toHttpUrl()
            val socks = if (Address.isTailnet(address.host)) tailscale.proxy() else null
            if (socks != null) {
                Route(url, base.newBuilder().dns(RemoteDns).socketFactory(SocksSocketFactory(socks)).build(), "Built-in Tailscale · $address", address, builtIn = true)
            } else {
                Route(url, base, "Direct · $address", address)
            }
        }
        is Address.Ssh -> withContext(Dispatchers.IO) {
            val socks = if (Address.isTailnet(address.host)) tailscale.proxy() else null
            val link = SshLink(host, address, store, prompts, socks)
            link.connect()
            try {
                ensureActive()
                link.findRex(mayStart)
                ensureActive()
            } catch (e: Throwable) {
                link.close()
                throw e
            }
            Route(
                "http://localhost/".toHttpUrl(),
                base.newBuilder().dns(RemoteDns).socketFactory(StreamSocketFactory(link::openSocket)).build(),
                "SSH · ${address.host}",
                address,
                link::close,
            )
        }
    }
}
