package dev.rexile.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Enough for an agent, which scales a picture down before it looks at it. */
private const val LONG_SIDE = 2048

/** A long screenshot or a panorama keeps at least this across, or its text would be lost. */
private const val SHORT_SIDE = 1080

/** Below this, noise and the edges of letters start to show blocks. */
private const val QUALITY = 85

/** The most pixels to hold at once, at four bytes each. It leaves room for this on a phone with 4 GB. */
private const val MAX_DECODED = 16_000_000L

internal class JpegHeader(val width: Int, val height: Int, val progressive: Boolean)

/** Reads as far as the size of a JPEG. The bytes decide, because names and declared types can be wrong. */
internal fun jpegHeader(input: InputStream): JpegHeader? = try {
    val data = DataInputStream(input)
    if (data.readUnsignedShort() != 0xFFD8) null else frame(data)
} catch (_: EOFException) {
    null
}

private fun frame(data: DataInputStream): JpegHeader? {
    while (true) {
        if (data.readUnsignedByte() != 0xFF) return null
        var marker = data.readUnsignedByte()
        while (marker == 0xFF) marker = data.readUnsignedByte()
        val left = data.readUnsignedShort() - 2
        when (marker) {
            0xC0, 0xC1, 0xC2 -> {
                data.readUnsignedByte()
                val height = data.readUnsignedShort()
                val width = data.readUnsignedShort()
                return if (width > 0 && height > 0) JpegHeader(width, height, marker == 0xC2) else null
            }
            // The picture itself starts, or it's a rare kind that Android can't read.
            0xDA, 0xC3, in 0xC5..0xC7, in 0xC9..0xCB, in 0xCD..0xCF -> return null
        }
        data.pass(left.toLong())
    }
}

/** Skips [bytes]. A file can be skipped past its end without a word, so the last one is read. */
private fun DataInputStream.pass(bytes: Long) {
    var left = bytes
    while (left > 1) {
        val n = skip(left - 1)
        if (n <= 0) readUnsignedByte()
        left -= maxOf(n, 1)
    }
    if (left == 1L) readUnsignedByte()
}

internal class HeicHeader(val width: Int, val height: Int, val mirrored: Boolean)

/** The brands of a still photo in HEVC. Sequences, which move, and AVIF have others. */
private val HEIC = setOf("heic", "heix", "heim", "heis")

/** Reads as far as the description of a HEIC photo, or returns null for anything else. The bytes decide here too. */
internal fun heicHeader(input: InputStream): HeicHeader? = try {
    val data = DataInputStream(input)
    var known = false
    var header: HeicHeader? = null
    while (header == null) {
        val (type, left) = data.box()
        if (!known) {
            // A plain "mif1" names no codec, so then the other brands have to.
            if (type != "ftyp" || left !in 8..1024 || !heicBrands(ByteArray(left.toInt()).also(data::readFully))) return null
            known = true
        } else if (type == "meta") {
            // It lists some hundred tiles at most. The pictures themselves are elsewhere.
            if (left !in 4..1_000_000) return null
            header = heicSize(ByteBuffer.wrap(ByteArray(left.toInt()).also(data::readFully)).also { it.position(4) }) ?: return null
        } else {
            if (left < 0) return null
            data.pass(left)
        }
    }
    header
} catch (_: EOFException) {
    null
}

/** The type of the next box and how much is in it, less than nothing if it says it goes on to the end. */
private fun DataInputStream.box(): Pair<String, Long> {
    val size = readInt().toUInt().toLong()
    val type = String(ByteArray(4).also(::readFully), Charsets.ISO_8859_1)
    return type to if (size == 1L) readLong() - 16 else size - 8
}

/** Whether the pictures of a HEIC are all there. Android 13 decodes a small one that's cut short without a word, with black for the rest. */
internal fun wholeHeic(input: InputStream): Boolean = try {
    val data = DataInputStream(input)
    do {
        val (type, left) = data.box()
        data.pass(left)
    } while (type != "mdat")
    true
} catch (_: EOFException) {
    false
}

private fun heicBrands(ftyp: ByteArray): Boolean {
    val brands = String(ftyp, Charsets.ISO_8859_1).chunked(4)
    return brands[0] in HEIC || brands[0] == "mif1" && brands.drop(2).any { it in HEIC }
}

private fun heicSize(meta: ByteBuffer): HeicHeader? {
    val properties = meta.boxes()["iprp"]?.firstOrNull()?.boxes()?.get("ipco")?.firstOrNull()?.boxes() ?: return null
    // Tiles, previews and depth have sizes too, all smaller than the photo's.
    val (width, height) = properties["ispe"].orEmpty().filter { it.remaining() >= 12 }.map { it.getInt(it.position() + 4) to it.getInt(it.position() + 8) }
        .filter { (w, h) -> w > 0 && h > 0 }.maxByOrNull { (w, h) -> w.toLong() * h } ?: return null
    return HeicHeader(width, height, mirrored = "imir" in properties)
}

private fun ByteBuffer.boxes(): Map<String, List<ByteBuffer>> {
    val found = ArrayList<Pair<String, ByteBuffer>>()
    while (remaining() >= 8) {
        val size = getInt(position())
        if (size !in 8..remaining()) break
        val type = String(ByteArray(4) { get(position() + 4 + it) }, Charsets.ISO_8859_1)
        found += type to duplicate().also { it.limit(position() + size); it.position(position() + 8) }
        position(position() + size)
    }
    return found.groupBy({ it.first }, { it.second })
}

/** A JPEG copy of a photo: decoded at one [sample]th of its size, then scaled to [side] on the long side. */
internal class SmallerCopy(val sample: Int, val side: Int, val bytes: Long, val heic: Boolean = false)

/** How much of a photo's size a copy keeps. */
private fun scale(width: Int, height: Int) = minOf(1.0, maxOf(LONG_SIDE / maxOf(width, height).toDouble(), SHORT_SIDE / minOf(width, height).toDouble()))

/** What a smaller copy would be, or null where one isn't worth it. [SmallerCopy.bytes] is an estimate. */
internal fun smallerCopy(photo: JpegHeader, bytes: Long): SmallerCopy? {
    val long = maxOf(photo.width, photo.height)
    val pixels = photo.width.toLong() * photo.height
    val scale = scale(photo.width, photo.height)
    if (scale == 1.0) return null
    // The JPEG decoder averages pixels by itself in these steps. In others it only skips some, which frays text.
    // Landing on a step spares holding four times the pixels, so 12 megapixels become 2016 or 2000 wide and not 2048.
    val sample = listOf(8, 4, 2).firstOrNull { 1.0 / it >= scale * 0.95 } ?: 1
    val side = (long * minOf(scale, 1.0 / sample)).roundToInt()
    // A progressive one keeps all of itself in memory until the end, whatever the sample.
    if (pixels / (sample * sample) > MAX_DECODED || photo.progressive && pixels > MAX_DECODED) return null
    val left = pixels * (side.toDouble() / long) * (side.toDouble() / long)
    // What detailed pictures weigh at this quality. Soft ones come out at half of that.
    val about = (left * minOf(0.25, 1.2 * bytes / pixels)).toLong()
    return if (about <= bytes / 2 && bytes - about >= 1_000_000) SmallerCopy(sample, side, about) else null
}

/**
 * What a JPEG of a HEIC photo would be. Few programs open HEIC, so one of any size is worth it. It's null where Android
 * would need too much memory or, before 16, may ignore that the photo is mirrored.
 */
internal fun heicCopy(photo: HeicHeader, bytes: Long, sdk: Int): SmallerCopy? {
    if (photo.mirrored && sdk < 36) return null
    val long = maxOf(photo.width, photo.height)
    val pixels = photo.width.toLong() * photo.height
    val side = (long * scale(photo.width, photo.height)).roundToInt()
    // Android holds all of a HEIC beside what it makes of it, and a sample only skips pixels. So take one just for lack of room.
    val sample = listOf(1, 2).firstOrNull { long / it >= side && pixels + pixels / (it * it) <= 2 * MAX_DECODED } ?: return null
    val left = pixels * (side.toDouble() / long) * (side.toDouble() / long)
    // A JPEG takes about twice the bytes for the same picture.
    return SmallerCopy(sample, side, (left * minOf(0.25, 2.4 * bytes / pixels)).toLong(), heic = true)
}

/** A photo that's worth sending as a copy: a large one, or a HEIC. */
internal class LargePhoto(val bytes: Long, val copy: SmallerCopy)

/** Only the formats of cameras count. Screenshots, transparency and animations live in others, and all go as they are. */
internal fun largePhoto(context: Context, uri: Uri): LargePhoto? = try {
    inspectPhoto(context, uri)
} catch (_: Exception) {
    // Whatever is wrong with it, sending it will say.
    null
}

/** [largePhoto] for someone who chose smaller copies. A photo that can't be read must not pass for a small one. */
internal fun inspectPhoto(context: Context, uri: Uri): LargePhoto? {
    val resolver = context.contentResolver
    val type = resolver.getType(uri)
    // Opening a document can make its app download it, so ask only for what may be a photo.
    if (type != null && !type.startsWith("image/") && type != "application/octet-stream") return null
    return resolver.openAssetFileDescriptor(uri, "r")?.use { file ->
        val bytes = file.length.takeIf { it > 0 } ?: declaredSize(resolver, uri)
        if (bytes == null) return null
        val copy = file.createInputStream().buffered().use { input ->
            input.mark(1)
            val jpeg = input.read() == 0xFF
            input.reset()
            if (jpeg) jpegHeader(input)?.let { smallerCopy(it, bytes) } else heicHeader(input)?.let { heicCopy(it, bytes, Build.VERSION.SDK_INT) }
        }
        copy?.let { LargePhoto(bytes, it) }
    }
}

private fun declaredSize(resolver: ContentResolver, uri: Uri): Long? =
    resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

/** Making the copy failed. Nothing else goes out in its place, because the original may hold a location. */
internal class SmallerCopyException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The decoder can't be interrupted and needs a while on a slow phone. Stop waiting at once, and never run two together. */
private val decoding = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

/**
 * Writes a picture to [out] as an upright sRGB JPEG with nothing else in it: no location, camera details, embedded
 * preview or video. It fails on a picture that's cut short. [out] is deleted by the caller, also while this still runs.
 */
internal suspend fun writeJpeg(context: Context, uri: Uri, copy: SmallerCopy, name: String, out: File, onDecoded: () -> Unit = {}) {
    // Opened here, so that a late decoder can't bring back a file that was already deleted.
    val file = out.outputStream()
    val work = decoding.async {
        file.use {
            ensureActive()
            if (copy.heic && context.contentResolver.openInputStream(uri)?.buffered()?.use(::wholeHeic) != true) throw IOException("Some of the photo is missing.")
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            // It turns the picture by its EXIF orientation, and throws if some of it is missing.
            val decoded = ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(copy.sample)
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }
            ensureActive()
            onDecoded()
            val k = copy.side.toFloat() / maxOf(decoded.width, decoded.height)
            val scaled = if (k >= 1f) decoded else Bitmap.createScaledBitmap(decoded, (decoded.width * k).roundToInt().coerceAtLeast(1), (decoded.height * k).roundToInt().coerceAtLeast(1), true)
            if (scaled !== decoded) decoded.recycle()
            // The extra light of an HDR photo would double the file.
            if (Build.VERSION.SDK_INT >= 34) scaled.gainmap = null
            try {
                scaled.writeJpeg(it) { isActive }
            } finally {
                scaled.recycle()
            }
        }
    }
    try {
        work.await()
    } catch (e: CancellationException) {
        work.cancel()
        throw e
    } catch (e: Exception) {
        throw copyFailed(name, e)
    } catch (e: OutOfMemoryError) {
        throw copyFailed(name, e)
    }
}

internal fun copyFailed(name: String, e: Throwable) = SmallerCopyException(
    if (generateSequence(e) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }) "There isn’t enough storage on this device for a copy." else "This device couldn’t read $name to make a copy. Choose Original to send it.", e,
)

/** Android reports a failed write only as false. Keep the reason, and use the writes to stop early. */
internal fun Bitmap.writeJpeg(out: OutputStream, active: () -> Boolean) {
    var failure: IOException? = null
    val sink = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) = try {
            if (!active()) throw IOException("Stopped.")
            out.write(b, off, len)
        } catch (e: IOException) {
            failure = e
            throw e
        }
    }
    val done = compress(Bitmap.CompressFormat.JPEG, QUALITY, sink)
    failure?.let { throw it }
    if (!done) throw IOException("Couldn’t write the photo.")
}

/** The name for a JPEG copy of [name]. */
internal fun jpegName(name: String): String =
    if (name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg")) name else name.substringBeforeLast('.').ifEmpty { name } + ".jpg"

/** Photos on their way straight to a terminal, without a composer to choose in. Null for an answer means not to send them. */
internal class PhotoAsk(val photos: List<LargePhoto>, val files: Int, val problem: String?) {
    val answer = CompletableDeferred<Boolean?>()
}

/** Original or a copy, with what each one means for the size, the text and the location. One choice covers every photo. [brief] leaves room for a keyboard. */
@Composable
internal fun PhotoSize(photos: List<LargePhoto>, files: Int, smaller: Boolean, modifier: Modifier = Modifier, brief: Boolean = false, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val before = Formatter.formatShortFileSize(context, photos.sumOf { it.bytes })
    val after = Formatter.formatShortFileSize(context, photos.sumOf { it.copy.bytes })
    Column(modifier) {
        // A small HEIC can grow, and a mixed lot all comes out as JPEG.
        val heic = photos.any { it.copy.heic }
        Segments(listOf(false to "Original\n$before", true to "${if (heic) "JPEG" else "Smaller"}\nabout $after"), smaller, onChange)
        if (brief) return@Column
        val what = when {
            smaller -> "${if (heic) "Up to" else "About"} $LONG_SIDE pixels, without location or camera details. Fine print can blur."
            heic -> "Exactly as saved, with any location in it. Some programs can’t open HEIC."
            else -> "Exactly as saved, with any location in it."
        }
        Text(if (smaller && files > photos.size) "$what Other files stay as they are." else what, Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
    }
}
