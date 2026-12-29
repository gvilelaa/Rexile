package dev.rexile.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.rexile.core.plainText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private val mediaPermissions = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun granted(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** A photo, or a video with its length. */
private class Shot(val uri: Uri, val video: Boolean, val ms: Long, val name: String)

/** The newest photos and videos that this app may see. */
private fun recent(context: Context): List<Shot> = runCatching {
    val table = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
    val type = MediaStore.Files.FileColumns.MEDIA_TYPE
    val query = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "$type IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})")
        putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_ADDED))
        putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
        putInt(ContentResolver.QUERY_ARG_LIMIT, 90)
    }
    val columns = arrayOf(MediaStore.MediaColumns._ID, type, MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.DISPLAY_NAME)
    context.contentResolver.query(table, columns, query, null)?.use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val video = rows.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val name = plainText(rows.getString(3).orEmpty()).ifEmpty { "Item ${rows.position + 1}" }
                add(Shot(ContentUris.withAppendedId(base, rows.getLong(0)), video, if (video) rows.getLong(2) else 0, name))
            }
        }
    }.orEmpty()
}.getOrDefault(emptyList())

/** A photo may just have slipped past the 90 newest. Check all absent MediaStore IDs in one query. */
private fun unavailablePhotos(context: Context, check: List<Uri>): Set<Uri> {
    val missing = check.associateBy { ContentUris.parseId(it) }.toMutableMap()
    val table = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
    val id = MediaStore.MediaColumns._ID
    val selection = "$id IN (${missing.keys.joinToString { "?" }})"
    val args = missing.keys.map { it.toString() }.toTypedArray()
    return try {
        context.contentResolver.query(table, arrayOf(id), selection, args, null)?.use { rows ->
            while (rows.moveToNext()) missing.remove(rows.getLong(0))
            missing.values.toSet()
        }.orEmpty()
    } catch (_: SecurityException) {
        check.toSet()
    } catch (_: Exception) {
        // A transient provider failure isn't evidence that an item was removed.
        emptySet()
    }
}

/** A screenshot from the last two minutes, if this app may see one. */
internal fun freshScreenshot(context: Context): Uri? = runCatching {
    val q = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DATE_ADDED} > ?")
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("%Screenshots%", (System.currentTimeMillis() / 1000 - 120).toString()))
        putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_ADDED))
        putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
        putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
    }
    context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID), q, null)?.use { if (it.moveToFirst()) ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0)) else null }
}.getOrNull()

/** Keeps a picture from the clipboard, whose own address may stop working before the message goes out. */
private suspend fun keepPasted(context: Context): Uri? = withContext(Dispatchers.IO) {
    try {
        val clip = context.getSystemService(ClipboardManager::class.java)
        val uri = clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri ?: return@withContext null
        if (uri.scheme != "content") return@withContext null
        val type = context.contentResolver.getType(uri)?.takeIf { it.startsWith("image/") } ?: return@withContext null
        val end = MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: "png"
        val file = File.createTempFile("pasted-", ".$end", File(context.cacheDir, "camera").apply { mkdirs() })
        try {
            context.contentResolver.openInputStream(uri)?.use { from -> file.outputStream().use { from.copyCancellable(it) } }
                ?: throw IOException("Couldn’t read this image.")
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/** Some devices have no camera app or document provider. Keep the selection available for another route. */
private inline fun launchPicker(failed: () -> Unit, open: () -> Unit) {
    try {
        open()
    } catch (_: ActivityNotFoundException) {
        failed()
    } catch (_: SecurityException) {
        failed()
    }
}

/** What can go along with a message: recent photos, one from the camera, the library or the clipboard, or any file. */
@Composable
fun AttachSheet(onClose: () -> Unit, onPicked: (List<Uri>) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val feel = LocalFeel.current
    var allowed by remember { mutableStateOf(mediaPermissions.any { granted(context, it) }) }
    var asked by rememberSaveable { mutableStateOf(false) }
    var resumed by remember { mutableIntStateOf(0) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    var chosen by rememberSaveable { mutableStateOf<List<Uri>>(emptyList()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var pasting by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { focus.clearFocus() }

    fun attach(list: List<Uri>) {
        if (list.isEmpty()) return
        onPicked(list)
        onClose()
    }
    fun picked(list: List<Uri>) {
        // Returning empty means the picker was cancelled. Leave previously checked items in place.
        if (list.isNotEmpty()) attach((chosen + list).distinct())
    }
    val library = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { picked(it) }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val uri = shot?.let(Uri::parse)
        shot = null
        if (taken && uri != null) picked(listOf(uri))
    }
    fun shoot() {
        problem = null
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        if (!dir.isDirectory) {
            problem = "Couldn’t prepare a photo. Check the space on this device."
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(dir, "photo-${System.currentTimeMillis()}.jpg"))
        shot = uri.toString()
        launchPicker({ shot = null; problem = "Couldn’t open the camera. Try Library or Files." }) { camera.launch(uri) }
    }
    // An app that declares the camera permission, as this one does to scan codes, must hold it to open the camera app.
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) shoot() else problem = "To take a photo, allow camera access in Android settings."
    }
    val askMedia = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        allowed = got.values.any { it }
        asked = true
    }
    LifecycleResumeEffect(Unit) {
        allowed = mediaPermissions.any { granted(context, it) }
        resumed++
        onPauseOrDispose {}
    }
    // The selected subset may change in Settings even when the permission itself stays granted.
    val photos by produceState<List<Shot>?>(null, allowed, resumed) {
        value = if (allowed) withContext(Dispatchers.IO) { recent(context) } else null
        if (chosen.isEmpty()) return@produceState
        val check = chosen - value.orEmpty().mapTo(HashSet()) { it.uri }
        if (check.isEmpty()) return@produceState
        val lost = if (!allowed) check.toSet() else withContext(Dispatchers.IO) { unavailablePhotos(context, check) }
        if (chosen.any { it in lost }) {
            chosen -= lost
            problem = "Some selected items are no longer available. Choose them again from Library."
        }
    }
    // From Android 14 someone can let an app see only the photos they pick.
    val some = allowed && Build.VERSION.SDK_INT >= 34 && !granted(context, Manifest.permission.READ_MEDIA_IMAGES) && !granted(context, Manifest.permission.READ_MEDIA_VIDEO)
    val pastes = remember(resumed) { context.getSystemService(ClipboardManager::class.java).primaryClipDescription?.hasMimeType("image/*") == true }

    RexSheet(onClose, "Add to message", scroll = false) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionTile("Library", Glyphs.Image, Modifier.weight(1f), enabled = !pasting) {
                problem = null
                launchPicker({ problem = "Couldn’t open the library. Try Files." }) {
                    library.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                }
            }
            ActionTile("Files", Glyphs.Clip, Modifier.weight(1f), enabled = !pasting) {
                problem = null
                launchPicker({ problem = "Couldn’t open Files. Try sharing the file from another app." }) { documents.launch(arrayOf("*/*")) }
            }
            if (pastes) ActionTile(if (pasting) "Pasting…" else "Paste image", Glyphs.Paste, Modifier.weight(1f), enabled = !pasting) {
                problem = null
                pasting = true
                scope.launch {
                    val uri = try { keepPasted(context) } finally { pasting = false }
                    if (uri != null) picked(listOf(uri)) else problem = "Couldn’t paste this image. Copy it again or use Library."
                }
            }
        }
        problem?.let {
            Text(it, Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = rx.danger)
        }
        Spacer(Modifier.height(12.dp))
        val list = photos
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxWidth().weight(1f, fill = false).clip(RoundedCornerShape(20.dp)), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item("camera") { CameraTile(!pasting) { if (granted(context, Manifest.permission.CAMERA)) shoot() else askCamera.launch(Manifest.permission.CAMERA) } }
            when {
                !allowed -> item("allow", { GridItemSpan((maxLineSpan - 1).coerceAtLeast(1)) }) {
                    // Android only asks twice. After that, the way there is through its settings.
                    val blocked = asked && (context.activity()?.let { a -> mediaPermissions.none { a.shouldShowRequestPermissionRationale(it) } } == true)
                    AllowPhotos(blocked) {
                        if (blocked) launchPicker({ problem = "Couldn’t open Android settings. Try Library." }) {
                            context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                        } else askMedia.launch(mediaPermissions)
                    }
                }
                list == null -> items(8) { Skeleton(Modifier.fillMaxWidth().aspectRatio(1f), 10.dp) }
                else -> {
                    if (list.isEmpty()) item("empty", { GridItemSpan((maxLineSpan - 1).coerceAtLeast(1)) }) {
                        Text("No recent photos or videos. Choose one from Library.", Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                    }
                    items(list, key = { it.uri.toString() }) { s ->
                        PhotoTile(s, chosen.indexOf(s.uri)) {
                            problem = null
                            if (s.uri in chosen) { feel(Feel.Off); chosen -= s.uri } else { feel(Feel.On); chosen += s.uri }
                        }
                    }
                    if (some) item("more", { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Rexile only sees the photos you picked for it.", Modifier.weight(1f).padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                            BigButton("Change", { askMedia.launch(mediaPermissions) }, height = 44.dp, main = false)
                        }
                    }
                }
            }
        }
        Reveal(chosen.isNotEmpty()) {
            // The count stays while the button leaves.
            var n by remember { mutableIntStateOf(1) }
            if (chosen.isNotEmpty()) n = chosen.size
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconTap(Glyphs.Eraser, "Clear selection", { feel(Feel.Off); chosen = emptyList() }, reach = 48.dp)
                BigButton("Attach $n", { attach(chosen) }, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, Glyphs.ArrowUp, enabled = chosen.isNotEmpty() && !pasting)
            }
        }
    }
}

internal fun Context.activity(): android.app.Activity? = generateSequence(this) { (it as? android.content.ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? android.app.Activity }

@Composable
private fun AllowPhotos(blocked: Boolean, onAsk: () -> Unit) = Column(Modifier.fillMaxWidth().heightIn(min = 104.dp).clip(RoundedCornerShape(10.dp)).background(rx.control).padding(14.dp), verticalArrangement = Arrangement.Center) {
    Text("Your latest photos can be here", style = MaterialTheme.typography.labelLarge)
    Text(if (blocked) "Android doesn’t ask again. Allow photos under Permissions." else "Only what you attach leaves this phone.", Modifier.padding(top = 2.dp, bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
    BigButton(if (blocked) "Open settings" else "Allow photos", onAsk, height = 44.dp)
}

/** The way to the camera, as its viewfinder. The corners close in on what's in the middle under a finger. */
@Composable
private fun CameraTile(enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val edge = Color.White.copy(alpha = 0.75f)
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).springy(source, 0.95f).clip(RoundedCornerShape(10.dp)).background(Brush.linearGradient(listOf(Color(0xFF39424F), Color(0xFF14181E)))).clickable(source, LocalIndication.current, enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Take a photo" }, contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().padding(13.dp).pressed(source, "finder") { k -> scaleX = 1f - 0.1f * k; scaleY = scaleX }) {
            val arm = 13.dp.toPx()
            val r = 6.dp.toPx()
            val path = Path()
            for (x in 0..1) for (y in 0..1) {
                val cx = x * size.width
                val cy = y * size.height
                val dx = if (x == 0) 1f else -1f
                val dy = if (y == 0) 1f else -1f
                path.moveTo(cx, cy + dy * arm)
                path.lineTo(cx, cy + dy * r)
                path.quadraticTo(cx, cy, cx + dx * r, cy)
                path.lineTo(cx + dx * arm, cy)
            }
            drawPath(path, edge, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        }
        Icon(Glyphs.Camera, null, Modifier.springy(source, 0.86f).size(26.dp), tint = Color.White)
    }
}

/** One of the recent photos. A chosen one draws back into its frame and says which it is in the row. */
@Composable
private fun PhotoTile(s: Shot, at: Int, onClick: () -> Unit) {
    val on = at >= 0
    var unavailable by remember(s.uri) { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val k = animateFloatAsState(if (on) 1f else 0f, moving(spring(0.7f, 620f)), label = "chosen")
    val tone = rx.accent
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(rx.control).toggleable(on, source, LocalIndication.current, role = Role.Checkbox) { onClick() }
            .semantics {
                contentDescription = if (s.video) "Video, ${s.name}, ${length(s.ms)}" else "Photo, ${s.name}"
                if (on) stateDescription = "Selected, number ${at + 1}"
            },
    ) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics {}.graphicsLayer { val v = 1f - 0.14f * k.value; scaleX = v; scaleY = v; shape = RoundedCornerShape(10.dp); clip = true }) {
            if (unavailable) Text(s.name, Modifier.align(Alignment.Center).padding(8.dp), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            else Picture(s.uri, 288) { unavailable = true }
            if (s.video) Row(Modifier.align(Alignment.BottomStart).padding(5.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyphs.Play, null, Modifier.size(9.dp), tint = Color.White)
                Text(length(s.ms), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
        Canvas(Modifier.fillMaxSize()) { if (k.value > 0f) drawRoundRect(tone, style = Stroke(5.dp.toPx() * k.value.coerceIn(0f, 1f)), cornerRadius = CornerRadius(10.dp.toPx())) }
        Box(Modifier.align(Alignment.TopEnd).padding(7.dp).pop(on, on).sizeIn(minWidth = 23.dp, minHeight = 23.dp).clip(CircleShape).background(if (on) rx.accent else Color.Black.copy(alpha = 0.3f)).border(1.5.dp, if (on) rx.accent else Color.White.copy(alpha = 0.85f), CircleShape).padding(horizontal = 4.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            if (on) Text("${at + 1}", style = MaterialTheme.typography.labelMedium, color = rx.onAccent)
        }
    }
}

private fun length(ms: Long): String = (ms / 1000).let { if (it >= 3600) "%d:%02d:%02d".format(it / 3600, it / 60 % 60, it % 60) else "%d:%02d".format(it / 60, it % 60) }

/** The picture of a photo or video, which comes in once it's read. */
@Composable
private fun Picture(uri: Uri, px: Int, modifier: Modifier = Modifier, onNone: () -> Unit = {}) {
    val context = LocalContext.current
    val picture by key(uri, px) {
        produceState<ImageBitmap?>(null) {
            value = withContext(Dispatchers.IO) { runCatching { context.contentResolver.loadThumbnail(uri, Size(px, px), null).asImageBitmap() }.getOrNull() }
            if (value == null) onNone()
        }
    }
    picture?.let { p -> Image(p, null, modifier.play(Unit, tween(200), first = true) { k -> alpha = k; scaleX = 1.06f - 0.06f * k; scaleY = scaleX }.fillMaxSize(), contentScale = ContentScale.Crop) }
}

@Composable
internal fun Thumbnail(uri: Uri, size: Dp = 104.dp, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(Modifier.size(size).springy(source, 0.92f).clip(RoundedCornerShape(10.dp)).background(rx.control).clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick).semantics { contentDescription = "Attach recent screenshot" }) { Picture(uri, 288) }
}

/** What's known about a file that goes along with a message. */
private class Attached(val name: String, val bytes: Long?, val type: String)

private fun attached(context: Context, uri: Uri): Attached {
    val resolver = context.contentResolver
    val type = runCatching { resolver.getType(uri) }.getOrNull().orEmpty()
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    val fallback = plainText(uri.lastPathSegment.orEmpty()).ifBlank { "File" }
    return runCatching {
        resolver.query(uri, columns, null, null, null)?.use { row ->
            if (!row.moveToFirst()) return@use null
            val name = row.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val size = row.getColumnIndex(OpenableColumns.SIZE)
            val bytes = if (size >= 0 && !row.isNull(size)) row.getLong(size).takeIf { it >= 0 } else null
            val title = if (name >= 0) plainText(row.getString(name).orEmpty()) else ""
            Attached(title.ifBlank { fallback }, bytes, type)
        }
    }.getOrNull() ?: Attached(fallback, null, type)
}

/** A file on its way with a message: a photo or a video as itself, and anything else as a card that says what it is. */
@Composable
internal fun AttachmentTile(uri: Uri, sending: Boolean, modifier: Modifier = Modifier, onRemove: () -> Unit) {
    val context = LocalContext.current
    val info by key(uri) { produceState<Attached?>(null) { value = withContext(Dispatchers.IO) { attached(context, uri) } } }
    var plain by remember(uri) { mutableStateOf(false) }
    val i = info
    val size = i?.bytes?.let { Formatter.formatShortFileSize(context, it) }
    val shows = i != null && !plain && (i.type.startsWith("image/") || i.type.startsWith("video/"))
    val dim = animateFloatAsState(if (sending) 0.45f else 1f, moving(Motion.tint()), label = "sending")
    Box(modifier.height(68.dp)) {
        Row(
            Modifier.fillMaxHeight().padding(top = 6.dp, end = 6.dp).graphicsLayer { alpha = dim.value }.then(if (shows || i == null) Modifier.width(62.dp) else Modifier.widthIn(max = 230.dp)).clip(RoundedCornerShape(15.dp)).background(rx.control)
                .clearAndSetSemantics {
                    contentDescription = listOfNotNull(i?.name ?: "File", size).joinToString(", ")
                    if (sending) stateDescription = "Sending"
                }, verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                i == null -> Skeleton(Modifier.fillMaxSize(), 15.dp)
                shows -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Picture(uri, 192) { plain = true }
                    if (i.type.startsWith("video/")) Box(Modifier.size(24.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) { Icon(Glyphs.Play, null, Modifier.size(11.dp), tint = Color.White) }
                }
                else -> {
                    Box(Modifier.padding(start = 9.dp).size(40.dp).clip(RoundedCornerShape(11.dp)).background(rx.pressed), contentAlignment = Alignment.Center) { Icon(fileIcon(i.name), null, Modifier.size(19.dp), tint = rx.content) }
                    Column(Modifier.padding(start = 10.dp, end = 16.dp)) {
                        Text(i.name, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Text(listOfNotNull(i.name.substringAfterLast('.', "").uppercase().takeIf { it.length in 1..5 }, size).joinToString(" · ").ifEmpty { "File" }, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal), color = rx.secondary, maxLines = 1)
                    }
                }
            }
        }
        // The cross is small, and what takes the tap reaches further than it.
        if (!sending) Box(Modifier.align(Alignment.TopEnd).size(48.dp).clickable(null, null, role = Role.Button, onClick = onRemove).semantics { contentDescription = "Remove ${i?.name ?: "this file"}" }, contentAlignment = Alignment.TopEnd) {
            Box(Modifier.size(23.dp).clip(CircleShape).background(rx.raised).padding(1.5.dp).clip(CircleShape).background(rx.content), contentAlignment = Alignment.Center) { Icon(Glyphs.Close, null, Modifier.size(11.dp), tint = rx.page) }
        }
    }
}

private val pickerTarget = listSaver<Screen.Terminal?, String>(
    save = { target -> target?.let { listOf(it.hostId, it.sessionId, it.blockId) }.orEmpty() },
    restore = { ids -> if (ids.size == 3) Screen.Terminal(ids[0], ids[1], ids[2]) else null },
)

/** A picker can outlive this activity. Never redirect the upload if another pane has taken its place. */
@Composable
fun Picker(c: Controller) {
    var target by rememberSaveable(stateSaver = pickerTarget) { mutableStateOf<Screen.Terminal?>(null) }
    fun picked(list: List<Uri>) {
        val expected = target
        target = null
        if (list.isEmpty()) return
        val p = c.place()
        if (p == null || c.current != expected || expected != Screen.Terminal(p.hub.host.id, p.session.id, p.pane.blockId)) {
            return c.toast("The active pane changed. Choose the files again.")
        }
        c.sendFiles(p.hub, p.session.id, p.pane.blockId, list.distinct())
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { picked(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }
    LaunchedEffect(c.picking) {
        val pick = c.picking ?: return@LaunchedEffect
        c.picking = null
        target = c.current as? Screen.Terminal ?: return@LaunchedEffect c.toast("Choose a shell to upload files.")
        launchPicker({ target = null; c.toast("Couldn’t open the picker. Try sharing from another app.") }) {
            when (pick) {
                Pick.Photos -> photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                Pick.Files -> files.launch(arrayOf("*/*"))
            }
        }
    }
}
