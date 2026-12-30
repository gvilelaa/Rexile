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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.abs

/** Closing the card or changing tabs keeps unfinished input in its original window and pane. */
@OptIn(ExperimentalFoundationApi::class)
internal class ComposerDraft {
    // This is deliberately kept in memory only. The cursor and undo history belong to the same pane as its words.
    val field = TextFieldState()
    val text get() = field.text.toString()
    val files = mutableStateListOf<Uri>()
    var progress by mutableStateOf<Float?>(null)

    /** Whether large and HEIC photos go as JPEG copies. Each message starts with the originals again. */
    var smaller by mutableStateOf(false)
    /** Whether [progress] is about making those copies, before anything is sent. */
    var shrinking by mutableStateOf(false)
    data class Failure(val message: String, val canRetry: Boolean)
    var error by mutableStateOf<Failure?>(null)

    /** Whether the message that failed was to end with Return, for trying it again. */
    var enter = true
    var sending: Job? = null

    /** What was sent to this pane, the last one first. It's only here, in memory, and gone with the pane or the app. */
    val sent = mutableStateListOf<String>()

    /** Text arriving from a selection or another app leaves an existing draft intact. */
    fun addText(words: String) {
        if (words.isEmpty()) return
        field.edit {
            if (length > 0 && asCharSequence().last() != '\n' && !words.startsWith('\n')) append('\n')
            append(words)
            selection = TextRange(length)
        }
    }

    fun finishSend(words: String) {
        // A long upload may have given the person time to start editing again.
        if (text == words) field.clearText()
        field.undoState.clearHistory()
    }
}

/**
 * Whether what's typed there now is hidden, as a password is. Without a quick answer it counts as one. An agent reads
 * keys by itself and never has that, so it isn't worth holding a message up for. A status can outlive its agent, which
 * is why only the process counts here.
 */
private suspend fun secret(hub: HostHub, sessionId: String, blockId: String): Boolean =
    if (Programs.find(hub.state.value.blocks[blockId]?.copy(statuses = emptyMap(), report = null)).agent) false
    else runCatching { hub.terminal(sessionId, blockId, "input_mode", 700).let { !it.bool("echo") && it.bool("canonical") } }.getOrElse { if (it is CancellationException && it !is TimeoutCancellationException) throw it; true }

/** Holding the button is easy to miss, so the composer says so until someone has sent a few messages. */
private var sends by mutableIntStateOf(0)

internal fun displayName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?: uri.lastPathSegment ?: "file"

private fun Uri.stagedImage(context: Context) =
    scheme == "content" && authority == "${context.packageName}.files" && pathSegments.firstOrNull() == "camera"

/** Sends files to a terminal's host. The server types their paths once all of them are there. */
internal suspend fun uploadAll(context: Context, hub: HostHub, sessionId: String, blockId: String, uris: List<Uri>, smaller: Boolean = false, shrinking: (Float) -> Unit = {}, progress: (Float) -> Unit) =
    uploadAll(context, hub, sessionId, blockId, uris, target = null, smaller, shrinking, progress)

/** With [smaller], large and HEIC photos go as JPEG copies. [shrinking] hears how far those are, and then [progress] starts over for the upload. */
private suspend fun uploadAll(context: Context, hub: HostHub, sessionId: String, blockId: String, uris: List<Uri>, target: TerminalRecipient?, smaller: Boolean, shrinking: (Float) -> Unit, progress: (Float) -> Unit) {
    // The server wants each size exact, and providers may report none or a wrong one. A copy on disk
    // gives the size without holding a whole video in memory.
    val copies = mutableListOf<File>()
    try {
        val items = withContext(Dispatchers.IO) {
            val large = if (smaller) uris.mapNotNull { uri ->
                try { inspectPhoto(context, uri) } catch (e: Exception) { throw copyFailed(displayName(context, uri), e) }?.let { uri to it }
            }.toMap() else emptyMap()
            var made = 0
            uris.map { uri ->
                val name = uploadName(displayName(context, uri), context.contentResolver.getType(uri))
                large[uri]?.let { photo ->
                    shrinking(made.toFloat() / large.size)
                    val copy = File.createTempFile("upload-", null, context.cacheDir).also { copies += it }
                    writeJpeg(context, uri, photo.copy, name, copy) { shrinking((made + 0.7f) / large.size) }
                    if (!photo.copy.heic && copy.length() >= photo.bytes) throw SmallerCopyException("$name is as small as it gets. Choose Original to send it.")
                    made++
                    return@map UploadItem(jpegName(name), copy.length()) { copy.inputStream() }
                }
                fun open() = context.contentResolver.openInputStream(uri) ?: throw IOException("Couldn’t read $name.")
                // A photo or clipboard image we already staged has an exact, stable size. Don't
                // require space for two copies. Continue to snapshot other providers before sending.
                if (uri.stagedImage(context)) {
                    val size = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
                    if (size != null && size >= 0) return@map UploadItem(name, size) { open() }
                }
                val copy = File.createTempFile("upload-", null, context.cacheDir).also { copies += it }
                open().use { source -> copy.outputStream().use { source.copyCancellable(it) } }
                UploadItem(name, copy.length()) { copy.inputStream() }
            }
        }
        progress(0f)
        hub.upload(sessionId, blockId, items, progress, target)
    } finally {
        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { copies.forEach { it.delete() } }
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Composer(c: Controller, hub: HostHub, sessionId: String, blockId: String, draft: ComposerDraft, editing: Boolean, onEditing: (Boolean) -> Unit, onSent: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val key = hub.host.id to blockId
    val text = draft.text
    val files = draft.files
    val progress = draft.progress
    val error = draft.error
    val field = draft.field
    var attaching by rememberSaveable(key) { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val window = LocalWindowInfo.current
    var tall by remember { mutableStateOf(false) }
    var lines by remember { mutableIntStateOf(1) }
    val focus = remember { FocusRequester() }
    val closing by rememberUpdatedState(onClose)
    val feel = LocalFeel.current

    fun add(list: List<Uri>) = list.forEach { u -> if (u !in files) files += u }

    LaunchedEffect(c.shares) {
        if (c.shares.isNotEmpty()) {
            add(c.shares)
            c.shares = emptyList()
        }
    }
    LaunchedEffect(editing) {
        if (!editing || focused) return@LaunchedEffect
        // A picker might still have the keyboard. A selection can also reopen a folded composer.
        snapshotFlow { window.isWindowFocused }.first { it }
        if (!focus.requestFocus()) onEditing(false)
    }
    BackHandler { if (tall) tall = false else closing() }
    val attached = files.toList()
    val large by produceState(emptyList<LargePhoto>(), attached) { value = withContext(Dispatchers.IO) { attached.mapNotNull { largePhoto(context, it) } } }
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
        val words = draft.text
        val sending = files.toList()
        val smaller = draft.smaller
        val pane = blockId
        if (draft.progress != null || words.isBlank() && sending.isEmpty()) return
        val target = TerminalRecipient(hub, sessionId, pane)
        val remembers = !settings.incognito && target.expected?.status?.kind != "auth"
        draft.error = null
        draft.enter = enter
        draft.progress = 0f
        tall = false
        draft.sending = c.unfinished.scope.launch {
            var attempted = false
            try {
                target.checkedLink()
                if (sending.isNotEmpty()) {
                    uploadAll(context, hub, sessionId, pane, sending, target, smaller, { draft.shrinking = true; draft.progress = it }) { draft.shrinking = false; draft.progress = it }
                }
                // A long upload may have given the program time to change how it reads the message.
                val hides = words.isNotBlank() && remembers && secret(hub, sessionId, pane)
                val message = (if (sending.isNotEmpty() && words.isNotEmpty()) " " else "") + words
                target.checkedLink()
                attempted = true
                Answers.say(target, message, enter, sending.isNotEmpty())
                if (words.isNotBlank() && remembers && !hides) {
                    draft.sent.remove(words)
                    draft.sent.add(0, words)
                    while (draft.sent.size > 20) draft.sent.removeAt(draft.sent.lastIndex)
                }
                // Photos taken for this message are this app's own, and no longer needed.
                val own = sending.filter { it.stagedImage(context) }
                if (own.isNotEmpty()) c.graph.scope.launch(Dispatchers.IO) {
                    own.forEach { runCatching { context.contentResolver.delete(it, null, null) }.getOrNull() }
                }
                draft.finishSend(words)
                files.removeAll(sending)
                draft.smaller = false
                if (c.current == Screen.Terminal(hub.host.id, sessionId, pane) && draft.text.isEmpty() && files.isEmpty()) onSent()
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val why = when {
                    target.pathsMayBePresent -> "File paths may already be in the terminal. Check before retrying."
                    attempted -> "The message may have arrived. Check the terminal before retrying."
                    hub.state.value.link != LinkState.Online -> "${hub.host.name} is out of reach. Your message is still here."
                    else -> e.message ?: "Couldn’t send that. Check the terminal before trying again."
                }
                draft.error = ComposerDraft.Failure(why, canRetry = !attempted && !target.pathsMayBePresent)
                feel(Feel.Reject)
            } finally {
                draft.progress = null
                draft.shrinking = false
                draft.sending = null
            }
        }
    }

    // Folded and open are one layout with other margins, so that the field keeps its focus between them.
    val open = focused || editing || files.isNotEmpty() || progress != null || error != null
    val free = with(LocalDensity.current) {
        (room().height - maxOf(WindowInsets.imeAnimationTarget.getBottom(this), WindowInsets.navigationBars.getBottom(this)) - WindowInsets.statusBars.getTop(this)).toDp()
    }
    // A phone on its side with the keyboard up has room for one line, so the buttons stay beside it.
    val short = free < 300.dp
    val spread = open && !short
    if (!spread && tall) tall = false
    val side = if (spread) 14.dp else 52.dp
    val under = if (spread) 52.dp else 0.dp
    val corner by animateDpAsState(if (spread) 26.dp else 24.dp, moving(Motion.size()), label = "corner")
    // The card follows the finger that closes it, or springs back.
    var sag by remember { mutableFloatStateOf(0f) }
    var dragged by remember { mutableStateOf(false) }
    val down = animateFloatAsState(sag, if (dragged) snap() else moving(spring(0.6f, 480f)), label = "sag")
    var sent by remember { mutableIntStateOf(0) }
    // Written over the whole screen, it leaves a strip of the terminal in sight, for what the message is about.
    val most = (free - 290.dp).coerceAtLeast(160.dp)
    val info by hub.watch(blockId) { it.blocks[blockId] }
    val program = Programs.find(info)
    val privateInput = settings.incognito || info?.status?.kind == "auth"
    val os = LocalServerOs.current
    val commands = remember(program, os, settings.ownKeys, settings.shortcutGroups) { slashes(info, os, settings) }
    Floating(
        // Only its picture comes up. It has its place from the first frame, because the terminal counts on it.
        Modifier.play(Unit, spring(0.8f, 420f), first = true) { k -> translationY = (1f - k) * 36.dp.toPx(); alpha = (k * 1.6f).coerceIn(0f, 1f); compositingStrategy = CompositingStrategy.ModulateAlpha }
            .graphicsLayer { translationY = down.value }.fillMaxWidth().padding(horizontal = 8.dp).padding(top = 6.dp),
        RoundedCornerShape(corner), elevation = 10.dp,
    ) {
        Column(Modifier.animateContentSize(moving(Motion.size())).padding(4.dp)) {
            if (spread) Box(
                Modifier.fillMaxWidth().height(18.dp).semantics {
                    contentDescription = "Composer size"
                    stateDescription = if (tall) "Tall" else "Small"
                    onClick(if (tall) "make it smaller" else "make it taller") { tall = !tall; true }
                }
                    .pointerInput(Unit) {
                        val far = 24.dp.toPx()
                        var pull = 0f
                        detectVerticalDragGestures({ pull = 0f; dragged = true }, {
                            dragged = false
                            sag = 0f
                            if (pull > far) { if (tall) tall = false else closing() } else if (pull < -far) tall = true
                        }, { dragged = false; sag = 0f }) { change, d ->
                            change.consume()
                            if (abs(pull) <= far && abs(pull + d) > far) feel(Feel.Tick)
                            pull += d
                            sag = if (pull > 0) pull * 0.7f else pull * 0.15f
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                val wide = animateFloatAsState(if (dragged) 46f / 36f else 1f, moving(Motion.pop()), label = "grip")
                Box(Modifier.graphicsLayer { scaleX = wide.value }.size(36.dp, 4.dp).clip(CircleShape).background(rx.stroke))
            }
            suggested?.takeIf { s -> s !in files }?.let { s ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Thumbnail(s, 44.dp) { add(listOf(s)); suggested = null }
                    Text("You just took a screenshot", Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                    BigButton("Attach", { add(listOf(s)); suggested = null }, height = 38.dp, main = false)
                    IconTap(Glyphs.Close, "Don’t attach the screenshot", { passed = s; suggested = null }, size = 14.dp, reach = 40.dp)
                }
            }
            error?.let { Failed(it, { send(draft.enter) }) { draft.error = null } }
            if (files.isNotEmpty() && !short) LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(files.toList(), key = { it.toString() }) { f -> AttachmentTile(f, progress != null, Modifier.animateItem()) { feel(Feel.Off); files.remove(f); if (files.isEmpty()) draft.smaller = false } }
            }
            else if (spread && progress == null && error == null && !tall && Suggestions.allowed(info?.status) && (text.isEmpty() || text.startsWith("/") && ' ' !in text && '\n' !in text)) {
                Again(commands.filter { it.startsWith(text) && it != text }, if (text.isEmpty() && !privateInput) draft.sent else emptyList()) { feel(Feel.Key); field.setTextAndPlaceCursorAtEnd(it) }
            }
            if (large.isNotEmpty() && files.isNotEmpty() && progress == null && !short) PhotoSize(large, files.size, draft.smaller, Modifier.padding(horizontal = 10.dp).padding(top = 8.dp), brief = free < 400.dp) { draft.smaller = it }
            Box(Modifier.fillMaxWidth()) {
                BasicTextField(
                    field,
                    Modifier.fillMaxWidth().padding(start = side, end = side, bottom = under).then(if (tall) Modifier.height(most) else Modifier.heightIn(min = 48.dp, max = if (short) 62.dp else minOf(most, 184.dp))).focusRequester(focus)
                        .semantics { contentDescription = "Message draft" }
                        .onFocusChanged {
                            if (focused != it.isFocused) onEditing(it.isFocused)
                            focused = it.isFocused
                        }.onPreviewKeyEvent {
                            when {
                                it.type != KeyEventType.KeyDown -> false
                                it.key == Key.Enter && (it.isCtrlPressed || it.isMetaPressed) -> { sent++; send(true); true }
                                it.key == Key.Escape -> { if (tall) tall = false else closing(); true }
                                // As in a shell, the last one comes back with the arrow.
                                it.key == Key.DirectionUp && text.isEmpty() && draft.sent.isNotEmpty() && !privateInput -> { field.setTextAndPlaceCursorAtEnd(draft.sent[0]); true }
                                else -> false
                            }
                        },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = rx.content), cursorBrush = SolidColor(rx.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = settings.autocorrect && !privateInput),
                    lineLimits = if (open) TextFieldLineLimits.MultiLine() else TextFieldLineLimits.SingleLine,
                    onTextLayout = { result -> lines = result()?.lineCount ?: 1 },
                    decorator = { inner ->
                        Box(Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.TopStart) {
                            if (text.isEmpty()) Text(if (program.agent) "Message ${program.name}" else "Type a message", color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            inner()
                        }
                    },
                )
                val turn = animateFloatAsState(if (attaching) 45f else 0f, moving(spring(0.6f, 420f)), label = "attach")
                val ready = progress == null && (text.isNotBlank() || files.isNotEmpty())
                Row(Modifier.align(Alignment.BottomStart).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RoundButton(Glyphs.Plus, "Add to message", { attaching = true }, size = 48.dp, container = rx.control, badge = short && files.isNotEmpty(), iconModifier = Modifier.graphicsLayer { rotationZ = turn.value })
                    if (spread) {
                        if (lines > 3 || tall) IconTap(if (tall) Glyphs.Unzoom else Glyphs.Zoom, if (tall) "Make the composer smaller" else "Make the composer taller", { feel(Feel.Tick); tall = !tall }, Modifier.popIn().padding(start = 2.dp), size = 17.dp)
                        Said(text, lines, progress.takeIf { files.isNotEmpty() }, draft.shrinking, files.size, ready, Modifier.weight(1f).padding(horizontal = 10.dp))
                    } else Spacer(Modifier.weight(1f))
                    SendButton(ready, progress.takeIf { files.isNotEmpty() }, sent, { draft.sending?.cancel() }) { enter -> feel(if (enter) Feel.Key else Feel.Lift); sends += if (enter) 1 else 3; sent++; send(enter) }
                }
            }
        }
    }
    if (attaching) AttachSheet({ attaching = false }, ::add)
}

/** The commands that a program takes, as far as its keys and the person's own ones name them. */
private fun slashes(info: BlockInfo?, os: ServerOs, s: Settings): List<String> {
    if (!Programs.find(info).agent) return emptyList()
    val row = Suggestions.of(info?.copy(statuses = emptyMap(), report = null), os, s.ownKeys).mapNotNull { (it.steps.firstOrNull() as? Suggestion.Type)?.text }
    return (row + s.shortcutGroups.flatMap { it.items }.filter { it.text }.map { it.send }).map { it.trim() }.filter { it.length > 1 && it.startsWith("/") && it.drop(1).all { ch -> ch.isLetterOrDigit() || ch in "-_:" } }.distinct()
}

/** What can be sent again: commands of the program, and messages from before. A tap writes it, and sending is up to the person. */
@Composable
private fun Again(commands: List<String>, before: List<String>, onPick: (String) -> Unit) {
    if (commands.isEmpty() && before.isEmpty()) return
    LazyRow(Modifier.fillMaxWidth().padding(bottom = 2.dp), contentPadding = PaddingValues(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(before.take(8), key = { "sent:$it" }) { AgainChip(it.replace('\n', ' ').trim(), "Write again: $it", Glyphs.History, false) { onPick(it) } }
        items(commands, key = { "command:$it" }) { AgainChip(it, "Write $it", null, true) { onPick(it) } }
    }
}

@Composable
private fun AgainChip(text: String, label: String, icon: ImageVector?, mono: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.springy(source, 0.94f).clip(CircleShape).background(rx.control).clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) { contentDescription = label }.heightIn(min = 36.dp).padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 7.dp).size(13.dp), tint = rx.secondary)
        Text(text, Modifier.widthIn(max = 200.dp).clearAndSetSemantics {}, style = if (mono) MaterialTheme.typography.bodySmall.copy(fontFamily = LocalMono.current) else MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = rx.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The line between the buttons: how much there is of a long message, how far its files are, or what holding the button does. */
@Composable
private fun Said(text: String, lines: Int, progress: Float?, shrinking: Boolean, files: Int, ready: Boolean, modifier: Modifier) {
    val words = when {
        progress != null && shrinking -> "Preparing photos, ${(progress * 100).toInt()}%"
        progress != null -> "Sending ${if (files == 1) "1 file" else "$files files"}, ${(progress * 100).toInt()}%"
        lines > 5 || text.length > 280 -> "${count(lines, "line")}, ${"%,d".format(text.length)} characters"
        ready && sends < 4 -> "Hold to leave out Return"
        else -> null
    }
    Box(modifier, contentAlignment = Alignment.CenterEnd) {
        if (words != null) Text(words, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal), color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Sends, or holds a message back from being sent while its files are on their way. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SendButton(ready: Boolean, progress: Float?, sent: Int, onStop: () -> Unit, onSend: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val going = progress != null
    val back by animateColorAsState(if (ready) rx.accent else if (going) rx.accentSoft else rx.control, moving(Motion.tint()), label = "send")
    val ink by animateColorAsState(if (ready) rx.onAccent else if (going) rx.accent else rx.tertiary, moving(Motion.tint()), label = "send ink")
    val far = animateFloatAsState(progress ?: 0f, if (going) moving(tween(260, easing = LinearOutSlowInEasing)) else snap(), label = "sending")
    val ring = rx.accent
    Box(
        Modifier.springy(source, 0.88f).pop(ready, ready).size(48.dp).clip(CircleShape).background(back)
            .combinedClickable(source, LocalIndication.current, enabled = ready || going, role = Role.Button, onLongClickLabel = if (going) null else "Insert without Return", onLongClick = if (going) null else ({ onSend(false) })) { if (going) onStop() else onSend(true) }
            .semantics { contentDescription = if (going) "Stop sending" else "Send" }
            .drawWithContent {
                drawContent()
                if (!going) return@drawWithContent
                val w = 2.5.dp.toPx()
                // A little of it shows from the start, so that it's plain that something is under way.
                drawArc(ring, -90f, 360f * far.value.coerceIn(0.03f, 1f), false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w, cap = StrokeCap.Round))
            },
        contentAlignment = Alignment.Center,
    ) {
        // The arrow leaves with the message, and the next one comes up from below.
        if (going) Icon(Glyphs.Close, null, Modifier.popIn().size(15.dp), tint = ink)
        else Icon(Glyphs.ArrowUp, null, Modifier.play(sent, tween(420, easing = LinearEasing)) { k ->
            translationY = 34.dp.toPx() * if (k < 0.45f) -(k / 0.45f) * (k / 0.45f) else (1f - (k - 0.45f) / 0.55f).let { it * it * it }
        }.size(20.dp), tint = ink)
    }
}

/** Why a message didn't go out. It's all still there, so trying again is one tap. */
@Composable
private fun Failed(why: ComposerDraft.Failure, onRetry: () -> Unit, onClose: () -> Unit) = Row(
    Modifier.play(why, tween(380, easing = LinearEasing), first = true) { k -> translationX = 7.dp.toPx() * kotlin.math.sin(k * 6 * Math.PI.toFloat()) * (1f - k) }.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 6.dp).clip(RoundedCornerShape(18.dp)).background(rx.dangerSoft)
        .padding(start = 13.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically,
) {
    Icon(Glyphs.TriangleAlert, null, Modifier.size(17.dp), tint = rx.danger)
    Text(why.message, Modifier.weight(1f).padding(horizontal = 11.dp), style = MaterialTheme.typography.bodySmall, color = rx.content, maxLines = 4, overflow = TextOverflow.Ellipsis)
    // If the receipt was lost, a quick retry could run the same command twice.
    if (why.canRetry) BigButton("Try again", onRetry, height = 44.dp)
    IconTap(Glyphs.Close, "Dismiss", onClose, size = 14.dp)
}
