package dev.rexile.net

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Android keeps this app off the local network, and [host] is on it. */
class LocalNetworkBlocked(host: String, cause: Throwable) :
    IOException("Android isn’t letting Rexile use your local network, so it can’t reach $host. Allow Nearby devices for Rexile in Android’s settings.", cause)

/** The addresses that share their first [bits] with [address]. */
internal class Prefix(address: InetAddress, private val bits: Int) {
    private val start = address.address

    operator fun contains(a: InetAddress): Boolean {
        val b = a.address
        return b.size == start.size && (0 until bits).all { (b[it / 8].toInt() xor start[it / 8].toInt()) shr (7 - it % 8) and 1 == 0 }
    }
}

/** The network in use. [lan] is Wi-Fi or Ethernet, [own] what's directly on it and [tunnelled] what a VPN takes. */
internal class Surroundings(val lan: Boolean, val own: List<Prefix> = emptyList(), val tunnelled: List<Prefix> = emptyList())

/**
 * Tells a server that Android keeps this app from, since Android 17, from one that's off. Both are the same timeout,
 * because Android drops the packets without an error. So this only explains a failure, by the permission and the address.
 * It never stops an attempt, and it never asks for anything.
 */
class LocalNetwork internal constructor(
    /** Whether the permission is missing where Android enforces it. Tests on older versions say so here. */
    internal var denied: () -> Boolean,
    private val around: () -> Surroundings,
) {
    constructor(context: Context) : this({ denied(context) }, { around(context) })

    /** Returns [e], or what's behind it. [host] is what the phone itself dialed. */
    internal suspend fun explain(e: Throwable, host: String): Throwable {
        // Android looks for .local names on the local network, which already takes the permission. Other names go to a DNS server.
        val multicast = host.trimEnd('.').endsWith(".local", ignoreCase = true)
        val silent = chain(e).any { it is SocketTimeoutException || it is TimeoutCancellationException || it is ErrnoException && it.errno == OsConstants.EPERM || multicast && it is UnknownHostException }
        // A sign-in that ran out of time got through to the server.
        if (!silent || chain(e).any { it is SignInRefused } || Address.isTailnet(host)) return e
        val blocked = withContext(Dispatchers.IO) {
            runCatching {
                denied() && around().let { at -> if (multicast) at.lan else InetAddress.getAllByName(host).any { isLocal(it, at) } }
            }.getOrDefault(false)
        }
        return if (blocked) LocalNetworkBlocked(host, e) else e
    }

    internal companion object {
        /** Manifest.permission has this name since API 37. */
        private const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

        // Android's list has 100.64.0.0/10 too. Here that's a tailnet, and the way there is a VPN or the built-in node. For
        // IPv6 it only names link-local addresses, and otherwise goes by what's directly on the network.
        private val ranges by lazy {
            listOf("10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16, "169.254.0.0" to 16, "fe80::" to 10).map { (a, bits) -> Prefix(InetAddress.getByName(a), bits) }
        }

        fun isLocal(a: InetAddress, at: Surroundings) =
            at.lan && !a.isLoopbackAddress && at.tunnelled.none { a in it } && (ranges.any { a in it } || at.own.any { a in it })

        /** SSH wraps what happened. A chain of causes can also lead back to itself. */
        private fun chain(e: Throwable) = generateSequence(e) { it.cause }.take(8)

        /** Android gives the permission by itself to an app made for 16 or older, and lists it as requested. It can be taken away. */
        private fun denied(context: Context): Boolean = Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED &&
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().contains(PERMISSION)

        private fun around(context: Context): Surroundings {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val network = manager.activeNetwork
            val can = manager.getNetworkCapabilities(network) ?: return Surroundings(lan = false)
            val link = manager.getLinkProperties(network)
            val vpn = can.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            return Surroundings(
                // A VPN has the transport of the network under it as well.
                lan = can.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || can.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                own = if (vpn) emptyList() else link?.linkAddresses.orEmpty().map { Prefix(it.address, it.prefixLength) },
                tunnelled = if (vpn) link?.routes.orEmpty().map { Prefix(it.destination.address, it.destination.prefixLength) } else emptyList(),
            )
        }
    }
}
