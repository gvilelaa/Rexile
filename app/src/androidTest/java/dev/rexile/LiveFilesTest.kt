package dev.rexile

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.KeyInput
import dev.rexile.core.LinkState
import dev.rexile.core.PortForwarder
import dev.rexile.core.listDir
import dev.rexile.core.newSession
import dev.rexile.core.TerminalRecipient
import dev.rexile.core.UploadItem
import dev.rexile.core.download
import dev.rexile.core.downloadFolder
import dev.rexile.core.upload
import dev.rexile.data.Host
import dev.rexile.term.TerminalView
import dev.rexile.ui.Answers
import dev.rexile.ui.saveToDownloads
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.add
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Uploads, downloads and port forwards. */
@RunWith(AndroidJUnit4::class)
class LiveFilesTest : LiveServer() {
    @Test fun listsFolders() = runBlocking {
        val (session, block) = hub.newSession("test", cwd = "/")
        made = session
        val l = hub.listDir(session, block, "/usr/", files = false)
        assertEquals("ok" to "/usr", l.status to l.path.trimEnd('/'))
        assertTrue("bin" in l.entries.map { it.name })
        val narrow = hub.listDir(session, block, "/usr/", files = true, prefix = "BI")
        assertTrue(narrow.entries.any { it.name == "bin" && !it.file })
        assertTrue(narrow.entries.all { it.name.startsWith("bi", ignoreCase = true) })
        assertTrue(!narrow.truncated)
        assertEquals("missing", hub.listDir(session, block, "/nowhere/", files = true).status)
    }

    @Test fun folderArchiveIncludesNestedAndHiddenFiles() = runBlocking {
        val t = open()
        val folder = "rexile-${java.util.UUID.randomUUID()}"
        val path = "/tmp/$folder"
        try {
            t.type("mkdir -p $path/sub && echo hidden-marker > $path/sub/.example && echo folder-ready\n")
            waitFor(t, "\nfolder-ready")
            val d = hub.downloadFolder(t.sessionId, t.blockId, path) { cache(context.cacheDir) }
            try {
                assertEquals("$folder.tar", d.name)
                val tar = d.file.readBytes()
                assertEquals(0, tar.size % 512)
                assertTrue(tar.takeLast(1024).all { it == 0.toByte() })
                val uri = hub.downloadFolder(t.sessionId, t.blockId, path) { saveToDownloads(context, "application/x-tar") }
                try {
                    val saved = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    assertTrue(saved.contentEquals(tar))
                } finally {
                    context.contentResolver.delete(uri, null, null)
                }
                val data = tar.toString(Charsets.ISO_8859_1)
                assertTrue("$folder/sub/.example" in data && "hidden-marker" in data)
            } finally {
                d.file.delete()
                d.file.parentFile?.delete()
            }
        } finally {
            t.type("rm -f $path/sub/.example; rmdir $path/sub $path; echo folder-clean\n")
            try { waitFor(t, "\nfolder-clean") } finally { t.close() }
        }
    }

    @Test fun composedFilesAndReturnStayOnTheOriginalConnection() = runBlocking {
        val t = open()
        try {
            withTimeout(5_000) { hub.state.first { it.blocks[t.blockId]?.process != null && it.findBlock(t.blockId) != null } }
            val target = TerminalRecipient(hub, t.sessionId, t.blockId)
            val body = "file".encodeToByteArray()
            val files = listOf(UploadItem("file.bin", body.size.toLong()) { body.inputStream() })
            hub.upload(t.sessionId, t.blockId, files, {}, target)
            assertTrue(target.pathsMayBePresent)
            waitFor(t, "file.bin")
            t.key(KeyInput.parse("ctrl+u")!!)
            Answers.say(target, "printf '%s%s' same- connection", enter = true, attachments = false)
            waitFor(t, "same-connection")

            val staged = TerminalRecipient(hub, t.sessionId, t.blockId)
            hub.restart()
            withTimeout(8_000) { hub.state.first { it.link == LinkState.Online } }
            val upload = runCatching { hub.upload(t.sessionId, t.blockId, files, {}, staged) }
            val enter = runCatching { Answers.say(staged, "", enter = true, attachments = true) }
            assertTrue(upload.exceptionOrNull() is IOException)
            assertTrue(!staged.pathsMayBePresent)
            assertTrue(enter.exceptionOrNull() is IOException)
        } finally {
            t.close()
        }
    }

    @Test fun movesFilesBothWays() = runBlocking {
        val t = open()
        val body = ByteArray(300_000) { (it * 7).toByte() }
        hub.upload(t.sessionId, t.blockId, listOf(UploadItem("up load.bin", body.size.toLong()) { body.inputStream() }))
        waitFor(t, "load.bin")
        t.key(KeyInput.parse("ctrl+u")!!)
        t.type("printf 'from-server' > dl-test.txt; echo wrote\n")
        waitFor(t, "\nwrote")
        val d = hub.download(t.sessionId, t.blockId, "dl-test.txt") { cache(context.cacheDir) }
        try {
            assertEquals("from-server", d.file.readText())
        } finally {
            d.file.delete()
            d.file.parentFile?.delete()
        }
        t.type("rm dl-test.txt\n")
        t.close()
    }

    @Test fun streamsLargeDownloadAndReportsCompletionOnce() = runBlocking {
        val t = open()
        val path = "/tmp/rexile-${java.util.UUID.randomUUID()}.bin"
        val size = 4 * 1024 * 1024 + 19
        try {
            t.type("yes Rexile | head -c $size > $path; echo made-file\n")
            waitFor(t, "\nmade-file")
            val progress = ArrayList<Float>()
            val start = System.nanoTime()
            val uri = hub.download(t.sessionId, t.blockId, path, { progress.add(it) }) {
                saveToDownloads(context, "application/octet-stream")
            }
            try {
                val millis = (System.nanoTime() - start) / 1_000_000
                Log.i("COST", "download ${size}B in ${millis}ms with ${progress.size} progress updates")
                assertEquals(1f, progress.last())
                assertTrue(progress.zipWithNext().all { (a, b) -> a in 0f..b && a < 1f })
                assertTrue(progress.size <= millis / 100 + 2)
                val pattern = "Rexile\n".encodeToByteArray()
                val buf = ByteArray(32 * 1024)
                var count = 0
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        for (i in 0 until n) {
                            if (buf[i] != pattern[(count + i) % pattern.size]) throw AssertionError("Wrong byte at ${count + i}")
                        }
                        count += n
                    }
                }
                assertEquals(size, count)
            } finally {
                context.contentResolver.delete(uri, null, null)
            }
        } finally {
            t.type("rm -f $path; echo removed-file\n")
            try { waitFor(t, "\nremoved-file") } finally { t.close() }
        }
    }

    @Test fun tunnelCanReplyAfterRemoteEof() = runBlocking {
        val t = open()
        val port = 18109
        val fwd = PortForwarder(hub, "127.0.0.1", port, 0, scope)
        try {
            t.type("python3 -c 'import socket; s=socket.create_server((\"127.0.0.1\",$port)); s.settimeout(10); " +
                "print(\"half-ready\"); c,_=s.accept(); c.settimeout(5); c.sendall(b\"!\"); c.shutdown(socket.SHUT_WR); " +
                "print(c.makefile().read())'\n")
            waitFor(t, "\nhalf-ready")
            withContext(Dispatchers.IO) {
                Socket("127.0.0.1", fwd.localPort).use { client ->
                    client.soTimeout = 4_000
                    assertEquals('!'.code, client.getInputStream().read())
                    assertEquals(-1, client.getInputStream().read())
                    client.getOutputStream().write("received-reply".encodeToByteArray())
                    client.shutdownOutput()
                }
            }
            waitFor(t, "\nreceived-reply")
        } finally {
            fwd.close()
            t.close()
        }
    }

    @Test fun slowForwardedReceiverGetsEveryByte() = runBlocking {
        val t = open()
        try {
            // Wait before reading so the sender can fill its queue. Echo after EOF to force
            // a full drain in each direction, including a final short chunk.
            t.type("python3 -c 'import socket, time; s=socket.create_server((\"127.0.0.1\",0)); " +
                "s.settimeout(15); print(\"slow-\"+\"port\",s.getsockname()[1]); c,_=s.accept(); " +
                "c.settimeout(15); time.sleep(1); data=c.makefile(\"rb\").read(); c.sendall(data); c.close()'\n")
            waitFor(t, "\nslow-port ")
            val port = text(t).substringAfter("\nslow-port ").substringBefore('\n').trim().toInt()
            val fwd = PortForwarder(hub, "127.0.0.1", port, 0, scope)
            try {
                withContext(Dispatchers.IO) {
                    Socket("127.0.0.1", fwd.localPort).use { client ->
                        client.soTimeout = 15_000
                        val pattern = java.util.Random(31)
                        val expected = ByteArray(32 * 1024)
                        val received = ByteArray(expected.size)
                        val output = client.getOutputStream()
                        repeat(256) {
                            pattern.nextBytes(expected)
                            output.write(expected)
                        }
                        output.write(7)
                        client.shutdownOutput()
                        pattern.setSeed(31)
                        val input = java.io.DataInputStream(client.getInputStream())
                        repeat(256) {
                            pattern.nextBytes(expected)
                            input.readFully(received)
                            assertTrue("Corrupt tunnel chunk $it", expected.contentEquals(received))
                        }
                        assertEquals(7, input.read())
                        assertEquals(-1, input.read())
                    }
                }
            } finally {
                fwd.close()
            }
        } finally {
            t.close()
        }
    }

    @Test fun expiryStopsAnAlreadyOpenForwardWithoutWaitingForTheTimer() = runBlocking {
        val t = open()
        val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
        val address = InetAddress.getByName("127.82.1.4")
        val fwd = PortForwarder(hub, "127.0.0.1", 18119, 0, scope, address) { allowed.get() }
        try {
            t.type("python3 -c 'import socket; s=socket.create_server((\"127.0.0.1\",18119)); print(\"expiry-ready\"); c,_=s.accept(); c.sendall(b\"!\"); c.sendall(c.recv(1))'\n")
            waitFor(t, "\nexpiry-ready")
            withContext(Dispatchers.IO) {
                Socket(address, fwd.localPort).use { client ->
                    client.soTimeout = 5000
                    assertEquals(33, client.getInputStream().read())
                    allowed.set(false)
                    try {
                        client.getOutputStream().write(65)
                        assertEquals(-1, client.getInputStream().read())
                    } catch (_: SocketException) {
                        // A TCP reset also closes the expired stream.
                    }
                }
            }
        } finally {
            fwd.close()
            t.close()
        }
    }

    @Test fun forwardsPorts() = runBlocking {
        val t = open()
        t.type("python3 -m http.server 18099 --bind 127.0.0.1\n")
        waitFor(t, "Serving HTTP")
        val fwd = PortForwarder(hub, "127.0.0.1", 18099, 0, scope)
        try {
            withContext(Dispatchers.IO) {
                val page = URL("http://127.0.0.1:${fwd.localPort}/").readText()
                assertTrue("Directory listing" in page)
                Socket("127.0.0.1", fwd.localPort).use { idle ->
                    idle.soTimeout = 3_000
                    idle.getOutputStream().write("GET / HTTP/1.0\r\n".encodeToByteArray())
                    delay(500) // keep a reader blocked with an incomplete HTTP request
                    fwd.close()
                    // TCP may reset if close wins the race with reading the incomplete request.
                    // A SocketTimeoutException still fails the test.
                    try {
                        assertEquals(-1, idle.getInputStream().read())
                    } catch (_: SocketException) {
                        // The peer reset the connection.
                    }
                }
            }
        } finally {
            fwd.close()
            t.key(KeyInput.parse("ctrl+c")!!)
            t.close()
        }
    }

    /** A picture from the keyboard goes to the server as a file, and its path is typed into the terminal. */
    @Test fun pastedPicturesAreUploaded() = runBlocking {
        val t = open()
        val file = java.io.File(context.cacheDir, "camera").apply { mkdirs() }.resolve("pasted-picture.png")
        file.outputStream().use { Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
        var got = emptyList<Uri>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = TerminalView(context)
            view.host = object : TerminalView.Host {
                override fun onPasteFiles(uris: List<Uri>, done: () -> Unit) { got = uris; done() }
            }
            view.attach(t)
            val info = EditorInfo()
            val input = requireNotNull(view.onCreateInputConnection(info))
            assertTrue(info.contentMimeTypes!!.contains("image/*"))
            assertTrue(input.commitContent(android.view.inputmethod.InputContentInfo(uri, android.content.ClipDescription("picture", arrayOf("image/png"))), 0, null))
        }
        assertEquals(listOf(uri), got)
        dev.rexile.ui.uploadAll(context, hub, t.sessionId, t.blockId, got) {}
        waitFor(t, "pasted-picture")
        t.close()
    }
}
