package dev.rexile.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

private const val CHUNK = 32 * 1024
private const val MAX_QUEUED = 2L shl 20

private suspend fun DataChannel.sendAll(input: InputStream, onSent: (Long) -> Unit) {
    val buf = ByteArray(CHUNK)
    var sent = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        if (n == 0) continue
        while (queued > MAX_QUEUED) delay(10)
        if (!send(buf.toByteString(0, n))) throw IOException("The connection dropped during the transfer.")
        sent += n
        onSent(sent)
    }
    // An empty message ends the input. The stream then closes with 1000 once all of it is in place.
    send(ByteString.EMPTY)
}

class UploadItem(val name: String, val size: Long, val open: () -> InputStream)

/** Uploads a batch. The server types the files' paths into the terminal once all have arrived. */
suspend fun HostHub.upload(sessionId: String, blockId: String, items: List<UploadItem>, progress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
    if (items.isEmpty()) return@withContext
    ensureAttached(sessionId)
    val batch = UUID.randomUUID().toString()
    val total = items.sumOf { it.size }.coerceAtLeast(1)
    var before = 0L
    items.forEachIndexed { i, item ->
        val ticket = terminal(sessionId, blockId, "upload_begin") {
            put("ref", "upload:${UUID.randomUUID()}")
            put("name", item.name)
            put("size", item.size)
            put("batch", batch)
            put("index", i)
            put("count", items.size)
        }.str("ticket") ?: throw IOException("The server didn't accept the upload.")
        val r = route()
        val (channel, _) = DataChannel.open(r.url, r.http, BYTES_PROTOCOL, Handshake.hello(ticket))
        try {
            item.open().use { input -> channel.sendAll(input) { progress(((before + it).toFloat() / total).coerceAtMost(1f)) } }
            val code = channel.closed.await()
            if (code != 1000) throw IOException("The upload of ${item.name} failed ($code).")
        } finally {
            channel.drop()
        }
        before += item.size
    }
}

data class Downloaded(val file: File, val name: String, val path: String)

suspend fun HostHub.download(sessionId: String, blockId: String, path: String, dir: File, progress: (Float) -> Unit = {}): Downloaded = withContext(Dispatchers.IO) {
    ensureAttached(sessionId)
    val r = terminal(sessionId, blockId, "download_begin") {
        put("ref", "download:${UUID.randomUUID()}")
        put("path", path)
    }
    val ticket = r.str("ticket") ?: throw IOException("The server didn't open that file.")
    val name = (r.str("name") ?: "file").substringAfterLast('/').substringAfterLast('\\').ifEmpty { "file" }.let { if (it == "." || it == "..") "file" else it }
    val size = (r.long("size") ?: 0).coerceAtLeast(1)
    val folder = File(dir, UUID.randomUUID().toString()).apply { mkdirs() }
    val out = File(folder, name)
    val route = route()
    val (channel, _) = DataChannel.open(route.url, route.http, BYTES_PROTOCOL, Handshake.hello(ticket))
    try {
        channel.send(ByteString.EMPTY)
        var got = 0L
        out.outputStream().use { o ->
            for (b in channel.incoming) {
                o.write(b)
                got += b.size
                progress((got.toFloat() / size).coerceAtMost(1f))
            }
        }
        if (channel.closed.await() != 1000) throw IOException("The download of $name stopped early.")
    } catch (e: Throwable) {
        folder.deleteRecursively()
        throw e
    } finally {
        channel.drop()
    }
    Downloaded(out, name, r.str("path") ?: path)
}

/**
 * Listens on this phone and carries each connection to a host and port as the
 * server sees them, like ssh -L. It works over any route, because it runs
 * through the Rex server itself.
 */
class PortForwarder(private val hub: HostHub, val remoteHost: String, val remotePort: Int, preferredLocal: Int, private val scope: CoroutineScope) {
    private val server: ServerSocket = runCatching { ServerSocket(preferredLocal, 16, InetAddress.getByName("127.0.0.1")) }
        .getOrElse { ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")) }
    val localPort: Int get() = server.localPort
    val hostName: String get() = hub.host.name
    private var tunnel: Pair<String, String>? = null
    private val lock = kotlinx.coroutines.sync.Mutex()

    private val job: Job = scope.launch(Dispatchers.IO) {
        try {
            while (true) {
                val s = server.accept()
                launch { runCatching { carry(s) }; runCatching { s.close() } }
            }
        } catch (_: IOException) {
        }
    }

    private suspend fun tunnelBlock(fresh: Boolean): Pair<String, String> {
        lock.lock()
        try {
            tunnel?.takeIf { !fresh }?.let { return it }
            val session = hub.state.value.order.firstOrNull() ?: throw RexException("not_found", "Port forwarding needs an open session on the host.")
            hub.ensureAttached(session)
            val block = hub.call("session.new_block") {
                put("session_id", session)
                put("flavor", TUNNEL_DIAL)
                putJsonObject("options") {
                    put("host", remoteHost)
                    put("port", remotePort)
                    put("client_address", "127.0.0.1:$localPort")
                }
                put("label", "Forward $remotePort")
            }.str("block_id").orEmpty()
            hub.call("session.own_block") {
                put("session_id", session)
                putJsonArray("block_ids") { add(block) }
            }
            return (session to block).also { tunnel = it }
        } finally {
            lock.unlock()
        }
    }

    private suspend fun open(): DataChannel {
        repeat(2) { attempt ->
            try {
                val (session, block) = tunnelBlock(fresh = attempt > 0)
                hub.ensureAttached(session)
                val ticket = hub.ticket(session, block, "conn:${UUID.randomUUID()}", BYTES_PROTOCOL)
                val r = hub.route()
                return DataChannel.open(r.url, r.http, BYTES_PROTOCOL, Handshake.hello(ticket)).first
            } catch (e: RexException) {
                if (attempt > 0) throw e
            }
        }
        throw IOException("Couldn't open the tunnel.")
    }

    private suspend fun carry(s: Socket) {
        s.tcpNoDelay = true
        val channel = open()
        try {
            kotlinx.coroutines.coroutineScope {
                launch { runCatching { channel.sendAll(s.getInputStream()) {} } }
                val out = s.getOutputStream()
                for (b in channel.incoming) {
                    if (b.isEmpty()) break
                    out.write(b)
                }
                runCatching { s.shutdownOutput() }
                // Unblocks the reader if the remote side finished first.
                runCatching { s.close() }
            }
        } finally {
            channel.finish()
        }
    }

    fun close() {
        runCatching { server.close() }
        job.cancel()
        val (session, block) = tunnel ?: return
        hub.post("block.close") {
            put("session_id", session)
            put("block_id", block)
        }
    }
}
