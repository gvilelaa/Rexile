package dev.rexile.net

import android.content.Context
import android.os.Build
import dev.rexile.core.RexJson
import dev.rexile.data.Settings
import dev.rexile.ts.tsbridge.InterfaceSource
import dev.rexile.ts.tsbridge.Listener
import dev.rexile.ts.tsbridge.Tsbridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.text.Normalizer
import java.util.Locale

@Serializable
data class TailPeer(val name: String = "", val dnsName: String = "", val ip: String = "", val os: String = "", val online: Boolean = false, val direct: String = "", val relay: String = "")

@Serializable
data class TailStatus(
    val state: String = "Stopped", val dnsName: String = "", val ip: String = "", val user: String = "",
    val tailnet: String = "", val relay: String = "", val peers: List<TailPeer> = emptyList(),
)

data class TailState(val running: Boolean = false, val backend: String = "Stopped", val authUrl: String? = null, val error: String? = null, val log: List<String> = emptyList()) {
    val connected get() = backend == "Running"
}

/** The name the phone has in Android's settings, such as "S25 Ultra de Guilherme", made into a hostname. */
fun defaultTailnetName(context: Context): String =
    tailnetName(android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME), Build.MODEL)

/** Falls back to the model when nothing of the phone's name fits in a hostname, as with a name in Chinese. */
internal fun tailnetName(deviceName: String?, model: String?): String {
    val name = listOf(deviceName, model).firstNotNullOfOrNull { hostnamePart(it.orEmpty()).ifEmpty { null } } ?: "phone"
    return "rexile-$name".take(63).trimEnd('-')
}

private fun hostnamePart(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("[\\p{M}'’]"), "")
        .lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

/** The embedded Tailscale node. It needs no VPN permission and no Tailscale app. */
class Tailscale(private val context: Context) {
    private val lock = Mutex()
    private val mutable = MutableStateFlow(TailState())
    val state: StateFlow<TailState> = mutable

    private val listener = object : Listener {
        override fun onState(s: String) = mutable.update { it.copy(backend = s, authUrl = if (s == "NeedsLogin") it.authUrl else null, error = null) }
        override fun onAuthURL(url: String) = mutable.update { it.copy(authUrl = url) }
        override fun onLog(line: String) = mutable.update { it.copy(log = (it.log + line).takeLast(200)) }
    }

    private val interfaces = object : InterfaceSource {
        override fun interfacesJSON(): String = buildJsonArray {
            for (n in NetworkInterface.getNetworkInterfaces()) runCatching {
                addJsonObject {
                    put("name", n.name)
                    put("index", n.index)
                    put("mtu", n.mtu)
                    put("up", n.isUp)
                    put("loopback", n.isLoopback)
                    put("p2p", n.isPointToPoint)
                    put("multicast", n.supportsMulticast())
                    putJsonArray("addrs") {
                        for (a in n.interfaceAddresses) add("${a.address.hostAddress!!.substringBefore('%')}/${a.networkPrefixLength}")
                    }
                }
            }
        }.toString()
    }

    suspend fun start(s: Settings) = lock.withLock {
        if (mutable.value.running) return@withLock
        withContext(Dispatchers.IO) {
            try {
                val dir = File(context.filesDir, "tailscale").apply { mkdirs() }
                val name = s.tailscaleHostname.ifBlank { defaultTailnetName(context) }
                Tsbridge.start(dir.path, name.take(63), s.tailscaleControlUrl.trim(), s.tailscaleLogs, interfaces, listener)
                mutable.update { it.copy(running = true, error = null) }
            } catch (e: Exception) {
                mutable.update { it.copy(running = false, error = e.message) }
            }
        }
    }

    suspend fun stop() = lock.withLock {
        // Calling even Stop loads the Go runtime. Leave it unloaded on phones that never use the node.
        if (mutable.value.running) withContext(Dispatchers.IO) { Tsbridge.stop() }
        mutable.value = TailState()
    }

    suspend fun logout() = lock.withLock {
        withContext(Dispatchers.IO) { runCatching { Tsbridge.logout() } }
        mutable.value = TailState()
    }

    /** The node can't see the phone's networks change, and looks for itself only every 10 minutes. */
    suspend fun networkChanged() {
        if (mutable.value.running) withContext(Dispatchers.IO) { runCatching { Tsbridge.networkChanged() } }
    }

    suspend fun status(): TailStatus = withContext(Dispatchers.IO) {
        runCatching { RexJson.decodeFromString(TailStatus.serializer(), Tsbridge.statusJSON()) }.getOrDefault(TailStatus())
    }

    /** Waits a moment for the node to come up, then returns its proxy. */
    suspend fun proxy(): SocksEndpoint? {
        if (!mutable.value.running) return null
        withTimeoutOrNull(10_000) { state.first { it.connected || it.backend == "NeedsLogin" } }
        if (!state.value.connected) return null
        val addr = Tsbridge.proxyAddr().ifEmpty { return null }
        return SocksEndpoint(
            InetSocketAddress(addr.substringBeforeLast(':'), addr.substringAfterLast(':').toInt()), "tsnet", Tsbridge.proxyPassword(), ::failure,
        )
    }

    private fun failure(host: String, port: Int): IOException = when (Tsbridge.refusal(host, port.toLong())) {
        "acl" -> {
            val me = runCatching { RexJson.decodeFromString(TailStatus.serializer(), Tsbridge.statusJSON()) }.getOrNull()
            val who = listOfNotNull(me?.dnsName?.substringBefore('.')?.ifEmpty { null }, me?.ip?.ifEmpty { null }?.let { "($it)" }).joinToString(" ").ifEmpty { "this device" }
            TailnetBlocked("Built-in Tailscale works, but your tailnet’s access rules don’t let $who reach $host on port $port. Allow it in the rules. It’s a separate device from the Tailscale app.", byRules = true)
        }
        "shields" -> TailnetBlocked("$host blocks incoming connections in its own Tailscale settings.", byRules = false)
        else -> IOException("Built-in Tailscale is connected, but $host didn’t answer on port $port. Check that the server is on.")
    }
}
