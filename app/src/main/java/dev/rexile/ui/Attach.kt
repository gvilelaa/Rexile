package dev.rexile.ui

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val mediaPermissions = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun granted(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** The newest photos and videos that this app may see. */
private fun recent(context: Context): List<Uri> = runCatching {
    val table = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
    val type = MediaStore.Files.FileColumns.MEDIA_TYPE
    val query = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "$type IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})")
        putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_ADDED))
        putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
        putInt(ContentResolver.QUERY_ARG_LIMIT, 24)
    }
    context.contentResolver.query(table, arrayOf(MediaStore.MediaColumns._ID, type), query, null)?.use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val video = rows.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                add(ContentUris.withAppendedId(base, rows.getLong(0)))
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

/** What can go along with a message: a recent photo, one from the camera or the library, or any file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachSheet(onClose: () -> Unit, onPicked: (List<Uri>) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var allowed by remember { mutableStateOf(mediaPermissions.any { granted(context, it) }) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { focus.clearFocus() }

    fun picked(list: List<Uri>) {
        if (list.isNotEmpty()) {
            onPicked(list)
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
    val askMedia = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got -> allowed = got.values.any { it } }
    val photos by produceState(emptyList<Uri>(), allowed) { value = if (allowed) withContext(Dispatchers.IO) { recent(context) } else emptyList() }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), shape = Sheet, containerColor = rx.raised, dragHandle = null) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Box(Modifier.fillMaxWidth().padding(12.dp)) {
                RoundButton(Glyphs.Close, "Close", onClose, Modifier.align(Alignment.CenterStart), size = 40.dp, container = rx.control)
                Text("Add to message", Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
            }
            if (allowed && photos.isNotEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                items(photos, key = { it.toString() }) { uri -> Thumbnail(uri) { picked(listOf(uri)) } }
            }
            else if (!allowed) Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.control)) {
                SheetRow(Glyphs.Image, "Show recent photos") { askMedia.launch(mediaPermissions) }
            }
            Column(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.control)) {
                SheetRow(Glyphs.Camera, "Camera") { if (granted(context, Manifest.permission.CAMERA)) shoot() else askCamera.launch(Manifest.permission.CAMERA) }
                RowDivider(52.dp)
                SheetRow(Glyphs.Image, "Photo Library") { library.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                RowDivider(52.dp)
                SheetRow(Glyphs.File, "Add files") { documents.launch(arrayOf("*/*")) }
            }
        }
    }
}

@Composable
private fun SheetRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), tint = rx.secondary)
        Text(title, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
    }

@Composable
internal fun Thumbnail(uri: Uri, size: androidx.compose.ui.unit.Dp = 104.dp, onClick: () -> Unit) {
    val context = LocalContext.current
    val picture by produceState<android.graphics.Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { context.contentResolver.loadThumbnail(uri, Size(288, 288), null) }.getOrNull() }
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(rx.control).clickable(onClick = onClick).semantics { contentDescription = "Attach this" }) {
        picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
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
