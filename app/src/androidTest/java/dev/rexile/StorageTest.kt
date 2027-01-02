package dev.rexile

import android.content.Context
import android.content.ContextWrapper
import android.provider.MediaStore
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import dev.rexile.core.IncomingFile
import dev.rexile.data.AppStore
import dev.rexile.data.DEVICE_KEY
import dev.rexile.data.FIRST_KEY
import dev.rexile.data.Host
import dev.rexile.data.JsonStore
import dev.rexile.data.SecretBox
import dev.rexile.data.SshOptions
import dev.rexile.data.TextInput
import dev.rexile.data.using
import dev.rexile.net.SshLink
import dev.rexile.ui.saveToDownloads
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Encoder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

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

    @Test fun keyboardChoicesStay() = runBlocking {
        val root = File(context.cacheDir, UUID.randomUUID().toString())
        val app = object : ContextWrapper(context) { override fun getFilesDir() = root }
        val file = File(root, "store/settings.json")
        try {
            // As saved by a version that didn't have it.
            file.parentFile!!.mkdirs()
            file.writeText("""{"defaults":3,"onboardingComplete":true,"keepKeyboardOpen":false}""")
            val store = AppStore(app)
            assertFalse(store.settings.value.hideKeyboardAfterSend)
            assertFalse(store.settings.value.returnStartsLine)
            assertFalse(store.settings.value.hideKeyBar)
            assertFalse(store.settings.value.holdToInterrupt)
            assertEquals(TextInput.Autocorrect, store.settings.value.textInput)
            store.updateSettings { it.withTextInput(TextInput.Literal).copy(hideKeyboardAfterSend = true, returnStartsLine = true, hideKeyBar = true, holdToInterrupt = true) }
            file.awaitSaved { it.contains("\"hideKeyboardAfterSend\":true") && it.contains("\"returnStartsLine\":true") && it.contains("\"hideKeyBar\":true") && it.contains("\"holdToInterrupt\":true") }
            val again = AppStore(app).settings.value
            assertEquals(TextInput.Literal, again.textInput)
            assertTrue(again.hideKeyboardAfterSend && again.returnStartsLine && again.hideKeyBar && again.holdToInterrupt)
            assertFalse(again.keepKeyboardOpen)
        } finally {
            root.deleteRecursively()
        }
        Unit
    }

    @Test fun keepingTheScreenOnIsAChoiceThatStays() = runBlocking {
        val root = File(context.cacheDir, UUID.randomUUID().toString())
        val app = object : ContextWrapper(context) { override fun getFilesDir() = root }
        val file = File(root, "store/settings.json")
        try {
            // As saved by a version that didn't have it.
            file.parentFile!!.mkdirs()
            file.writeText("""{"defaults":3,"onboardingComplete":true}""")
            val store = AppStore(app)
            assertFalse(store.settings.value.keepScreenOn)
            assertEquals(15, store.settings.value.screenOnMinutes)
            store.updateSettings { it.copy(keepScreenOn = true, screenOnMinutes = 5) }
            file.awaitSaved { it.contains("\"screenOnMinutes\":5") }
            val again = AppStore(app).settings.value
            assertTrue(again.keepScreenOn)
            assertEquals(5, again.screenOnMinutes)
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
            // What Android 10 leaves of an interrupted write, under a name that no writer uses. The first save above
            // can still be closing test.json, and that ends by deleting its .bak.
            val interrupted = File(root, "interrupted.json")
            file.copyTo(File(root, "interrupted.json.bak"))
            assertEquals("first", JsonStore(interrupted, "", scope) { String.serializer() }.value)
            assertTrue(interrupted.isFile)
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

    // ---- SSH keys ----

    /** A key that opens nothing, made for one test. */
    private fun throwawayKey(passphrase: String? = null): String = ByteArrayOutputStream().also { out ->
        KeyPair.genKeyPair(JSch(), KeyPair.ECDSA, 256).run { if (passphrase == null) writePrivateKey(out) else writePrivateKey(out, passphrase.encodeToByteArray()) }
    }.toString().trim() + "\n"

    /** Runs [test] on the files that a version with a single imported key left behind. */
    private fun oldInstall(secrets: Map<String, String>, test: suspend (File, () -> AppStore) -> Unit) = runBlocking {
        val root = File(context.cacheDir, UUID.randomUUID().toString())
        val app = object : ContextWrapper(context) { override fun getFilesDir() = root }
        val dir = File(root, "store").apply { mkdirs() }
        File(dir, "settings.json").writeText("""{"defaults":3,"onboardingComplete":true,"setupFinished":true}""")
        File(dir, "secrets.json").writeText(secrets.entries.joinToString(",", "{", "}") { "\"${it.key}\":\"${it.value}\"" })
        File(dir, "hosts.json").writeText(
            """[{"id":"a","name":"Studio","addresses":["ssh://you@studio"],"ssh":{"jumps":["you@bastion"],"proxy":"None","proxyAddress":"","proxyUser":"","useKey":true}},
                {"id":"b","name":"Server","addresses":["ssh://you@server"],"ssh":{"jumps":[],"useKey":false}},
                {"id":"c","name":"Web","addresses":["https://web.example"],"ssh":{"jumps":[],"useKey":true}}]""",
        )
        try {
            test(dir) { AppStore(app) }
        } finally {
            dir.setWritable(true)
            root.deleteRecursively()
        }
        Unit
    }

    private fun AppStore.host(id: String) = hosts.value.single { it.id == id }

    @Test fun theOldImportedKeyJoinsTheLibraryWithoutMoving() {
        val pem = throwawayKey("open sesame")
        val line = SshLink.inspectKey(pem, "open sesame")
        val secrets = mapOf("ssh-key" to SecretBox.seal(pem), "ssh-passphrase" to SecretBox.seal("open sesame"), "ssh-password:b" to SecretBox.seal("hunter2"))
        oldInstall(secrets) { dir, start ->
            val before = File(dir, "secrets.json").readText()
            val store = start()
            // Signing in doesn't wait for the library, so an update that stops right here changes nothing.
            assertEquals(listOf(DEVICE_KEY, FIRST_KEY), store.keysFor(store.host("a").ssh))
            assertEquals(pem to "open sesame", store.privateKey(FIRST_KEY))
            assertEquals(emptyList<String>(), store.keysFor(store.host("b").ssh))
            assertEquals(emptySet<String>(), store.readKeys())
            val list = File(dir, "ssh_keys.json")
            list.awaitSaved { line in it }
            assertFalse("The list has a secret", list.readText().let { "PRIVATE" in it || "sesame" in it })
            // Again, and after a restart, it finds nothing more to do.
            for (s in listOf(store, start())) {
                s.readKeys()
                assertEquals(listOf(FIRST_KEY to line), s.sshKeys.value.map { it.id to it.publicKey })
                assertEquals(listOf("a"), s.hosts.value.using(FIRST_KEY).map { it.id })
            }
            // An older version still finds its key, in the same place.
            assertEquals(before, File(dir, "secrets.json").readText())
            // A host that comes later only gets the key if someone says so.
            store.putHost(Host(id = "d", name = "New", addresses = listOf("ssh://you@new")))
            assertEquals(listOf(DEVICE_KEY), store.keysFor(store.host("d").ssh))
        }
    }

    @Test fun keysOutliveFailedWritesAndALostList() {
        val pem = throwawayKey()
        oldInstall(mapOf("ssh-key" to SecretBox.seal(pem))) { dir, start ->
            val before = dir.list()!!.associateWith { File(dir, it).readText() }
            // Android 10 writes over a file that it can't move out of the way first.
            fun lock(on: Boolean) = assertTrue(dir.listFiles()!!.all { it.setWritable(!on) } && dir.setWritable(!on))
            lock(true)
            assertTrue("The directory still takes files", runCatching { File(dir, "probe").writeText("x") }.isFailure)
            val full = start()
            full.readKeys()
            val second = full.importKey("Work", throwawayKey(), "")
            full.putHost(full.host("a").run { copy(ssh = ssh.withKey(second.id, true)) })
            delay(4_500) // Both tries of every file.
            assertEquals(before, dir.list()!!.associateWith { File(dir, it).readText() })
            // What a restart finds is the old install, whole.
            assertEquals(pem to null, start().privateKey(FIRST_KEY))
            lock(false)
            val store = start()
            store.readKeys()
            val work = store.importKey("Work", throwawayKey(), "")
            store.putHost(store.host("a").run { copy(ssh = SshOptions().signingWith(listOf(work.id))) })
            File(dir, "secrets.json").awaitSaved { work.id in it }
            File(dir, "hosts.json").awaitSaved { work.id in it }
            val list = File(dir, "ssh_keys.json").also { f -> f.awaitSaved { work.id in it } }
            // The list was never written, or can't be read. The keys and what they're for don't depend on it.
            for (lose in listOf({ assertTrue(list.delete()) }, { list.writeText("{broken") })) {
                lose()
                val again = start()
                assertEquals(listOf(work.id), again.keysFor(again.host("a").ssh))
                assertNotNull(again.privateKey(work.id))
                assertEquals(emptySet<String>(), again.readKeys())
                assertEquals(setOf(FIRST_KEY, work.id), again.sshKeys.value.map { it.id }.toSet())
                assertEquals(work.publicKey, again.sshKeys.value.single { it.id == work.id }.publicKey)
                list.awaitSaved { work.id in it }
            }
        }
    }

    @Test fun aKeyThatCannotBeOpenedStaysAndDoesNotStopTheOthers() {
        // Sealed with a Keystore key that this device no longer has.
        val lost = Base64.encodeToString(ByteArray(64) { it.toByte() }, Base64.NO_WRAP)
        oldInstall(mapOf("ssh-key" to lost)) { dir, start ->
            val store = start()
            assertEquals(setOf(FIRST_KEY), store.readKeys())
            assertTrue(store.hasKey(FIRST_KEY))
            assertNull(store.privateKey(FIRST_KEY))
            val pem = throwawayKey()
            val work = store.importKey("Work", pem, "")
            assertEquals(pem to null, store.privateKey(work.id))
            File(dir, "secrets.json").awaitSaved { work.id in it && lost in it }
            // The entry fills itself in once the key opens again.
            store.setSecret("ssh-key", pem)
            assertEquals(emptySet<String>(), store.readKeys())
            assertTrue(store.sshKeys.value.all { it.publicKey == SshLink.inspectKey(pem, null) })
        }
    }

    @Test fun removingAKeyOnlyTouchesTheHostsThatUseIt() {
        val pem = throwawayKey()
        oldInstall(mapOf("ssh-key" to SecretBox.seal(pem))) { dir, start ->
            val store = start()
            store.readKeys()
            val work = store.importKey(" Work ", throwawayKey("pass"), "pass")
            assertEquals("Work", work.label)
            assertTrue(runCatching { store.importKey("Again", pem, "") }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { store.importKey("Wrong", throwawayKey("one"), "two") }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(2, store.sshKeys.value.size)
            store.putHost(store.host("b").run { copy(ssh = ssh.withKey(work.id, true)) })
            assertEquals(listOf("Server"), store.hosts.value.using(work.id).map { it.name })
            store.removeKey(FIRST_KEY)
            assertEquals(listOf(DEVICE_KEY), store.keysFor(store.host("a").ssh))
            assertEquals(listOf(work.id), store.keysFor(store.host("b").ssh))
            File(dir, "secrets.json").awaitSaved { work.id in it && "\"ssh-key\"" !in it }
            store.removeKey(work.id)
            File(dir, "secrets.json").awaitSaved { it == "{}" }
            File(dir, "ssh_keys.json").awaitSaved { it == "[]" }
            File(dir, "hosts.json").awaitSaved { work.id !in it && FIRST_KEY !in it }
            assertFalse(store.host("b").ssh.useKey)
        }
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
