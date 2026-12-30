package dev.rexile

import android.content.Context
import android.content.ContextWrapper
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.rexile.core.IncomingFile
import dev.rexile.data.AppStore
import dev.rexile.data.JsonStore
import dev.rexile.ui.saveToDownloads
import kotlinx.coroutines.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Encoder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class StorageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    // On Android 10 the base file can disappear or show a partial write while AtomicFile holds
    // the old version in .bak. Opening another AtomicFile during that window rolls the write back.
    private suspend fun File.awaitSaved(expected: (String) -> Boolean) = withTimeout(6_000) {
        val backup = File(path + ".bak")
        val pending = File(path + ".new")
        while (true) {
            val text = try { readText() } catch (_: IOException) { null }
            if (text != null && expected(text) && !backup.exists() && !pending.exists()) break
            delay(50)
        }
    }

    @Test fun newInstallNeedsNoMigrationAndOldInstallsKeepTheirChoices() = runBlocking {
        val root = File(context.cacheDir, UUID.randomUUID().toString())
        val app = object : ContextWrapper(context) { override fun getFilesDir() = root }
        val file = File(root, "store/settings.json")
        try {
            val fresh = AppStore(app)
            assertFalse(fresh.settings.value.onboardingComplete)
            delay(400)
            assertFalse(file.exists())
            file.writeText("""{"defaults":1,"onboardingComplete":true,"darkTheme":"My Theme","autocorrect":false}""")
            val migrated = AppStore(app)
            file.awaitSaved { it.endsWith('}') && !it.contains("\"defaults\":1") }
            for (store in listOf(migrated, AppStore(app))) {
                val settings = store.settings.value
                assertTrue(settings.defaults >= 3 && settings.setupFinished)
                assertEquals("My Theme", settings.darkTheme)
                assertFalse(settings.followRex || settings.autocorrect)
            }
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    @Test fun hidingTheKeyboardIsAChoiceThatStays() = runBlocking {
        val root = File(context.cacheDir, UUID.randomUUID().toString())
        val app = object : ContextWrapper(context) { override fun getFilesDir() = root }
        val file = File(root, "store/settings.json")
        try {
            // As saved by a version that didn't have it.
            file.parentFile!!.mkdirs()
            file.writeText("""{"defaults":3,"onboardingComplete":true,"keepKeyboardOpen":false}""")
            val store = AppStore(app)
            assertFalse(store.settings.value.hideKeyboardAfterSend)
            store.updateSettings { it.copy(hideKeyboardAfterSend = true) }
            file.awaitSaved { it.contains("\"hideKeyboardAfterSend\":true") }
            val again = AppStore(app).settings.value
            assertTrue(again.hideKeyboardAfterSend)
            assertFalse(again.keepKeyboardOpen)
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    @Test fun continuousEditsCheckpointThenFlushTheLastChange() = runBlocking {
        val file = File(context.cacheDir, UUID.randomUUID().toString())
        val writes = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = JsonStore(file, "", scope) {
                object : KSerializer<String> by String.serializer() {
                    override fun serialize(encoder: Encoder, value: String) {
                        writes.incrementAndGet()
                        encoder.encodeString(value)
                    }
                }
            }
            repeat(28) { i ->
                store.update { "edit-$i" }
                delay(50)
            }
            assertTrue(file.isFile)
            file.awaitSaved { it == "\"edit-27\"" }
            assertTrue("Unexpected number of writes: ${writes.get()}", writes.get() in 2..3)
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test fun immediateUpdateAndTransientStorageFailure() = runBlocking {
        val root = File(context.cacheDir, UUID.randomUUID().toString())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // A file in place of the parent directory makes AtomicFile.startWrite fail.
            root.writeText("busy")
            val file = File(root, "test.json")
            val store = JsonStore(file, "", scope) { String.serializer() }
            store.update { "first" }
            delay(600)
            assertTrue(root.delete() && root.mkdir())
            file.awaitSaved { it == "\"first\"" }
            assertEquals("first", JsonStore(file, "", scope) { String.serializer() }.value)
            assertTrue(file.renameTo(File(root, "test.json.bak")))
            assertEquals("first", JsonStore(file, "", scope) { String.serializer() }.value)
            assertTrue(file.isFile)
            repeat(500) { i -> store.update { "changed $i" } }
            file.awaitSaved { it == "\"changed 499\"" }
            file.writeText("{broken")
            val fallback = JsonStore(file, "fallback", scope) { String.serializer() }
            assertEquals("fallback", fallback.value)
            fallback.update { "recovered" }
            file.awaitSaved { it == "\"recovered\"" }
            assertEquals("{broken", File(root, "test.json.bad").readText())
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
        Unit
    }

    @Test fun failedStreamingWriteKeepsLastCommitAndRetries() = runBlocking {
        val root = File(context.cacheDir, UUID.randomUUID().toString())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            assertTrue(root.mkdir())
            val file = File(root, "settings.json").apply { writeText("\"previous\"") }
            val attempted = CompletableDeferred<Unit>()
            val store = JsonStore(file, "", scope) {
                object : KSerializer<String> by String.serializer() {
                    override fun serialize(encoder: Encoder, value: String) {
                        encoder.encodeString(value)
                        if (attempted.complete(Unit)) throw IOException("simulated failure after data was written")
                    }
                }
            }
            val next = "x".repeat(128 * 1024)
            val expected = "\"$next\""
            store.update { next }
            withTimeout(3_000) { attempted.await() }
            file.awaitSaved { it == "\"previous\"" }
            file.awaitSaved { it == expected }
            assertEquals(listOf("settings.json"), root.list()!!.toList())
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
        Unit
    }

    @Suppress("DEPRECATION") // Also include pending entries on Android 10.
    private fun countDownloads(name: String): Int {
        val column = MediaStore.MediaColumns.DISPLAY_NAME
        val all = MediaStore.setIncludePending(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
        return context.contentResolver.query(all, arrayOf(column), "$column = ?", arrayOf(name), null)!!.use { it.count }
    }

    @Test fun cancelledDownloadDeletesEvenThePendingEntry() = runBlocking {
        val name = "rexile-${UUID.randomUUID()}.txt"
        val started = CompletableDeferred<Unit>()
        val transfer = IncomingFile(name, name, null) {
            it.write("partial".encodeToByteArray())
            started.complete(Unit)
            awaitCancellation()
        }
        val saving = launch { transfer.saveToDownloads(context, "text/plain") }
        try {
            withTimeout(5_000) { started.await() }
            assertEquals(1, countDownloads(name))
        } finally {
            saving.cancelAndJoin()
        }
        assertEquals(0, countDownloads(name))
    }

    @Test fun failedDownloadLeavesNeitherCacheNorPublicFile() = runBlocking {
        val name = "rexile-${UUID.randomUUID()}.txt"
        val transfer = IncomingFile(name, name, null) {
            it.write("partial".encodeToByteArray())
            throw IOException("simulated failure")
        }
        val root = File(context.cacheDir, UUID.randomUUID().toString())
        try {
            assertTrue(runCatching { transfer.cache(root) }.exceptionOrNull() is IOException)
            assertTrue(root.listFiles()!!.isEmpty())
            assertEquals("simulated failure", runCatching { transfer.saveToDownloads(context, "text/plain") }.exceptionOrNull()?.message)
            assertEquals(0, countDownloads(name))
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    @Test fun writesDirectlyToDownloadsAndRejectsAnImpossibleSize() = runBlocking {
        val resolver = context.contentResolver
        val name = "rexile-${UUID.randomUUID()}.txt"
        val huge = IncomingFile(name, name, Long.MAX_VALUE) { fail("Should not start the transfer") }
        assertTrue(runCatching { huge.saveToDownloads(context, "text/plain") }.exceptionOrNull() is IOException)
        val bytes = "A complete download".encodeToByteArray()
        val transfer = IncomingFile(name, name, bytes.size.toLong()) { it.write(bytes) }
        val uri = transfer.saveToDownloads(context, "text/plain")
        try {
            resolver.openInputStream(uri)!!.use { assertArrayEquals(bytes, it.readBytes()) }
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
