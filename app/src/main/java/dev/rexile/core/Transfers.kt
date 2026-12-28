package dev.rexile.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
        currentCoroutineContext().ensureActive()
        val n = input.read(buf)
        if (n < 0) break
        if (n == 0) continue
        while (queued > MAX_QUEUED && !closed.isCompleted) delay(10)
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
    if (renderer(blockId) != TERMINAL) throw IOException("Choose a shell for file transfers.")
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
        val (channel, _) = DataChannel.open(r, BYTES_PROTOCOL, Handshake.hello(ticket))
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
    if (renderer(blockId) != TERMINAL) throw IOException("Choose a shell for file transfers.")
    val r = terminal(sessionId, blockId, "download_begin") {
        put("ref", "download:${UUID.randomUUID()}")
        put("path", path)
    }
    val ticket = r.str("ticket") ?: throw IOException("The server didn't open that file.")
    val name = (r.str("name") ?: "file").substringAfterLast('/').substringAfterLast('\\').ifEmpty { "file" }.let { if (it == "." || it == "..") "file" else it }
    val size = r.long("size")?.takeIf { it >= 0 }
    receiveDownload(ticket, name, r.str("path") ?: path, dir, size, false, progress)
}

// The filesystem API treats wildcards as patterns. Never let a single row select other files.
internal fun canArchive(path: String): Boolean {
    val clean = path.trimEnd('/')
    return clean.isNotEmpty() && clean.split('/').none { it == "." || it == ".." } && plainText(clean) == clean &&
        (clean.startsWith('/') || clean.getOrNull(1) == ':' && clean.getOrNull(2) == '/') &&
        clean.none { it in "*?[]\\" || it.isISOControl() }
}

/** Export a directory as supplied by Rex. Archive entries are never extracted on the phone. */
suspend fun HostHub.downloadFolder(sessionId: String, blockId: String, path: String, dir: File, progress: (Float) -> Unit = {}): Downloaded = withContext(Dispatchers.IO) {
    ensureAttached(sessionId)
    val hostState = state.value
    val pane = hostState.findBlock(blockId)?.takeIf { it.first.id == sessionId }?.third
    if (pane == null || pane.hostId != hostState.serverHostId || !canArchive(path)) {
        throw IOException("Choose a folder on this server without wildcard characters.")
    }
    // Once creation is in flight, collect the id even if the user cancels so the finally can close it.
    val id = withContext(NonCancellable) {
        call("session.new_block") {
            put("session_id", sessionId)
            put("flavor", "com.superlogical.fs.fs")
            put("label", "Download folder")
        }.str("block_id") ?: throw IOException("Couldn’t start the folder download.")
    }
    try {
        currentCoroutineContext().ensureActive()
        val r = call("com.superlogical.fs.download_begin", 60_000) {
            put("session_id", sessionId)
            put("block_id", id)
            putJsonObject("args") {
                put("ref", "download:${UUID.randomUUID()}")
                putJsonArray("paths") { add(path) }
                put("recursive", true)
            }
        }
        if (r.int("roots") != 1) throw IOException("Expected a single folder.")
        val ticket = r.str("ticket") ?: throw IOException("The server didn’t open that folder.")
        val name = path.trimEnd('/').substringAfterLast('/') + ".tar"
        receiveDownload(ticket, name, path, dir, r.long("size"), true, progress)
    } finally {
        withContext(NonCancellable) {
            withTimeoutOrNull(3_000) {
                runCatching { call("block.close") { put("session_id", sessionId); put("block_id", id) } }.getOrNull()
            }
        }
    }
}

private suspend fun HostHub.receiveDownload(
    ticket: String, name: String, path: String, dir: File, size: Long?, archive: Boolean, progress: (Float) -> Unit,
): Downloaded {
    val folder = File(dir, UUID.randomUUID().toString())
    val out = File(folder, name)
    val (channel, _) = DataChannel.open(route(), BYTES_PROTOCOL, Handshake.hello(ticket))
    try {
        if (!folder.mkdirs()) throw IOException("Couldn’t prepare the download folder.")
        if (size != null && size > folder.usableSpace) throw IOException("There isn’t enough storage for this download.")
        // Small downloads can arrive and close cleanly before we even send EOF.
        // The close status and advertised size below decide whether all bytes arrived.
        channel.send(ByteString.EMPTY)
        var got = 0L
        out.outputStream().use { o ->
            for (b in channel.incoming) {
                currentCoroutineContext().ensureActive()
                got += b.size
                if (!archive && size != null && got > size) throw IOException("$name grew during the download. Try again.")
                o.write(b)
                if (size != null && size > 0) progress((got.toFloat() / size).coerceAtMost(0.99f))
            }
        }
        // A .tar includes headers and padding. Its declared size counts only the file contents.
        val incomplete = if (archive) got < (size ?: 0) || got < 1024 || got % 512 != 0L else size != null && got != size
        if (channel.closed.await() != 1000 || incomplete) throw IOException("The download of $name stopped early.")
        if (archive) java.io.RandomAccessFile(out, "r").use { input ->
            input.seek(got - 1024)
            val trailer = ByteArray(1024)
            input.readFully(trailer)
            if (trailer.any { it != 0.toByte() }) throw IOException("The archive is incomplete.")
        }
        progress(1f)
    } catch (e: Throwable) {
        folder.deleteRecursively()
        throw e
    } finally {
        channel.drop()
    }
    return Downloaded(out, name, path)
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
                return DataChannel.open(r, BYTES_PROTOCOL, Handshake.hello(ticket)).first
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
