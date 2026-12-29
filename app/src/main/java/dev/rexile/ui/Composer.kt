package dev.rexile.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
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

/** Closing the card or changing tabs keeps unfinished input in its original window and pane. */
internal class ComposerDraft {
    var text by mutableStateOf("")
    val files = mutableStateListOf<Uri>()
    var progress by mutableStateOf<Float?>(null)
    var error by mutableStateOf<String?>(null)
}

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
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Couldn’t read $name.")
                input.use { source -> copy.outputStream().use { source.copyCancellable(it) } }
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
    val key = hub.host.id to blockId
    val draftState = remember(c, key) { c.drafts.getOrPut(key) { ComposerDraft() } }
    var text by draftState::text
    val files = draftState.files
    var progress by draftState::progress
    var error by draftState::error
    var attaching by rememberSaveable(key) { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // Open and about to take the keyboard, before the focus has arrived.
    var opening by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }
    val closing by rememberUpdatedState(onClose)

    fun add(list: List<Uri>) = list.forEach { u -> if (u !in files) files += u }

    LaunchedEffect(initial) { if (initial.isNotEmpty()) text = initial }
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
        progress = 0f
        c.scope.launch {
            try {
                if (sending.isNotEmpty()) {
                    uploadAll(context, hub, sessionId, pane, sending) { progress = it }
                }
                if (hub.renderer(pane) != dev.rexile.core.TERMINAL) throw IOException("Choose a shell to send this message.")
                val term = c.graph.terminal(hub, sessionId, pane)
                val message = (if (sending.isNotEmpty() && draft.isNotEmpty()) " " else "") + draft
                if ((hub.state.value.apiRevision ?: 0) >= 69 && message.isNotEmpty()) {
                    // The server brackets the paste and submits it in a single ordered write.
                    term.submit(message, enter)
                } else {
                    if (message.isNotEmpty()) term.paste(message)
                    if (enter) {
                        delay(if (draft.length > 400 || sending.isNotEmpty()) 350 else 120)
                        term.key(KeyInput("enter"))
                    }
                }
                // Photos taken for this message are this app's own, and no longer needed.
                sending.filter { it.authority == "${context.packageName}.files" }.forEach {
                    runCatching { context.contentResolver.delete(it, null, null) }.getOrNull()
                }
                if (text == draft) text = ""
                files.removeAll(sending)
                if (c.current == Screen.Terminal(hub.host.id, sessionId, pane) && text.isEmpty() && files.isEmpty()) onSent()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                error = e.message ?: "Couldn’t send that. Try again."
            } finally {
                progress = null
            }
        }
    }

    // Folded and open are one layout with other margins, so that the field keeps its focus between them.
    val open = focused || opening || files.isNotEmpty() || progress != null || error != null
    val side by animateDpAsState(if (open) 14.dp else 46.dp, moving(Motion.size()), label = "side")
    val under by animateDpAsState(if (open) 46.dp else 0.dp, moving(Motion.size()), label = "under")
    val corner by animateDpAsState(if (open) 26.dp else 24.dp, moving(Motion.size()), label = "corner")
    // The card follows the finger that closes it, or springs back.
    var sag by remember { mutableFloatStateOf(0f) }
    var dragged by remember { mutableStateOf(false) }
    val down = animateFloatAsState(sag, if (dragged) snap() else moving(spring(0.6f, 480f)), label = "sag")
    val tap = LocalTap.current
    var sent by remember { mutableIntStateOf(0) }
    Floating(
        // Only its picture comes up. It has its place from the first frame, because the terminal counts on it.
        Modifier.play(Unit, spring(0.8f, 420f), first = true) { k -> translationY = (1f - k) * 36.dp.toPx(); alpha = (k * 1.6f).coerceIn(0f, 1f); compositingStrategy = CompositingStrategy.ModulateAlpha }
            .graphicsLayer { translationY = down.value }.fillMaxWidth().padding(horizontal = 8.dp).padding(top = 6.dp),
        RoundedCornerShape(corner), elevation = 10.dp,
    ) {
        Column(Modifier.animateContentSize(moving(Motion.size())).padding(4.dp)) {
            if (open) Box(
                Modifier.fillMaxWidth().height(18.dp).semantics { contentDescription = "Drag down to close the composer" }
                    .pointerInput(Unit) {
                        val far = 24.dp.toPx()
                        var pull = 0f
                        detectVerticalDragGestures({ pull = 0f; dragged = true }, { dragged = false; sag = 0f; if (pull > far) closing() }, { dragged = false; sag = 0f }) { change, d ->
                            change.consume()
                            if (pull <= far && pull + d > far) tap(false)
                            pull += d
                            sag = if (pull > 0) pull * 0.7f else pull * 0.15f
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                val wide by animateDpAsState(if (dragged) 46.dp else 36.dp, moving(Motion.pop()), label = "grip")
                Box(Modifier.size(wide, 4.dp).clip(CircleShape).background(rx.stroke))
            }
            suggested?.takeIf { s -> s !in files }?.let { s ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Thumbnail(s, 44.dp) { add(listOf(s)); suggested = null }
                    Text("You just took a screenshot", Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                    BigButton("Attach", { add(listOf(s)); suggested = null }, height = 34.dp, main = false)
                    IconTap(Glyphs.Close, "Don’t attach the screenshot", { passed = s; suggested = null }, size = 14.dp, reach = 34.dp)
                }
            }
            if (files.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                files.forEach { f -> key(f) {
                    val name = remember(f) { displayName(context, f) }
                    Row(Modifier.popIn().clip(CircleShape).background(rx.control).padding(start = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Glyphs.Clip, null, Modifier.size(14.dp), tint = rx.secondary)
                        Text(name, Modifier.padding(start = 7.dp).widthIn(max = 170.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        IconTap(Glyphs.Close, "Remove $name", { files.remove(f) }, size = 14.dp, reach = 34.dp)
                    }
                } }
            }
            // Text alone is there in no time, and a bar that comes and goes would only push the card about.
            progress?.takeIf { files.isNotEmpty() }?.let { p ->
                val f = animateFloatAsState(p, moving(tween(260, easing = LinearOutSlowInEasing)), label = "sending")
                LinearProgressIndicator({ f.value }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp))
            }
            error?.let { Text(it, Modifier.play(it, tween(380), first = true) { k -> translationX = 7.dp.toPx() * kotlin.math.sin(k * 6 * Math.PI.toFloat()) * (1f - k) }.padding(horizontal = 12.dp, vertical = 4.dp), color = rx.danger, style = MaterialTheme.typography.bodySmall) }
            Box(Modifier.fillMaxWidth()) {
                BasicTextField(
                    text, { text = it },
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
                val turn = animateFloatAsState(if (attaching) 45f else 0f, moving(spring(0.6f, 420f)), label = "attach")
                RoundButton(Glyphs.Plus, "Add to message", { attaching = true }, Modifier.align(Alignment.BottomStart), size = 40.dp, container = rx.control, iconModifier = Modifier.graphicsLayer { rotationZ = turn.value })
                val ready = progress == null && (text.isNotBlank() || files.isNotEmpty())
                val source = remember { MutableInteractionSource() }
                val back by animateColorAsState(if (ready) rx.accent else rx.control, moving(Motion.tint()), label = "send")
                val ink by animateColorAsState(if (ready) rx.onAccent else rx.tertiary, moving(Motion.tint()), label = "send ink")
                Box(
                    Modifier.align(Alignment.BottomEnd).springy(source, 0.88f).pop(ready, ready).size(40.dp).clip(CircleShape).background(back)
                        .combinedClickable(source, LocalIndication.current, enabled = ready, role = Role.Button, onLongClickLabel = "Insert without Return", onLongClick = { tap(true); sent++; send(false) }) { tap(false); sent++; send(true) }
                        .semantics { contentDescription = "Send" },
                    contentAlignment = Alignment.Center,
                ) {
                    // The arrow leaves with the message, and the next one comes up from below.
                    Icon(Glyphs.ArrowUp, null, Modifier.play(sent, tween(420, easing = LinearEasing)) { k ->
                        translationY = 34.dp.toPx() * if (k < 0.45f) -(k / 0.45f) * (k / 0.45f) else (1f - (k - 0.45f) / 0.55f).let { it * it * it }
                    }.size(20.dp), tint = ink)
                }
            }
        }
    }
    if (attaching) AttachSheet({ attaching = false }, ::add)
}
