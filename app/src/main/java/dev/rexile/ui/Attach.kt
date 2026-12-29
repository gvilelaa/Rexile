package dev.rexile.ui

import android.Manifest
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val mediaPermissions = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun granted(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** A photo, or a video with its length. */
internal class Shot(val uri: Uri, val video: Boolean, val ms: Long)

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
    context.contentResolver.query(table, arrayOf(MediaStore.MediaColumns._ID, type, MediaStore.MediaColumns.DURATION), query, null)?.use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val video = rows.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                add(Shot(ContentUris.withAppendedId(base, rows.getLong(0)), video, if (video) rows.getLong(2) else 0))
            }
        }
    }.orEmpty()
}.getOrDefault(emptyList())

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
    runCatching {
        val clip = context.getSystemService(ClipboardManager::class.java)
        val uri = clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri ?: return@runCatching null
        val end = MimeTypeMap.getSingleton().getExtensionFromMimeType(context.contentResolver.getType(uri)) ?: "png"
        val file = File(File(context.cacheDir, "camera").apply { mkdirs() }, "pasted-${System.currentTimeMillis()}.$end")
        try {
            context.contentResolver.openInputStream(uri)?.use { from -> file.outputStream().use { from.copyCancellable(it) } }
                ?: return@runCatching null
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }.getOrNull()
}

/** What can go along with a message: recent photos, one from the camera, the library or the clipboard, or any file. */
@Composable
fun AttachSheet(onClose: () -> Unit, onPicked: (List<Uri>) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val feel = LocalFeel.current
    var allowed by remember { mutableStateOf(mediaPermissions.any { granted(context, it) }) }
    var asked by remember { mutableIntStateOf(0) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    val chosen = remember { mutableStateListOf<Uri>() }
    LaunchedEffect(Unit) { focus.clearFocus() }

    fun picked(list: List<Uri>) {
        if (list.isNotEmpty()) {
            // What was ticked before the detour to the camera or the library comes along.
            onPicked((chosen + list).distinct())
            onClose()
        }
    }
    val library = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { picked(it) }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val uri = shot?.let(Uri::parse)
        if (taken && uri != null) picked(listOf(uri))
    }
    fun shoot() {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(dir, "photo-${System.currentTimeMillis()}.jpg"))
        shot = uri.toString()
        runCatching { camera.launch(uri) }
    }
    // An app that declares the camera permission, as this one does to scan codes, must hold it to open the camera app.
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) shoot() }
    val askMedia = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got -> allowed = got.values.any { it }; asked++ }
    LifecycleResumeEffect(Unit) {
        allowed = mediaPermissions.any { granted(context, it) }
        onPauseOrDispose {}
    }
    val photos by produceState<List<Shot>?>(null, allowed, asked) { value = if (allowed) withContext(Dispatchers.IO) { recent(context) } else emptyList() }
    // From Android 14 someone can let an app see only the photos they pick.
    val some = allowed && Build.VERSION.SDK_INT >= 34 && !granted(context, Manifest.permission.READ_MEDIA_IMAGES) && !granted(context, Manifest.permission.READ_MEDIA_VIDEO)
    val pastes = remember { context.getSystemService(ClipboardManager::class.java).primaryClipDescription?.hasMimeType("image/*") == true }

    RexSheet(onClose, "Add to message", scroll = false) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionTile("Library", Glyphs.Image, Modifier.weight(1f)) { library.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
            ActionTile("Files", Glyphs.Clip, Modifier.weight(1f)) { documents.launch(arrayOf("*/*")) }
            if (pastes) ActionTile("Paste image", Glyphs.Paste, Modifier.weight(1f)) { scope.launch { keepPasted(context)?.let { picked(listOf(it)) } } }
        }
        Spacer(Modifier.height(12.dp))
        val list = photos
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxWidth().weight(1f, fill = false).clip(RoundedCornerShape(20.dp)), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item("camera") { CameraTile { if (granted(context, Manifest.permission.CAMERA)) shoot() else askCamera.launch(Manifest.permission.CAMERA) } }
            when {
                !allowed -> item("allow", { GridItemSpan((maxLineSpan - 1).coerceAtLeast(1)) }) {
                    // Android only asks twice. After that, the way there is through its settings.
                    val blocked = asked > 0 && (context.activity()?.let { a -> mediaPermissions.none { a.shouldShowRequestPermissionRationale(it) } } == true)
                    AllowPhotos(blocked) {
                        if (blocked) context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) else askMedia.launch(mediaPermissions)
                    }
                }
                list == null -> items(8) { Skeleton(Modifier.fillMaxWidth().aspectRatio(1f), 10.dp) }
                else -> {
                    items(list, key = { it.uri.toString() }) { s ->
                        PhotoTile(s, chosen.indexOf(s.uri)) { if (s.uri in chosen) { feel(Feel.Off); chosen -= s.uri } else { feel(Feel.On); chosen += s.uri } }
                    }
                    if (some) item("more", { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Rexile only sees the photos you picked for it.", Modifier.weight(1f).padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                            BigButton("Change", { askMedia.launch(mediaPermissions) }, height = 40.dp, main = false)
                        }
                    }
                }
            }
        }
        Reveal(chosen.isNotEmpty()) {
            // The count stays while the button leaves.
            var n by remember { mutableIntStateOf(1) }
            if (chosen.isNotEmpty()) n = chosen.size
            BigButton(if (n == 1) "Attach" else "Attach $n", { onPicked(chosen.toList()); onClose() }, Modifier.fillMaxWidth().padding(top = 12.dp), Glyphs.ArrowUp)
        }
    }
}

internal fun Context.activity(): android.app.Activity? = generateSequence(this) { (it as? android.content.ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? android.app.Activity }

@Composable
private fun AllowPhotos(blocked: Boolean, onAsk: () -> Unit) = Column(Modifier.fillMaxWidth().heightIn(min = 104.dp).clip(RoundedCornerShape(10.dp)).background(rx.control).padding(14.dp), verticalArrangement = Arrangement.Center) {
    Text("Your latest photos can be here", style = MaterialTheme.typography.labelLarge)
    Text(if (blocked) "Android doesn’t ask again. Allow photos under Permissions." else "Only what you attach leaves this phone.", Modifier.padding(top = 2.dp, bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
    BigButton(if (blocked) "Open settings" else "Allow photos", onAsk, height = 40.dp)
}

/** The way to the camera, as its viewfinder. The corners close in on what's in the middle under a finger. */
@Composable
private fun CameraTile(onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val edge = Color.White.copy(alpha = 0.75f)
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).springy(source, 0.95f).clip(RoundedCornerShape(10.dp)).background(Brush.linearGradient(listOf(Color(0xFF39424F), Color(0xFF14181E)))).clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick)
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
    val source = remember { MutableInteractionSource() }
    val k = animateFloatAsState(if (on) 1f else 0f, moving(spring(0.7f, 620f)), label = "chosen")
    val tone = rx.accent
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(rx.control).toggleable(on, source, LocalIndication.current, role = Role.Checkbox) { onClick() }
            .semantics { contentDescription = if (s.video) "Video, ${length(s.ms)}" else "Photo" },
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { val v = 1f - 0.14f * k.value; scaleX = v; scaleY = v; shape = RoundedCornerShape(10.dp); clip = true }) {
            Picture(s.uri, 288)
            if (s.video) Row(Modifier.align(Alignment.BottomStart).padding(5.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyphs.Play, null, Modifier.size(9.dp), tint = Color.White)
                Text(length(s.ms), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
        Canvas(Modifier.fillMaxSize()) { if (k.value > 0f) drawRoundRect(tone, style = Stroke(5.dp.toPx() * k.value.coerceIn(0f, 1f)), cornerRadius = CornerRadius(10.dp.toPx())) }
        Box(Modifier.align(Alignment.TopEnd).padding(7.dp).pop(on, on).size(23.dp).clip(CircleShape).background(if (on) rx.accent else Color.Black.copy(alpha = 0.3f)).border(1.5.dp, if (on) rx.accent else Color.White.copy(alpha = 0.85f), CircleShape), contentAlignment = Alignment.Center) {
            if (on) Text("${at + 1}", style = MaterialTheme.typography.labelMedium, color = rx.onAccent)
        }
    }
}

private fun length(ms: Long): String = (ms / 1000).let { if (it >= 3600) "%d:%02d:%02d".format(it / 3600, it / 60 % 60, it % 60) else "%d:%02d".format(it / 60, it % 60) }

/** The picture of a photo or video, which comes in once it's read. */
@Composable
private fun Picture(uri: Uri, px: Int, modifier: Modifier = Modifier, onNone: () -> Unit = {}) {
    val context = LocalContext.current
    val picture by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { context.contentResolver.loadThumbnail(uri, Size(px, px), null).asImageBitmap() }.getOrNull() }
        if (value == null) onNone()
    }
    picture?.let { p -> Image(p, null, modifier.play(Unit, tween(200), first = true) { k -> alpha = k; scaleX = 1.06f - 0.06f * k; scaleY = scaleX }.fillMaxSize(), contentScale = ContentScale.Crop) }
}

@Composable
internal fun Thumbnail(uri: Uri, size: Dp = 104.dp, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(Modifier.size(size).springy(source, 0.92f).clip(RoundedCornerShape(10.dp)).background(rx.control).clickable(source, LocalIndication.current, onClick = onClick).semantics { contentDescription = "Attach this" }) { Picture(uri, 288) }
}

/** What's known about a file that goes along with a message. */
private class Attached(val name: String, val bytes: Long?, val type: String)

private fun attached(context: Context, uri: Uri): Attached {
    val bytes = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    }.getOrNull()
    return Attached(runCatching { displayName(context, uri) }.getOrDefault("file"), bytes, runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty())
}

/** A file on its way with a message: a photo or a video as itself, and anything else as a card that says what it is. */
@Composable
internal fun AttachmentTile(uri: Uri, sending: Boolean, modifier: Modifier = Modifier, onRemove: () -> Unit) {
    val context = LocalContext.current
    val info by produceState<Attached?>(null, uri) { value = withContext(Dispatchers.IO) { attached(context, uri) } }
    var plain by remember(uri) { mutableStateOf(false) }
    val i = info
    val shows = i != null && !plain && (i.type.startsWith("image/") || i.type.startsWith("video/"))
    val dim = animateFloatAsState(if (sending) 0.45f else 1f, moving(Motion.tint()), label = "sending")
    Box(modifier.height(68.dp)) {
        Row(
            Modifier.fillMaxHeight().padding(top = 6.dp, end = 6.dp).graphicsLayer { alpha = dim.value }.then(if (shows || i == null) Modifier.width(62.dp) else Modifier.widthIn(max = 230.dp)).clip(RoundedCornerShape(15.dp)).background(rx.control)
                .semantics(mergeDescendants = true) { contentDescription = i?.name ?: "File" }, verticalAlignment = Alignment.CenterVertically,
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
                        Text(listOfNotNull(i.name.substringAfterLast('.', "").uppercase().takeIf { it.length in 1..5 }, i.bytes?.let { Formatter.formatShortFileSize(context, it) }).joinToString(" · ").ifEmpty { "File" }, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal), color = rx.secondary, maxLines = 1)
                    }
                }
            }
        }
        // The cross is small, and what takes the tap reaches further than it.
        if (!sending) Box(Modifier.align(Alignment.TopEnd).offset(x = 9.dp, y = (-9).dp).size(40.dp).clip(CircleShape).clickable(null, null, role = Role.Button, onClick = onRemove).semantics { contentDescription = "Remove ${i?.name ?: "this file"}" }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(21.dp).clip(CircleShape).background(rx.raised).padding(1.5.dp).clip(CircleShape).background(rx.content), contentAlignment = Alignment.Center) { Icon(Glyphs.Close, null, Modifier.size(10.dp), tint = rx.page) }
        }
    }
}

/** Opens the system's picker for Insert Photo and Insert File, and sends what comes back to the terminal on screen. */
@Composable
fun Picker(c: Controller) {
    fun picked(list: List<Uri>) {
        val p = c.place() ?: return
        if (list.isNotEmpty()) c.sendFiles(p.hub, p.session.id, p.pane.blockId, list)
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { picked(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }
    LaunchedEffect(c.picking) {
        when (c.picking) {
            Pick.Photos -> photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            Pick.Files -> files.launch(arrayOf("*/*"))
            null -> {}
        }
        c.picking = null
    }
}
