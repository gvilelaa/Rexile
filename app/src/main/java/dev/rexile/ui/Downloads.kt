package dev.rexile.ui

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import android.view.DragEvent
import dev.rexile.core.IncomingFile
import dev.rexile.core.TERMINAL
import dev.rexile.core.plainText
import dev.rexile.term.TerminalView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Document providers can supply files much larger than memory. Allow cancellation between reads. */
internal suspend fun InputStream.copyCancellable(out: OutputStream) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = read(buffer)
        currentCoroutineContext().ensureActive()
        if (n < 0) break
        if (n > 0) out.write(buffer, 0, n)
    }
}

/** Keep Downloads visible and preserve the extension, even for long names from another filesystem. */
internal fun downloadName(name: String): String {
    val clean = buildString {
        for (c in plainText(name)) append(if (c in "/\\:*?\"<>|\u2028\u2029") '_' else c)
    }.trim { it == '.' || it.isWhitespace() }.ifEmpty { "download" }
    // Leave room for Android's duplicate suffix and never split a UTF-8 character.
    val limit = 240
    val bytes = clean.encodeToByteArray()
    if (bytes.size <= limit) return clean
    val extension = clean.substringAfterLast('.', "").takeIf { it.length in 1..20 }?.let { ".$it" }.orEmpty()
    val tail = "…$extension"
    var end = limit - tail.encodeToByteArray().size
    while (bytes[end].toInt() and 0xc0 == 0x80) end--
    return bytes.decodeToString(endIndex = end) + tail
}

/** Stream into a pending Downloads entry, publishing only after verification, without broad storage access or overwriting an existing file. */
internal suspend fun IncomingFile.saveToDownloads(context: Context, type: String): Uri = withContext(Dispatchers.IO) {
    // Downloads and the app's primary external directory share a volume. Ask Android about
    // reclaimable cache only on the slow path. Both calls can take seconds.
    val volume = context.getExternalFilesDir(null)
    if (size != null && volume != null && size > volume.usableSpace) {
        val storage = context.getSystemService(StorageManager::class.java)
        val id = storage.getUuidForPath(volume)
        if (size > storage.getAllocatableBytes(id)) throw IOException("There isn’t enough storage for this download.")
        storage.allocateBytes(id, size)
        currentCoroutineContext().ensureActive()
    }
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, downloadName(name))
        put(MediaStore.MediaColumns.MIME_TYPE, type)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    currentCoroutineContext().ensureActive()
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("Couldn’t create a file in Downloads.")
    try {
        val stream = resolver.openOutputStream(uri) ?: throw IOException("Couldn’t open the new file.")
        stream.buffered(64 * 1024).use { writeTo(it) }
        currentCoroutineContext().ensureActive()
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        if (resolver.update(uri, values, null, null) != 1) throw IOException("Couldn’t finish saving to Downloads.")
        uri
    } catch (e: Throwable) {
        runCatching { resolver.delete(uri, null, null) }.exceptionOrNull()?.let(e::addSuppressed)
        // A stream may have no declared length, or the space may have been taken by another app.
        if (e is IOException && (e.cause as? ErrnoException)?.errno == OsConstants.ENOSPC) {
            throw IOException("There isn’t enough storage for this download.", e)
        }
        throw e
    }
}

/** Only content URIs covered by Android's drag grant can be sent as files. */
internal fun ClipData.droppedFiles(): List<Uri>? {
    if (itemCount == 0) return null
    return (0 until itemCount).map { index ->
        getItemAt(index).uri?.takeIf { it.scheme == "content" } ?: return null
    }.distinct()
}

/** Send to the shell under the pointer, even when another pane has keyboard focus. */
internal fun TerminalView.acceptFileDrops(c: Controller) {
    val activity = c.context as? Activity ?: return
    setOnDragListener { view, event ->
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                val t = session() ?: return@setOnDragListener false
                t.hub.state.value.findBlock(t.blockId)?.third?.creator == TERMINAL
            }
            DragEvent.ACTION_DRAG_ENTERED -> {
                // An edge in the theme's own color around the pane that would take the files.
                val accent = c.graph.theme(c.graph.settings.value).accent
                val d = view.resources.displayMetrics.density
                view.foreground = GradientDrawable().apply { setColor(accent and 0xFFFFFF or 0x2E000000); setStroke((2.5f * d).toInt(), accent); cornerRadius = 12 * d }
                true
            }
            DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                view.foreground = null
                true
            }
            DragEvent.ACTION_DROP -> {
                view.foreground = null
                val t = session() ?: return@setOnDragListener false
                val pane = t.hub.state.value.findBlock(t.blockId)
                if (pane?.first?.id != t.sessionId || pane.third.creator != TERMINAL) return@setOnDragListener false
                val files = event.clipData?.droppedFiles() ?: return@setOnDragListener false
                val grant = try { activity.requestDragAndDropPermissions(event) } catch (_: SecurityException) { null }
                if (grant == null) {
                    c.toast("Can’t read the drop. Choose Insert File to send it.")
                    return@setOnDragListener false
                }
                c.sendFiles(t.hub, t.sessionId, t.blockId, files) { grant.release() }
                true
            }
            else -> true
        }
    }
}
