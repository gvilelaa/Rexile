package dev.rexile.net

import dev.rexile.data.AppStore
import dev.rexile.data.Host
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** An open way to one server. Every control and data connection of a host shares it. */
class Route(val url: HttpUrl, val http: OkHttpClient, val description: String, private val closer: () -> Unit = {}) {
    fun close() = closer()
}

class Router(private val store: AppStore, private val tailscale: Tailscale, private val prompts: SshPrompts) {
    private val base = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        // Notices a dead path well before the server's own 120 second pings would.
        .pingInterval(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    fun candidates(host: Host): List<Address> = host.addresses.filter { it.isNotBlank() }.flatMap(Address::candidates)

    suspend fun open(host: Host, address: Address): Route = when (address) {
        is Address.Web -> {
            val url = address.toString().toHttpUrl()
            val socks = if (Address.isTailnet(address.host)) tailscale.proxy() else null
            if (socks != null) {
                Route(url, base.newBuilder().dns(RemoteDns).socketFactory(SocksSocketFactory(socks)).build(), "Built-in Tailscale · $address")
            } else {
                Route(url, base, "Direct · $address")
            }
        }
        is Address.Ssh -> withContext(Dispatchers.IO) {
            val socks = if (Address.isTailnet(address.host)) tailscale.proxy() else null
            val link = SshLink(host, address, store, prompts, socks)
            link.connect()
            Route(
                "http://localhost/".toHttpUrl(),
                base.newBuilder().dns(RemoteDns).socketFactory(StreamSocketFactory(link::openSocket)).build(),
                "SSH · ${address.host}",
                link::close,
            )
        }
    }
}
