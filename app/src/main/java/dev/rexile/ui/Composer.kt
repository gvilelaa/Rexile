package dev.rexile.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostHub
import dev.rexile.core.KeyInput
import dev.rexile.core.UploadItem
import dev.rexile.core.upload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private data class Attachment(val uri: Uri, val name: String)

/** Drafts outlive the composer, so that closing it by accident loses nothing. */
private val drafts = HashMap<String, String>()

internal fun displayName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?: uri.lastPathSegment ?: "file"

/** Sends files to a terminal's host. The server types their paths once all of them are there. */
internal suspend fun uploadAll(context: Context, hub: HostHub, sessionId: String, blockId: String, uris: List<Uri>, progress: (Float) -> Unit) {
    // The server wants each size exact, and providers may report none or a wrong one. A copy on disk
    // gives the size without holding a whole video in memory.
    val copies = mutableListOf<File>()
    try {
        val items = withContext(Dispatchers.IO) {
            uris.map { uri ->
                val name = uploadName(displayName(context, uri), context.contentResolver.getType(uri))
                val copy = File.createTempFile("upload-", null, context.cacheDir).also { copies += it }
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Couldn't read $name.")
                input.use { source -> copy.outputStream().use { source.copyTo(it) } }
                UploadItem(name, copy.length()) { copy.inputStream() }
            }
        }
        hub.upload(sessionId, blockId, items, progress)
    } finally {
        copies.forEach { it.delete() }
    }
}

/** Clipboards and keyboards hand over pictures without an extension, which agents go by. */
private fun uploadName(name: String, type: String?): String {
    val plain = name.substringAfterLast('/').ifBlank { "file" }
    if ('.' in plain) return plain
    return android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.let { "$plain.$it" } ?: plain
}

/**
 * A card over the foot of the terminal for long prompts and files. It stays open after sending, folded to one
 * line while the typing goes to the terminal.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Composer(c: Controller, hub: HostHub, sessionId: String, blockId: String, initial: String, onSent: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Each pane has its own draft.
    var text by remember(blockId) { mutableStateOf(drafts[blockId].orEmpty()) }
    val files = remember { mutableStateListOf<Attachment>() }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attaching by rememberSaveable { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // Open and about to take the keyboard, before the focus has arrived.
    var opening by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }
    val closing by rememberUpdatedState(onClose)

    fun edit(new: String) {
        text = new
        drafts[blockId] = new
    }
    fun add(list: List<Uri>) = list.forEach { u -> if (files.none { it.uri == u }) files += Attachment(u, displayName(context, u)) }

    LaunchedEffect(initial) { if (initial.isNotEmpty()) edit(initial) }
    LaunchedEffect(c.shares) {
        if (c.shares.isNotEmpty()) {
            add(c.shares)
            c.shares = emptyList()
        }
    }
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { focus.requestFocus() }
        delay(400)
        opening = false
    }
    BackHandler { closing() }
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    var suggested by remember { mutableStateOf<Uri?>(null) }
    // One that was turned down stays down.
    var passed by remember { mutableStateOf<Uri?>(null) }
    if (settings.developerMode && settings.suggestScreenshots) VisibleEffect(Unit) {
        while (true) {
            suggested = withContext(Dispatchers.IO) { freshScreenshot(context) }?.takeIf { it != passed }
            delay(2_500)
        }
    }

    fun send(enter: Boolean) {
        val draft = text
        val sending = files.toList()
        val pane = blockId
        if (progress != null || draft.isBlank() && sending.isEmpty()) return
        error = null
        progress = if (sending.isEmpty()) null else 0f
        scope.launch {
            try {
                if (sending.isNotEmpty()) {
                    uploadAll(context, hub, sessionId, pane, sending.map { it.uri }) { progress = it }
                }
                val term = c.graph.terminal(hub, sessionId, pane)
                if (draft.isNotEmpty()) term.paste((if (sending.isNotEmpty()) " " else "") + draft)
                if (enter) {
                    // Agents fold a paste into one block first. An early Enter would land inside it.
                    delay(if (draft.length > 400 || sending.isNotEmpty()) 350 else 120)
                    term.key(KeyInput("enter"))
                }
                // Photos taken for this message are this app's own, and no longer needed.
                sending.filter { it.uri.authority == "${context.packageName}.files" }.forEach { context.contentResolver.delete(it.uri, null, null) }
                drafts.remove(pane)
                if (pane == blockId) text = ""
                files.removeAll(sending)
                progress = null
                onSent()
            } catch (e: Exception) {
                error = e.message ?: "That couldn't be sent."
                progress = null
            }
        }
    }

    // Folded and open are one layout with other margins, so that the field keeps its focus between them.
    val open = focused || opening || files.isNotEmpty() || progress != null || error != null
    val side by animateDpAsState(if (open) 14.dp else 46.dp, label = "side")
    val under by animateDpAsState(if (open) 46.dp else 0.dp, label = "under")
    val pull = remember { floatArrayOf(0f) }
    Floating(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(top = 6.dp), RoundedCornerShape(if (open) 26.dp else 24.dp), elevation = 10.dp) {
        Column(Modifier.animateContentSize().padding(4.dp)) {
            if (open) Box(
                Modifier.fillMaxWidth().height(18.dp).semantics { contentDescription = "Drag down to close the composer" }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures({ pull[0] = 0f }, { if (pull[0] > 24.dp.toPx()) closing() }) { change, d ->
                            change.consume()
                            pull[0] += d
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(36.dp, 4.dp).clip(CircleShape).background(rx.stroke)) }
            suggested?.takeIf { s -> files.none { it.uri == s } }?.let { s ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Thumbnail(s, 44.dp) { add(listOf(s)); suggested = null }
                    Text("You just took a screenshot", Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                    BigButton("Attach", { add(listOf(s)); suggested = null }, height = 34.dp, main = false)
                    IconTap(Glyphs.Close, "Don't attach the screenshot", { passed = s; suggested = null }, size = 14.dp, reach = 34.dp)
                }
            }
            if (files.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                files.forEach { f ->
                    Row(Modifier.clip(CircleShape).background(rx.control).padding(start = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Glyphs.Clip, null, Modifier.size(14.dp), tint = rx.secondary)
                        Text(f.name, Modifier.padding(start = 7.dp).widthIn(max = 170.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        IconTap(Glyphs.Close, "Remove ${f.name}", { files.remove(f) }, size = 14.dp, reach = 34.dp)
                    }
                }
            }
            progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) }
            error?.let { Text(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = rx.danger, style = MaterialTheme.typography.bodySmall) }
            Box(Modifier.fillMaxWidth()) {
                BasicTextField(
                    text, ::edit,
                    Modifier.fillMaxWidth().padding(start = side, end = side, bottom = under).heightIn(min = 40.dp, max = 160.dp).focusRequester(focus)
                        .onFocusChanged {
                            focused = it.isFocused
                            if (it.isFocused) opening = false
                        },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content), cursorBrush = SolidColor(rx.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
                    maxLines = if (open) Int.MAX_VALUE else 1,
                    decorationBox = { inner ->
                        Box(Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.TopStart) {
                            if (text.isEmpty()) Text("Type a message", color = rx.tertiary)
                            inner()
                        }
                    },
                )
                RoundButton(Glyphs.Plus, "Add to message", { attaching = true }, Modifier.align(Alignment.BottomStart), size = 40.dp, container = rx.control)
                val ready = progress == null && (text.isNotBlank() || files.isNotEmpty())
                Box(
                    Modifier.align(Alignment.BottomEnd).size(40.dp).clip(CircleShape).background(if (ready) rx.accent else rx.control)
                        .combinedClickable(enabled = ready, role = Role.Button, onLongClickLabel = "Insert without Return", onLongClick = { send(false) }) { send(true) }
                        .semantics { contentDescription = "Send" },
                    contentAlignment = Alignment.Center,
                ) { Icon(Glyphs.ArrowUp, null, Modifier.size(20.dp), tint = if (ready) rx.onAccent else rx.tertiary) }
            }
        }
    }
    if (attaching) AttachSheet({ attaching = false }, ::add)
}
