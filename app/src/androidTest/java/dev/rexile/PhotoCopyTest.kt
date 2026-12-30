package dev.rexile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Gainmap
import android.graphics.Paint
import android.media.ExifInterface
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.HostHub
import dev.rexile.core.LinkState
import dev.rexile.core.StreamState
import dev.rexile.core.TerminalSession
import dev.rexile.core.download
import dev.rexile.data.Host
import dev.rexile.data.Settings
import dev.rexile.term.TerminalView
import dev.rexile.ui.Controller
import dev.rexile.ui.LargePhoto
import dev.rexile.ui.SmallerCopy
import dev.rexile.ui.SmallerCopyException
import dev.rexile.ui.copyFailed
import dev.rexile.ui.largePhoto
import dev.rexile.ui.uploadAll
import dev.rexile.ui.writeJpeg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.concurrent.thread
import kotlin.random.Random

/** JPEG copies of large and HEIC photos, made from pictures that this test draws itself. */
@RunWith(AndroidJUnit4::class)
class PhotoCopyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val args = InstrumentationRegistry.getArguments()

    // "camera" is where Rexile keeps its own photos, and what's in "downloads" counts as another app's file.
    private val camera = File(context.cacheDir, "camera").apply { mkdirs() }
    private val other = File(context.cacheDir, "downloads/photo-copy-test").apply { mkdirs() }
    private val corners = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)

    @Before @After fun clean() {
        listOf(other.listFiles(), camera.listFiles(), leftovers()).forEach { all -> all.orEmpty().forEach { it.deleteRecursively() } }
    }

    private fun leftovers() = context.cacheDir.listFiles { f -> f.name.startsWith("upload-") }.orEmpty()
    private fun uri(f: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)

    /** Red, green, blue and yellow from the top left on, with enough noise to weigh what a photo does. */
    private fun draw(w: Int, h: Int, noise: Boolean = true): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        val canvas = Canvas(b)
        val paint = Paint()
        for (i in 0..3) {
            paint.color = corners[i]
            val x = (i % 2) * w / 2f
            val y = (i / 2) * h / 2f
            canvas.drawRect(x, y, x + w / 2f, y + h / 2f, paint)
        }
        if (!noise) return@also
        val random = Random(1)
        val tile = Bitmap.createBitmap(IntArray(256 * 256) { Color.argb(60, random.nextInt(256), random.nextInt(256), random.nextInt(256)) }, 256, 256, Bitmap.Config.ARGB_8888)
        for (y in 0 until h step 256) for (x in 0 until w step 256) canvas.drawBitmap(tile, x.toFloat(), y.toFloat(), null)
    }

    private fun File.save(b: Bitmap, orientation: Int = ExifInterface.ORIENTATION_NORMAL, quality: Int = 90) = apply {
        outputStream().use { b.compress(if (extension == "png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, quality, it) }
        if (extension == "png") return@apply
        ExifInterface(path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, "$orientation")
            setAttribute(ExifInterface.TAG_MODEL, "Synthetic camera")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "10/1,30/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "S")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "20/1,15/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            saveAttributes()
        }
    }

    /** The details that a camera adds, without the JPEG around them. */
    private fun exif(orientation: Int): ByteArray {
        val jpeg = File(other, "exif.jpg").save(draw(16, 16, noise = false), orientation)
        val bytes = jpeg.readBytes().also { jpeg.delete() }
        // They follow the start of the file and the head of their own segment.
        val end = 4 + (bytes[4].toInt() and 0xFF shl 8) + (bytes[5].toInt() and 0xFF)
        return bytes.copyOfRange(12, end)
    }

    private fun File.saveHeic(w: Int, h: Int, turns: Int = 0, mirror: Int? = null) = apply {
        // Cameras write the orientation twice. Only the container's counts, and applying both would turn it too far.
        writeBytes(HeicFixture.photo(w, h, turns, mirror, exif(listOf(1, 8, 3, 6)[turns])))
    }

    private val readsHeic = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 512, 512)) != null

    private fun quadrants(b: Bitmap): List<Int> = listOf(1 to 1, 3 to 1, 1 to 3, 3 to 3).map { (x, y) ->
        val c = b.getPixel(b.width * x / 4, b.height * y / 4)
        corners.indexOfFirst { want -> listOf(Color.red(want) - Color.red(c), Color.green(want) - Color.green(c), Color.blue(want) - Color.blue(c)).all { kotlin.math.abs(it) < 130 } }
    }

    private fun assertBare(jpeg: ByteArray) {
        val exif = ExifInterface(jpeg.inputStream())
        assertTrue(!exif.getLatLong(FloatArray(2)))
        assertNull(exif.getAttribute(ExifInterface.TAG_MODEL))
        assertTrue(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) in 0..1)
        assertTrue("Synthetic" !in jpeg.toString(Charsets.ISO_8859_1))
    }

    @Test fun everyOrientationComesOutUpright() = runBlocking {
        val drawn = draw(1600, 1200, noise = false)
        // Which corner of the stored picture belongs at the top left, top right, bottom left and bottom right.
        val turns = mapOf(1 to listOf(0, 1, 2, 3), 2 to listOf(1, 0, 3, 2), 3 to listOf(3, 2, 1, 0), 4 to listOf(2, 3, 0, 1), 5 to listOf(0, 2, 1, 3), 6 to listOf(2, 0, 3, 1), 7 to listOf(3, 1, 2, 0), 8 to listOf(1, 3, 0, 2))
        for ((orientation, want) in turns) {
            val from = File(other, "turned-$orientation.jpg").save(drawn, orientation)
            for (copy in listOf(SmallerCopy(2, 800, 0), SmallerCopy(1, 1000, 0))) {
                val out = File.createTempFile("upload-", null, context.cacheDir)
                writeJpeg(context, uri(from), copy, from.name, out)
                val b = BitmapFactory.decodeFile(out.path)
                val short = copy.side * 3 / 4
                assertEquals("orientation $orientation", if (orientation < 5) copy.side to short else short to copy.side, b.width to b.height)
                assertEquals("orientation $orientation", want, quadrants(b))
                assertBare(out.readBytes())
                out.delete()
            }
        }
    }

    @Test fun aBrokenPhotoFailsAndLeavesNothing() = runBlocking {
        val whole = File(other, "whole.jpg").save(draw(4000, 3000))
        val cut = File(other, "cut.jpg").apply { writeBytes(whole.readBytes().let { it.copyOf(it.size * 2 / 3) }) }
        val photo = largePhoto(context, uri(cut))!!
        val out = File.createTempFile("upload-", null, context.cacheDir)
        val e = runCatching { writeJpeg(context, uri(cut), photo.copy, "cut.jpg", out) }.exceptionOrNull()
        assertTrue("$e", e is SmallerCopyException && "cut.jpg" in e.message!!)
        assertEquals(0, out.length())
        out.delete()
        Unit
    }

    @Test fun aFullDiskAndACancelStopTheWriting() {
        val b = draw(1200, 900)
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("write failed", ErrnoException("write", OsConstants.ENOSPC))
        }
        val e = runCatching { b.writeJpeg(full) { true } }.exceptionOrNull()
        assertEquals(OsConstants.ENOSPC, (e?.cause as? ErrnoException)?.errno)
        assertTrue("storage" in copyFailed("photo.jpg", e!!).message!!)
        var asked = 0
        assertTrue(runCatching { b.writeJpeg(java.io.ByteArrayOutputStream()) { ++asked < 3 } }.exceptionOrNull() is IOException)
        assertEquals(3, asked)
    }

    @Test fun anHdrPhotoLosesItsExtraLight() = runBlocking {
        assumeTrue("Gain maps came with Android 14", Build.VERSION.SDK_INT >= 34)
        val b = draw(1600, 1200)
        b.gainmap = Gainmap(draw(400, 300))
        val from = File(other, "hdr.jpg").save(b)
        assumeTrue("This device doesn't write them", BitmapFactory.decodeFile(from.path).hasGainmap())
        val out = File.createTempFile("upload-", null, context.cacheDir)
        writeJpeg(context, uri(from), SmallerCopy(2, 800, 0), from.name, out)
        assertTrue(!BitmapFactory.decodeFile(out.path).hasGainmap())
        out.delete()
        Unit
    }

    @Test fun aHeicPhotoBecomesAnUprightJpeg() = runBlocking {
        assumeTrue("No HEVC decoder", readsHeic)
        val turned = listOf(listOf(0, 1, 2, 3), listOf(1, 3, 0, 2), listOf(3, 2, 1, 0), listOf(2, 0, 3, 1)).withIndex().associate { (turns, want) -> (turns to null as Int?) to want }
        val mirrored = mapOf((0 to 0) to listOf(2, 3, 0, 1), (0 to 1) to listOf(1, 0, 3, 2), (1 to 1) to listOf(3, 1, 2, 0), (3 to 1) to listOf(0, 2, 1, 3))
        // A small one keeps its size, and a large one comes out like any other photo.
        for ((w, h, side) in listOf(Triple(1536, 1024, 1536), Triple(4096, 3072, 2048), Triple(5632, 4096, 2048))) for ((how, want) in turned + mirrored) {
            val (turns, mirror) = how
            if (w > 1536 && turns != 3) continue
            val from = File(other, "IMG_1.heic").saveHeic(w, h, turns, mirror)
            val photo = largePhoto(context, uri(from))
            if (mirror != null && Build.VERSION.SDK_INT < 36) { assertNull("Android may not mirror it", photo); continue }
            assertEquals(from.length(), photo!!.bytes)
            val out = File.createTempFile("upload-", null, context.cacheDir)
            writeJpeg(context, uri(from), photo.copy, from.name, out)
            val o = BitmapFactory.Options()
            val b = BitmapFactory.decodeFile(out.path, o)!!
            val short = side * h / w
            assertEquals("$w x $h, $how", if (turns % 2 == 0) side to short else short to side, b.width to b.height)
            assertEquals("$w x $h, $how", want, quadrants(b))
            assertEquals("image/jpeg", o.outMimeType)
            assertBare(out.readBytes())
            out.delete()
        }
    }

    @Test fun aBrokenHeicFailsAndLeavesNothing() = runBlocking {
        val whole = File(other, "whole.heic").saveHeic(4096, 3072).readBytes()
        val small = File(other, "small.heic").saveHeic(1536, 1024).readBytes()
        fun ByteArray.pictures() = toString(Charsets.ISO_8859_1).indexOf("mdat")
        val spoiled = whole.clone().also { it.fill(0x55, it.pictures() + 8, it.pictures() + 600) }
        // Android decodes small and large ones in different ways, and doesn't miss the same things.
        for (bytes in listOf(whole.copyOf(whole.pictures() + 200), small.copyOf(small.pictures() + 200), small.copyOf(small.size - 1), spoiled)) {
            val from = File(other, "cut.heic").apply { writeBytes(bytes) }
            val photo = largePhoto(context, uri(from))!!
            val out = File.createTempFile("upload-", null, context.cacheDir)
            val e = runCatching { writeJpeg(context, uri(from), photo.copy, from.name, out) }.exceptionOrNull()
            assertTrue("$e", e is SmallerCopyException && "cut.heic" in e.message!!)
            assertEquals(0, out.length())
            out.delete()
        }
        // Without its description there's nothing to offer, whatever the name says.
        for (bytes in listOf(whole.copyOf(300), ByteArray(0), "not a picture".toByteArray())) assertNull(largePhoto(context, uri(File(other, "cut.heic").apply { writeBytes(bytes) })))
    }

    // ---- With a server ----

    private val server = args.getString("rexServer") ?: "http://10.0.2.2:7399"
    private val graph = context.graph
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation

    private class App(val activity: android.app.Activity, val c: Controller, val hub: HostHub, val terminal: TerminalSession, val session: String, val block: String)

    private suspend fun <T> ui(f: () -> T) = withContext(Dispatchers.Main) { f() }

    /** The whole app on a shell, whose files go in a folder of their own on the server. */
    private fun withApp(run: suspend App.() -> Unit) = runBlocking {
        assumeTrue("Hosts of its own", graph.store.hosts.value.isEmpty())
        val before = graph.settings.value
        graph.store.updateSettings { Settings(onboardingComplete = true, opening = false, tipsRead = 100, defaults = 3) }
        val host = Host(name = "bench", addresses = listOf(server))
        graph.store.putHost(host)
        val activity = InstrumentationRegistry.getInstrumentation().startActivitySync(android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        var session = ""
        val hub = withTimeout(8_000) { graph.hubs.first { it.isNotEmpty() }.first() }
        try {
            assumeTrue("No Rex server at $server", withTimeoutOrNull(10_000) { hub.state.first { it.link == LinkState.Online } } != null)
            val c = withTimeout(5_000) { graph.activeWindow.first { it != null }!! }
            val made = hub.newSession("photos")
            session = made.first
            ui { c.open(hub, made.first, made.second) }
            val view = withTimeout(10_000) {
                var v: TerminalView? = null
                while (v == null) { v = ui { find(activity.window.decorView, made.second) }; delay(50) }
                v
            }
            val terminal = ui { view.session() }!!
            withTimeout(10_000) { terminal.state.first { it == StreamState.Live } }
            App(activity, c, hub, terminal, made.first, made.second).run()
        } finally {
            runCatching { if (session.isNotEmpty()) hub.closeSession(session) }
            ui { activity.finish() }
            graph.store.removeHost(host.id)
            graph.store.updateSettings { before }
        }
    }

    private fun find(v: android.view.View, block: String): TerminalView? = when {
        v is TerminalView && v.session()?.blockId == block -> v
        v is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it), block) }
        else -> null
    }

    private suspend fun App.screen() = hub.previewEnd(session, block, 9_000, "text").orEmpty()

    /** Runs [upload] with its paths going to cp, and reads back what the server has. The composer presses Return by itself. */
    private suspend fun App.received(returns: Boolean = false, upload: suspend () -> Unit): Map<String, ByteArray> {
        val dir = "/tmp/rexile-photos-${java.util.UUID.randomUUID()}"
        // Files with the same name get a number behind it here, because this puts them in one folder.
        terminal.type("mkdir $dir; cp --backup=numbered -t $dir ")
        upload()
        if (!returns) terminal.type("\n")
        terminal.type("ls $dir > $dir/list; echo copied-\$?\n")
        withTimeout(15_000) { while (Regex("(?m)^copied-\\d") !in screen()) delay(50) }
        suspend fun fetch(name: String): ByteArray = hub.download(session, block, "$dir/$name") { cache(context.cacheDir) }.let { d -> d.file.readBytes().also { d.file.parentFile!!.deleteRecursively() } }
        val got = fetch("list").decodeToString().lines().filter { it.isNotEmpty() && it != "list" }.associateWith { fetch(it) }
        terminal.type("clear; rm -r $dir; echo gone\n")
        withTimeout(10_000) { while (Regex("(?m)^gone") !in screen()) delay(50) }
        return got
    }

    @Test fun theServerGetsTheOriginalsOrUprightCopies() = withApp {
        val drawn = draw(4000, 3000)
        val lying = File(other, "lying.jpg").save(drawn)
        val standing = File(camera, "photo-1.jpg").save(drawn, ExifInterface.ORIENTATION_ROTATE_90)
        drawn.recycle()
        val clear = File(other, "clear.png").apply { val b = draw(2600, 2600); b.setHasAlpha(true); Canvas(b).drawColor(0, android.graphics.PorterDuff.Mode.CLEAR); Canvas(b).drawBitmap(draw(1300, 1300), 0f, 0f, null); save(b) }
        val small = File(other, "small.jpg").save(draw(1600, 1200))
        val notes = File(other, "notes.pdf").apply { writeText("%PDF-1.7\nnot really\n".repeat(80_000)) }
        val all = listOf(lying, standing, clear, small, notes)
        assertEquals(listOf(lying, standing), all.filter { largePhoto(context, uri(it)) != null })

        val originals = received { uploadAll(context, hub, session, block, all.map(::uri)) {} }
        assertEquals(all.map { it.name }.toSet(), originals.keys)
        for (f in all) assertArrayEquals(f.name, f.readBytes(), originals[f.name])
        assertTrue(ExifInterface(originals["lying.jpg"]!!.inputStream()).getLatLong(FloatArray(2)))

        val steps = ArrayList<Float>()
        val copies = received { uploadAll(context, hub, session, block, all.map(::uri), smaller = true, shrinking = { steps += it }) {} }
        assertEquals(all.map { it.name }.toSet(), copies.keys)
        for (f in listOf(clear, small, notes)) assertArrayEquals(f.name, f.readBytes(), copies[f.name])
        for ((f, size) in listOf(lying to (2000 to 1500), standing to (1500 to 2000))) {
            val bytes = copies[f.name]!!
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertEquals(f.name, size, b.width to b.height)
            assertEquals(f.name, if (f == lying) listOf(0, 1, 2, 3) else listOf(2, 0, 3, 1), quadrants(b))
            assertTrue("${bytes.size} of ${f.length()}", bytes.size < f.length() / 2)
            assertBare(bytes)
        }
        assertEquals(steps.sorted(), steps)
        assertTrue(steps.size == 4 && steps.last() < 1f)
        assertEquals(emptyList<File>(), leftovers().toList())
    }

    @Test fun heicPhotosArriveAsWhatTheirNamesSay() = withApp {
        assumeTrue("No HEVC decoder", readsHeic)
        val first = File(other, "IMG_1.heic").saveHeic(4096, 3072, turns = 3)
        val second = File(File(other, "more").apply { mkdirs() }, "IMG_1.heic").saveHeic(1536, 1024)
        // The bytes say what it is, and the copy has to fit whatever name it came with.
        val misnamed = File(other, "scan.jpg").saveHeic(1536, 1024)
        val third = File(other, "IMG_1.jpg").save(draw(1600, 1200))
        val all = listOf(first, second, third, misnamed)

        val originals = received { uploadAll(context, hub, session, block, all.map(::uri)) {} }
        assertEquals(setOf("IMG_1.heic", "IMG_1.heic.~1~", "IMG_1.jpg", "scan.jpg"), originals.keys)
        assertArrayEquals(first.readBytes(), originals["IMG_1.heic.~1~"])
        assertArrayEquals(second.readBytes(), originals["IMG_1.heic"])
        assertArrayEquals(misnamed.readBytes(), originals["scan.jpg"])

        val before = all.map { it.readBytes() }
        val copies = received { uploadAll(context, hub, session, block, all.map(::uri), smaller = true) {} }
        assertEquals(setOf("IMG_1.jpg", "IMG_1.jpg.~1~", "IMG_1.jpg.~2~", "scan.jpg"), copies.keys)
        assertArrayEquals(third.readBytes(), copies["IMG_1.jpg"])
        for ((name, size) in listOf("IMG_1.jpg.~1~" to (1536 to 2048), "IMG_1.jpg.~2~" to (1536 to 1024), "scan.jpg" to (1536 to 1024))) {
            val o = BitmapFactory.Options()
            val b = copies.getValue(name).let { BitmapFactory.decodeByteArray(it, 0, it.size, o) }
            assertEquals(name, "image/jpeg", o.outMimeType)
            assertEquals(name, size, b.width to b.height)
        }
        all.zip(before) { f, bytes -> assertArrayEquals(f.name, bytes, f.readBytes()) }
        assertEquals(emptyList<File>(), leftovers().toList())
    }

    @Test fun stoppingOrFailingSendsNothing() = withApp {
        val big = File(other, "big.jpg").save(draw(4000, 3000))
        val cut = File(other, "cut.jpg").apply { writeBytes(big.readBytes().let { it.copyOf(it.size * 2 / 3) }) }
        val e = runCatching { uploadAll(context, hub, session, block, listOf(uri(big), uri(cut)), smaller = true) {} }.exceptionOrNull()
        assertTrue("$e", e is SmallerCopyException)
        assertEquals(emptyList<File>(), leftovers().toList())

        // Stopped while the decoder is at work, it lets go at once and nothing comes back later.
        val started = java.util.concurrent.atomic.AtomicBoolean()
        for (photo in listOf(big, File(other, "big.heic").saveHeic(5632, 4096))) {
            started.set(false)
            val job = CoroutineScope(Dispatchers.Default).launch { uploadAll(context, hub, session, block, listOf(uri(photo)), smaller = true, shrinking = { started.set(true) }) {} }
            withTimeout(5_000) { while (!started.get()) delay(1) }
            delay(20)
            val at = SystemClock.elapsedRealtime()
            job.cancelAndJoin()
            val took = SystemClock.elapsedRealtime() - at
            Log.i("COST", "photo cancel ${photo.name} ${took}ms")
            assertTrue("$took ms", took < 250)
            assertEquals(emptyList<File>(), leftovers().toList())
            delay(2_500)
            assertEquals(emptyList<File>(), leftovers().toList())
        }
        assertTrue(".jpg" !in screen() && ".heic" !in screen())
    }

    @Test fun theChoiceIsThereForEveryWayIn() = withApp {
        val photo = File(other, "holiday.jpg").save(draw(4000, 3000))
        val drawing = File(other, "drawing.png").save(draw(1300, 1300))

        // In the composer, where the camera, the pickers, the clipboard and other apps lead.
        ui { c.shares = listOf(uri(drawing)) }
        delay(1_500)
        // A low window has no room for the files while the keyboard is up.
        if (seen("Remove drawing.png") == null) ui { activity.window.insetsController().hide(androidx.core.view.WindowInsetsCompat.Type.ime()) }
        await("Remove drawing.png")
        assertNull(seen("Smaller"))
        ui { c.shares = listOf(uri(photo)) }
        await("Smaller")
        await("Exactly as saved")
        capture("composer-original")
        tap("Smaller")
        await("without location")
        capture("composer-smaller")
        var got = received(returns = true) { tap("Send"); withTimeout(20_000) { while (seen("Remove holiday.jpg") != null || seen("Stop sending") != null) delay(50) } }
        assertEquals(2000, got.getValue("holiday.jpg").let { BitmapFactory.decodeByteArray(it, 0, it.size).width })
        assertArrayEquals(drawing.readBytes(), got["drawing.png"])

        // The next message starts with the original again.
        ui { c.shares = listOf(uri(photo)) }
        await("Exactly as saved")
        got = received(returns = true) { tap("Send"); withTimeout(20_000) { while (seen("Remove holiday.jpg") != null || seen("Stop sending") != null) delay(50) } }
        assertArrayEquals(photo.readBytes(), got["holiday.jpg"])

        // Straight to the terminal: pasted, dropped or from Insert Photo.
        var released = 0
        suspend fun straight(vararg files: File, answer: suspend () -> Unit) {
            val before = released
            ui { c.sendFiles(hub, session, block, files.map(::uri)) { released++ } }
            answer()
            withTimeout(20_000) { while (released == before) delay(20) }
        }
        got = received { straight(drawing) {} }
        assertArrayEquals(drawing.readBytes(), got["drawing.png"])
        got = received { straight(photo, drawing) { await("Send 2 files?"); capture("dialog-original"); tap("Send") } }
        assertArrayEquals(photo.readBytes(), got["holiday.jpg"])
        got = received { straight(photo, drawing) { tap("Smaller"); await("Other files stay"); capture("dialog-smaller"); tap("Send") } }
        assertEquals(2000, got.getValue("holiday.jpg").let { BitmapFactory.decodeByteArray(it, 0, it.size).width })
        assertArrayEquals(drawing.readBytes(), got["drawing.png"])
        assertEquals(emptyMap<String, ByteArray>(), received { terminal.type("/dev/null; true "); straight(photo) { tap("Cancel") } }.filterKeys { it != "null" })

        // A photo that can't be read asks again and says why. The original is still there to choose.
        val cut = File(other, "cut.jpg").apply { writeBytes(photo.readBytes().let { it.copyOf(it.size * 2 / 3) }) }
        got = received { straight(cut) { tap("Smaller"); tap("Send"); await("couldn’t read cut.jpg"); capture("dialog-failed"); tap("Send") } }
        assertArrayEquals(cut.readBytes(), got["cut.jpg"])
        assertEquals(emptyList<File>(), leftovers().toList())
    }

    @Test fun aHeicPhotoIsOfferedAsAJpeg() = withApp {
        assumeTrue("No HEVC decoder", readsHeic)
        // Room for the texts, which go while a keyboard is up in a low window.
        ui { activity.window.insetsController().hide(androidx.core.view.WindowInsetsCompat.Type.ime()) }
        // The last box is there to be skipped, and makes it weigh what a photo does.
        val small = File(other, "IMG_1.heic").saveHeic(1536, 1024).apply { appendBytes(java.nio.ByteBuffer.allocate(900_000).putInt(900_000).put("free".toByteArray()).array()) }
        ui { c.shares = listOf(uri(small)) }
        await("Some programs can’t open HEIC")
        assertNull(seen("Smaller"))
        capture("heic-original")
        tap("JPEG\nabout")
        await("without location")
        capture("heic-jpeg")
        var got = received(returns = true) { tap("Send"); withTimeout(20_000) { while (seen("Remove IMG_1.heic") != null || seen("Stop sending") != null) delay(50) } }
        assertEquals(setOf("IMG_1.jpg"), got.keys)

        // One choice for a mixed lot. What it doesn't cover arrives as it is.
        val photo = File(other, "holiday.jpg").save(draw(4000, 3000))
        val drawing = File(other, "drawing.png").save(draw(1300, 1300))
        val notes = File(other, "notes.txt").apply { writeText("not a picture") }
        val mixed = listOf(photo, small, drawing, notes)
        suspend fun straight(files: List<File>, answer: suspend () -> Unit) {
            val done = java.util.concurrent.atomic.AtomicBoolean()
            ui { c.sendFiles(hub, session, block, files.map(::uri)) { done.set(true) } }
            answer()
            withTimeout(30_000) { while (!done.get()) delay(20) }
        }
        got = received { straight(mixed) { await("Send 4 files?"); capture("mixed-original"); tap("Send") } }
        for (f in mixed) assertArrayEquals(f.name, f.readBytes(), got[f.name])
        got = received { straight(mixed) { tap("JPEG\nabout"); await("Other files stay"); capture("mixed-jpeg"); tap("Send") } }
        assertEquals(setOf("holiday.jpg", "IMG_1.jpg", "drawing.png", "notes.txt"), got.keys)
        for ((name, width) in listOf("holiday.jpg" to 2000, "IMG_1.jpg" to 1536)) assertEquals(name, width, got.getValue(name).let { BitmapFactory.decodeByteArray(it, 0, it.size).width })
        for (f in listOf(drawing, notes)) assertArrayEquals(f.name, f.readBytes(), got[f.name])

        // A damaged one asks again and says why. The original is still there to choose.
        val cut = File(other, "cut.heic").apply { writeBytes(small.readBytes().copyOf(1_500)) }
        got = received { straight(listOf(cut)) { tap("JPEG\nabout"); tap("Send"); await("couldn’t read cut.heic"); capture("heic-failed"); tap("Send") } }
        assertArrayEquals(cut.readBytes(), got["cut.heic"])
        assertEquals(emptyList<File>(), leftovers().toList())
    }

    private fun android.view.Window.insetsController() = androidx.core.view.WindowCompat.getInsetsController(this, decorView)

    private fun nodes(): List<android.view.accessibility.AccessibilityNodeInfo> {
        val all = ArrayList<android.view.accessibility.AccessibilityNodeInfo>()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?) { if (n == null) return; all += n; for (i in 0 until n.childCount) walk(n.getChild(i)) }
        // Setting the service info is what empties the cache on older versions.
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache() else automation.serviceInfo = automation.serviceInfo
        walk(automation.rootInActiveWindow)
        return all
    }

    private fun seen(text: String) = nodes().firstOrNull { n -> listOf(n.text, n.contentDescription).any { it != null && (it.toString() == text || text.length > 5 && text in it) } }
    private suspend fun await(text: String) = withTimeoutOrNull(10_000) { while (seen(text) == null) delay(50) } ?: throw AssertionError("$text isn't there: ${nodes().mapNotNull { it.text ?: it.contentDescription }}")
    private suspend fun tap(text: String) {
        await(text)
        var n = seen(text)
        while (n != null && !n.isClickable) n = n.parent
        assertTrue(text, n!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
    }

    private suspend fun capture(name: String) {
        if (args.getString("capturePhotos") != "true") return
        delay(700)
        val dark = context.resources.configuration.isNightModeActive()
        File(context.cacheDir, "shot-$name-${if (dark) "dark" else "light"}.png").outputStream().use { automation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun android.content.res.Configuration.isNightModeActive() = uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** Not a check: size, time and memory for photos put in the cache as measure-*. `measurePhotos=true` runs it. Before Android 16, a HEIC is held outside of the native heap. */
    @Test fun measuresPhotos() = runBlocking {
        assumeTrue("Only on request", args.getString("measurePhotos") == "true")
        for (f in context.cacheDir.listFiles { f -> f.name.startsWith("measure-") }!!.sortedBy { it.length() }) {
            val from = File(other, f.name).apply { f.copyTo(this, true) }
            val photo: LargePhoto = largePhoto(context, uri(from)) ?: continue.also { Log.i("COST", "photo ${f.name} isn't offered") }
            repeat(3) {
                Runtime.getRuntime().gc()
                delay(300)
                fun resident() = File("/proc/self/status").readLines().first { it.startsWith("VmRSS") }.filter(Char::isDigit).toLong() shr 10
                val before = Debug.getNativeHeapAllocatedSize()
                val held = resident()
                var peak = before
                var most = held
                var running = true
                val watcher = thread { while (running) { peak = maxOf(peak, Debug.getNativeHeapAllocatedSize()); most = maxOf(most, resident()); Thread.sleep(1) } }
                val out = File(context.cacheDir, "copy-${f.name}")
                val at = SystemClock.elapsedRealtime()
                var decoded = 0L
                writeJpeg(context, uri(from), photo.copy, f.name, out) { decoded = SystemClock.elapsedRealtime() - at }
                val took = SystemClock.elapsedRealtime() - at
                running = false
                watcher.join()
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true; BitmapFactory.decodeFile(out.path, this) }
                Log.i("COST", "photo ${f.name} ${f.length() / 1000}kB -> ${size.outWidth}x${size.outHeight} ${out.length() / 1000}kB (about ${photo.copy.bytes / 1000}), decoded in ${decoded}ms, all in ${took}ms, native +${(peak - before) shr 20}MiB, resident +${most - held}MiB")
            }
            from.delete()
        }
    }
}
