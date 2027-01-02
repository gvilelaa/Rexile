package dev.rexile.core

import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val CHUNK = 32 * 1024
private const val MAX_QUEUED = 2L shl 20

/** A fast transfer may deliver thousands of chunks per second. Publish progress at most ten times
 * per second, with completion only after server acknowledgement and size checks. */
private class TransferProgress(private val report: (Float) -> Unit) {
    private var last = System.nanoTime() - 100_000_000L
    fun update(bytes: Long, total: Long) {
        val now = System.nanoTime()
        if (total <= 0 || now - last < 100_000_000L) return
        last = now
        report((bytes.toFloat() / total).coerceAtMost(0.99f))
    }
}

// OkHttp exposes queued bytes without a drain callback. Keep the first check quick,
// then back off only while the socket already has more than 2 MiB to send.
internal suspend inline fun waitForSendSpace(full: () -> Boolean) {
    var interval = 10L
    while (full()) {
        delay(interval)
        interval = minOf(100L, interval * 2)
    }
}

private suspend fun DataChannel.sendAll(input: InputStream, target: TerminalRecipient? = null, beforeSend: () -> Unit = {}, onSent: (Long) -> Unit) {
    val buf = ByteArray(CHUNK)
    var sent = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buf)
        if (n < 0) break
        if (n == 0) continue
        waitForSendSpace { queued > MAX_QUEUED && !closed.isCompleted }
        beforeSend()
        if (!send(buf.toByteString(0, n))) throw IOException("The connection dropped during the transfer.")
        sent += n
        onSent(sent)
    }
    // An empty message ends the input. The stream then closes with 1000 once all of it is in place.
    beforeSend()
    target?.beforeFinish()
    send(ByteString.EMPTY)
}

class UploadItem(val name: String, val size: Long, val open: () -> InputStream)

/** A composed message and all its files belong to the same process on the same connection. */
internal class TerminalRecipient(val hub: HostHub, val sessionId: String, val blockId: String) {
    private val link = hub.currentLink()
    val expected = hub.state.value.blocks[blockId]
    @Volatile var pathsMayBePresent = false
        private set

    fun checkedLink(): HostHub.LinkToken {
        val state = hub.state.value
        if (link == null || hub.currentLink() !== link || state.link != LinkState.Online) {
            throw IOException("The connection changed. Check the terminal before sending again.")
        }
        val pane = state.findBlock(blockId)
        if (pane?.first?.id != sessionId || pane.third.creator != TERMINAL || !sameRecipient(expected, state.blocks[blockId])) {
            throw IOException("The terminal changed. Check the prompt before sending again.")
        }
        return link
    }

    fun beforeFinish() {
        checkedLink()
        pathsMayBePresent = true
    }

    companion object {
        /** A task can advance while files upload. A different program or question needs another look. */
        fun sameRecipient(expected: BlockInfo?, now: BlockInfo?): Boolean {
            if (expected == null || now == null || expected.exited || now.exited || expected.process != now.process) return false
            fun BlockInfo.question() = status?.takeIf { it.state == ActivityState.Blocked }
            return expected.question() == now.question()
        }
    }
}

/** Uploads a batch. The server types the files' paths into the terminal once all have arrived. */
suspend fun HostHub.upload(sessionId: String, blockId: String, items: List<UploadItem>, progress: (Float) -> Unit = {}) =
    upload(sessionId, blockId, items, progress, target = null)

internal suspend fun HostHub.upload(sessionId: String, blockId: String, items: List<UploadItem>, progress: (Float) -> Unit, target: TerminalRecipient?) = withContext(Dispatchers.IO) {
    if (items.isEmpty()) return@withContext
    require(target == null || target.hub === this@upload && target.sessionId == sessionId && target.blockId == blockId)
    target?.checkedLink()
    ensureAttached(sessionId)
    if (renderer(blockId) != TERMINAL) throw IOException("Choose a shell for file transfers.")
    val batch = UUID.randomUUID().toString()
    val total = items.sumOf { it.size }.coerceAtLeast(1)
    val meter = TransferProgress(progress)
    var before = 0L
    items.forEachIndexed { i, item ->
        val args: JsonObjectBuilder.() -> Unit = {
            put("ref", "upload:${UUID.randomUUID()}")
            put("name", item.name)
            put("size", item.size)
            put("batch", batch)
            put("index", i)
            put("count", items.size)
        }
        val response = if (target == null) terminal(sessionId, blockId, "upload_begin", args = args)
            else callOnLink(target.checkedLink(), "$TERMINAL.upload_begin", HostHub.blockArgs(sessionId, blockId, buildJsonObject(args)))
        val ticket = response.str("ticket") ?: throw IOException("The server didn’t accept the upload.")
        target?.checkedLink()
        val r = route()
        target?.checkedLink()
        val (channel, _) = DataChannel.open(r, BYTES_PROTOCOL, Handshake.hello(ticket))
        try {
            target?.checkedLink()
            item.open().use { input -> channel.sendAll(input, target) { meter.update(before + it, total) } }
            val code = channel.closed.await()
            if (code != 1000) throw IOException("Couldn’t upload ${item.name} ($code). Try again.")
            target?.checkedLink()
        } finally {
            channel.drop()
        }
        before += item.size
    }
    progress(1f)
}

data class Downloaded(val file: File, val name: String, val path: String)

/** The destination owns the stream and must discard it if [writeTo] throws. */
internal class IncomingFile(val name: String, val path: String, val size: Long?, val writeTo: suspend (OutputStream) -> Unit) {
    suspend fun cache(dir: File): Downloaded {
        val folder = File(dir, UUID.randomUUID().toString())
        val out = File(folder, name)
        if (!folder.mkdirs()) throw IOException("Couldn’t prepare the download folder.")
        try {
            if (size != null && size > folder.usableSpace) throw IOException("There isn’t enough storage for this download.")
            out.outputStream().buffered(64 * 1024).use { writeTo(it) }
            return Downloaded(out, name, path)
        } catch (e: Throwable) {
            folder.deleteRecursively()
            throw e
        }
    }
}

internal suspend fun <T> HostHub.download(
    sessionId: String, blockId: String, path: String, progress: (Float) -> Unit = {}, save: suspend IncomingFile.() -> T,
): T = withContext(Dispatchers.IO) {
    ensureAttached(sessionId)
    if (renderer(blockId) != TERMINAL) throw IOException("Choose a shell for file transfers.")
    val r = terminal(sessionId, blockId, "download_begin") {
        put("ref", "download:${UUID.randomUUID()}")
        put("path", path)
    }
    val ticket = r.str("ticket") ?: throw IOException("The server didn’t open that file.")
    val name = (r.str("name") ?: "file").substringAfterLast('/').substringAfterLast('\\').ifEmpty { "file" }.let { if (it == "." || it == "..") "file" else it }
    val size = r.long("size")?.takeIf { it >= 0 }
    IncomingFile(name, r.str("path") ?: path, size) { receiveDownload(ticket, name, it, size, false, progress) }
        .save().also { progress(1f) }
}

// The filesystem API treats wildcards as patterns. Never let a single row select other files.
internal fun canArchive(path: String): Boolean {
    val clean = path.trimEnd('/')
    return clean.isNotEmpty() && clean.split('/').none { it == "." || it == ".." } && plainText(clean) == clean &&
        (clean.startsWith('/') || clean.getOrNull(1) == ':' && clean.getOrNull(2) == '/') &&
        clean.none { it in "*?[]\\" || it.isISOControl() }
}

/** Export a directory as supplied by Rex. Archive entries are never extracted on the phone. */
internal suspend fun <T> HostHub.downloadFolder(
    sessionId: String, blockId: String, path: String, progress: (Float) -> Unit = {}, save: suspend IncomingFile.() -> T,
): T = withContext(Dispatchers.IO) {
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
        if (r.int("roots") != 1) throw IOException("Choose a single folder.")
        val ticket = r.str("ticket") ?: throw IOException("The server didn’t open that folder.")
        val name = path.trimEnd('/').substringAfterLast('/') + ".tar"
        val size = r.long("size")
        IncomingFile(name, path, size) { receiveDownload(ticket, name, it, size, true, progress) }
            .save().also { progress(1f) }
    } finally {
        withContext(NonCancellable) {
            withTimeoutOrNull(3_000) {
                runCatching { call("block.close") { put("session_id", sessionId); put("block_id", id) } }.getOrNull()
            }
        }
    }
}

private suspend fun HostHub.receiveDownload(
    ticket: String, name: String, out: OutputStream, size: Long?, archive: Boolean, progress: (Float) -> Unit,
) {
    val (channel, _) = DataChannel.open(route(), BYTES_PROTOCOL, Handshake.hello(ticket))
    try {
        // Small downloads can close cleanly before we even send EOF.
        channel.send(ByteString.EMPTY)
        val meter = TransferProgress(progress)
        val trailer = if (archive) TarTrailer() else null
        var got = 0L
        for (b in channel.incoming) {
            currentCoroutineContext().ensureActive()
            got += b.size
            if (!archive && size != null && got > size) throw IOException("$name grew during the download. Try again.")
            trailer?.append(b)
            b.write(out)
            if (size != null) meter.update(got, size)
        }
        // A .tar includes headers and padding. Its declared size counts only the file contents.
        val incomplete = if (archive) got < (size ?: 0) || got < 1024 || got % 512 != 0L else size != null && got != size
        if (channel.closed.await() != 1000 || incomplete) throw IOException("The download of $name stopped early.")
        if (trailer != null && !trailer.valid()) throw IOException("The archive is incomplete.")
    } finally {
        channel.drop()
    }
}

/** Check the last two tar blocks even on a non-seekable destination. */
internal class TarTrailer {
    private val tail = ByteArray(1024)

    fun append(bytes: ByteString) {
        val n = minOf(tail.size, bytes.size)
        if (n < tail.size) tail.copyInto(tail, 0, n)
        bytes.copyInto(bytes.size - n, tail, tail.size - n, n)
    }

    fun valid() = tail.all { it == 0.toByte() }
}

/**
 * Each connection through a tunnel holds a thread while it reads from its local client. On the threads that everything else
 * shares, a page that keeps many open could leave none for the terminals.
 */
private val tunnels = Dispatchers.IO.limitedParallelism(128)

/**
 * Listens on this phone and carries each connection to a host and port as the
 * server sees them, like ssh -L. It works over any route, because it runs
 * through the Rex server itself.
 */
class PortForwarder(
    private val hub: HostHub,
    val remoteHost: String,
    val remotePort: Int,
    preferredLocal: Int,
    private val scope: CoroutineScope,
    loopback: InetAddress = InetAddress.getByName("127.0.0.1"),
    private val allowed: () -> Boolean = { true },
) {
    private val server: ServerSocket = run {
        require(loopback.isLoopbackAddress)
        try {
            ServerSocket(preferredLocal, 16, loopback)
        } catch (e: IOException) {
            if (preferredLocal == 0) throw e
            ServerSocket(0, 16, loopback)
        }
    }
    val authority: String = "${if (loopback.hostAddress == "127.0.0.1") "localhost" else loopback.hostAddress}:${server.localPort}"
    val localPort: Int get() = server.localPort
    val hostName: String get() = hub.host.name
    @Volatile private var tunnel: Pair<String, String>? = null
    private val lock = kotlinx.coroutines.sync.Mutex()
    private val clients = ConcurrentHashMap.newKeySet<Socket>()

    private val job: Job = scope.launch(tunnels) {
        try {
            while (isActive) {
                val s = server.accept()
                // Android may defer the cleanup timer while the phone sleeps.
                if (!allowed()) {
                    s.closeQuietly()
                    continue
                }
                clients += s
                launch {
                    try {
                        carry(s)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // A refused or interrupted client must not stop the listener.
                    }
                }.invokeOnCompletion {
                    clients.remove(s)
                    s.closeQuietly()
                }
            }
        } catch (_: IOException) {
        }
    }

    private suspend fun tunnelBlock(fresh: Boolean): Pair<String, String> {
        lock.lock()
        try {
            tunnel?.takeIf { !fresh }?.let { return it }
            val session = hub.state.value.order.firstOrNull() ?: throw RexException("not_found", "Open a session on this host to forward ports.")
            hub.ensureAttached(session)
            val block = hub.call("session.new_block") {
                put("session_id", session)
                put("flavor", TUNNEL_DIAL)
                putJsonObject("options") {
                    put("host", remoteHost)
                    put("port", remotePort)
                    put("client_address", "${server.inetAddress.hostAddress}:$localPort")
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

    // A read or a queue wait can span deep sleep. Check again at each handoff.
    private fun checkAccess() {
        if (!allowed()) throw IOException("Port forwarding expired.")
    }

    private suspend fun open(): DataChannel {
        repeat(2) { attempt ->
            try {
                checkAccess()
                val (session, block) = tunnelBlock(fresh = attempt > 0)
                hub.ensureAttached(session)
                val ticket = hub.ticket(session, block, "conn:${UUID.randomUUID()}", BYTES_PROTOCOL)
                val r = hub.route()
                checkAccess()
                return DataChannel.open(r, BYTES_PROTOCOL, Handshake.hello(ticket)).first
            } catch (e: RexException) {
                if (attempt > 0) throw e
            }
        }
        throw IOException("Couldn’t open the tunnel.")
    }

    private suspend fun carry(s: Socket) {
        s.tcpNoDelay = true
        val channel = open()
        try {
            coroutineScope {
                val sender = launch {
                    try {
                        channel.sendAll(s.getInputStream(), beforeSend = ::checkAccess) {}
                    } catch (_: IOException) {
                        if (isActive) channel.drop()
                    }
                }
                try {
                    val out = s.getOutputStream()
                    for (b in channel.incoming) {
                        // Empty ends just this direction. A client can still reply until the
                        // WebSocket closes or the forward is stopped.
                        checkAccess()
                        if (b.size == 0) s.shutdownOutput() else b.write(out)
                    }
                } finally {
                    // Close before coroutineScope joins the child. Cancellation alone cannot
                    // interrupt a blocking read on a local client that has stopped sending.
                    sender.cancel()
                    s.closeQuietly()
                }
            }
        } finally {
            if (allowed()) channel.finish() else channel.drop()
        }
    }

    private fun java.io.Closeable.closeQuietly() {
        try {
            close()
        } catch (_: IOException) {
        }
    }

    fun close() {
        if (server.isClosed) return
        server.closeQuietly()
        job.cancel()
        // Also unblocks an output write to a stalled client.
        clients.forEach { it.closeQuietly() }
        val (session, block) = tunnel ?: return
        hub.post("block.close") {
            put("session_id", session)
            put("block_id", block)
        }
    }
}

/** A process death can strand upload copies, photos or files passed to another app. Keep recent
 * shares available. Restrict cleanup to Rexile's own cache names, never the public Downloads. */
internal fun trimTransferCache(cache: File, now: Long) {
    val cutoff = now - 24 * 60 * 60 * 1000L
    fun File.stale() = lastModified() in 1 until cutoff
    cache.listFiles()?.forEach {
        if (it.name.startsWith("upload-") && it.extension == "tmp" && it.isFile && it.stale()) it.delete()
    }
    File(cache, "camera").listFiles()?.forEach {
        if ((it.name.startsWith("photo-") || it.name.startsWith("pasted-")) && it.isFile && it.stale()) it.delete()
    }
    File(cache, "downloads").listFiles()?.forEach { dir ->
        if (dir.isDirectory && dir.stale() && runCatching { UUID.fromString(dir.name) }.isSuccess) {
            dir.listFiles()?.forEach { if (it.isFile && it.stale()) it.delete() }
            dir.delete() // only succeeds if empty
        }
    }
}
