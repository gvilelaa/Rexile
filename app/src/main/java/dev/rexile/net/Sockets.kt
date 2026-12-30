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
import java.net.SocketException
import javax.net.SocketFactory

/** [failure] explains why the proxy couldn't reach a host and port. */
class SocksEndpoint(val address: InetSocketAddress, val user: String, val password: String, val failure: (String, Int) -> IOException)

/** The server is there, but the tailnet's own settings keep this phone away from it. */
class TailnetBlocked(message: String, /** Whether the access rules did it, rather than the server's own setting. */ val byRules: Boolean) : IOException(message)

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

/**
 * Sends every message at once. By default TCP holds a small one back while the last is still on its way, so a key typed
 * within a round trip of the one before would wait for that trip too.
 */
object PromptSocketFactory : PlainSocketFactory() {
    override fun createSocket(): Socket = Socket().apply { tcpNoDelay = true }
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
            if (reply != 0) throw proxy.failure(host, port)
        }
    }
}

/** Presents a pair of streams, such as an SSH channel, as a socket for OkHttp. */
class StreamSocketFactory(private val open: (timeoutMs: Int) -> Streams) : PlainSocketFactory() {
    class Streams(val input: InputStream, val output: OutputStream, val close: () -> Unit)

    override fun createSocket(): Socket = object : Socket() {
        // Settles whether an opened channel or a close came first. Never held while opening or releasing one.
        private val lock = Any()
        @Volatile private var s: Streams? = null
        @Volatile private var done = false
        private var timeout = 0
        private var peer: InetSocketAddress? = null

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            if (done) throw closed()
            peer = endpoint as InetSocketAddress
            val opened = open(if (timeout > 0) timeout else 15_000)
            val late = synchronized(lock) {
                if (!done) s = opened
                done
            }
            // The close found nothing to release, and nobody else knows about this channel.
            if (late) {
                opened.close()
                throw closed()
            }
        }

        override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)
        private fun closed() = SocketException("Socket closed")
        private fun streams() = if (done) throw closed() else s ?: throw IOException("Not connected.")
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
            val opened = synchronized(lock) {
                if (done) return
                done = true
                s
            }
            opened?.close?.invoke()
        }
    }
}
