package dev.rexile.net

import dev.rexile.data.AppStore
import dev.rexile.data.Host
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** An open way to one server. Every control and data connection of a host shares it. */
class Route(val url: HttpUrl, val http: OkHttpClient, val description: String, val address: Address, private val closer: () -> Unit = {}) {
    /** For streams. Their own pings find a stream that died alone. The control connection keeps its own watch. */
    val data: OkHttpClient by lazy { http.newBuilder().pingInterval(30, TimeUnit.SECONDS).build() }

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

    suspend fun open(host: Host, address: Address): Route = when (address) {
        is Address.Web -> {
            val url = address.toString().toHttpUrl()
            val socks = if (Address.isTailnet(address.host)) tailscale.proxy() else null
            if (socks != null) {
                Route(url, base.newBuilder().dns(RemoteDns).socketFactory(SocksSocketFactory(socks)).build(), "Built-in Tailscale · $address", address)
            } else {
                Route(url, base, "Direct · $address", address)
            }
        }
        is Address.Ssh -> withContext(Dispatchers.IO) {
            val socks = if (Address.isTailnet(address.host)) tailscale.proxy() else null
            val link = SshLink(host, address, store, prompts, socks)
            link.connect()
            if (!isActive) {
                link.close()
                ensureActive()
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
