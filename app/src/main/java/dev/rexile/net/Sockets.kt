package dev.rexile.net

import okhttp3.Dns
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

data class SocksEndpoint(val address: InetSocketAddress, val user: String, val password: String)

/**
 * Hands host names to the socket instead of resolving them on the phone, where
 * a tailnet or SSH-side name means nothing. The placeholder address is never dialed.
 */
object RemoteDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        listOf(InetAddress.getByAddress(hostname, byteArrayOf(192.toByte(), 0, 2, 1)))
}

abstract class PlainSocketFactory : SocketFactory() {
    private fun no(): Nothing = throw UnsupportedOperationException("Only unconnected sockets are supported.")
    override fun createSocket(host: String?, port: Int) = no()
    override fun createSocket(host: String?, port: Int, l: InetAddress?, lp: Int) = no()
    override fun createSocket(host: InetAddress?, port: Int) = no()
    override fun createSocket(a: InetAddress?, port: Int, l: InetAddress?, lp: Int) = no()
}

/** Dials through a SOCKS5 proxy with a user name and password (RFC 1928 and 1929). */
class SocksSocketFactory(private val proxy: SocksEndpoint) : PlainSocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
        private var target: InetSocketAddress? = null

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val to = endpoint as InetSocketAddress
            super.connect(proxy.address, timeout)
            val before = soTimeout
            soTimeout = if (timeout > 0) timeout else 20_000
            handshake(to.hostString, to.port)
            soTimeout = before
            target = to
        }

        override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)
        override fun getInetAddress(): InetAddress? = target?.address ?: super.getInetAddress()

        private fun handshake(host: String, port: Int) {
            val input = DataInputStream(getInputStream())
            val out = getOutputStream()
            out.write(byteArrayOf(5, 1, 2))
            if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 2) throw IOException("The local Tailscale proxy refused the sign-in.")
            val u = proxy.user.encodeToByteArray()
            val p = proxy.password.encodeToByteArray()
            out.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
            input.readUnsignedByte()
            if (input.readUnsignedByte() != 0) throw IOException("The local Tailscale proxy refused the sign-in.")
            val h = host.encodeToByteArray()
            out.write(byteArrayOf(5, 1, 0, 3, h.size.toByte()) + h + byteArrayOf((port shr 8).toByte(), port.toByte()))
            input.readUnsignedByte()
            val reply = input.readUnsignedByte()
            input.readUnsignedByte()
            val skip = when (input.readUnsignedByte()) {
                1 -> 4
                4 -> 16
                else -> input.readUnsignedByte()
            }
            input.readFully(ByteArray(skip + 2))
            if (reply != 0) throw IOException("Tailscale couldn't reach $host:$port.")
        }
    }
}

/** Presents a pair of streams, such as an SSH channel, as a socket for OkHttp. */
class StreamSocketFactory(private val open: (timeoutMs: Int) -> Streams) : PlainSocketFactory() {
    class Streams(val input: InputStream, val output: OutputStream, val close: () -> Unit)

    override fun createSocket(): Socket = object : Socket() {
        @Volatile private var s: Streams? = null
        @Volatile private var done = false
        private var timeout = 0
        private var peer: InetSocketAddress? = null

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            peer = endpoint as InetSocketAddress
            s = open(if (timeout > 0) timeout else 15_000)
        }

        override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)
        private fun streams() = s ?: throw IOException("Not connected.")
        override fun getInputStream(): InputStream = streams().input
        override fun getOutputStream(): OutputStream = streams().output
        override fun isConnected() = s != null
        override fun isBound() = s != null
        override fun isClosed() = done
        override fun isInputShutdown() = done
        override fun isOutputShutdown() = done
        override fun getInetAddress(): InetAddress? = peer?.address
        override fun getPort(): Int = peer?.port ?: 0
        override fun getRemoteSocketAddress(): SocketAddress? = peer
        override fun setSoTimeout(t: Int) { timeout = t }
        override fun getSoTimeout() = timeout
        override fun setTcpNoDelay(on: Boolean) {}
        override fun close() {
            if (!done) {
                done = true
                s?.close?.invoke()
            }
        }
    }
}
