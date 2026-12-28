package dev.rexile.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import dev.rexile.core.HostHub
import dev.rexile.core.KeyInput
import dev.rexile.core.UploadItem
import dev.rexile.core.upload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private data class Attachment(val uri: Uri, val name: String)

/** Drafts outlive the sheet, so that closing it by accident loses nothing. */
private val drafts = HashMap<String, String>()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Composer(c: Controller, hub: HostHub, sessionId: String, blockId: String, initial: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf(initial.ifEmpty { drafts[blockId].orEmpty() }) }
    val files = remember { mutableStateListOf<Attachment>() }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }

    fun add(list: List<Uri>) = list.forEach { u ->
        val name = context.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        if (files.none { it.uri == u }) files += Attachment(u, name ?: u.lastPathSegment ?: "file")
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { add(it) }
    val docs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { add(it) }
    LaunchedEffect(Unit) {
        add(c.shares)
        c.shares = emptyList()
        delay(150)
        runCatching { focus.requestFocus() }
    }

    fun send(enter: Boolean) {
        error = null
        progress = if (files.isEmpty()) null else 0f
        scope.launch {
            try {
                if (files.isNotEmpty()) {
                    val items = withContext(Dispatchers.IO) {
                        files.map { f ->
                            // Providers may report no size, or a wrong one, and the server wants it exact.
                            val bytes = context.contentResolver.openInputStream(f.uri)?.use { it.readBytes() } ?: throw IOException("Couldn't read ${f.name}.")
                            UploadItem(f.name, bytes.size.toLong()) { bytes.inputStream() }
                        }
                    }
                    hub.upload(sessionId, blockId, items) { progress = it }
                }
                val term = c.graph.terminal(hub, sessionId, blockId)
                if (text.isNotEmpty()) term.paste((if (files.isNotEmpty()) " " else "") + text)
                if (enter) {
                    // Agents fold a paste into one block first. An early Enter would land inside it.
                    delay(if (text.length > 400 || files.isNotEmpty()) 350 else 120)
                    term.key(KeyInput("enter"))
                }
                drafts.remove(blockId)
                text = ""
                onClose()
            } catch (e: Exception) {
                error = e.message ?: "That couldn't be sent."
                progress = null
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { drafts[blockId] = text; onClose() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp).padding(bottom = 14.dp)) {
            TextField(
                text, { text = it; drafts[blockId] = it }, Modifier.fillMaxWidth().heightIn(min = 130.dp, max = 340.dp).focusRequester(focus),
                placeholder = { Text("Write a prompt or a command") }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            if (files.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                files.forEach { f -> InputChip(false, { files.remove(f) }, { Text(f.name, maxLines = 1) }, trailingIcon = { Icon(Icons.Rounded.Close, "Remove ${f.name}", Modifier.size(16.dp)) }) }
            }
            progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth().padding(vertical = 10.dp)) }
            error?.let { Text(it, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }) { Icon(Icons.Rounded.Image, "Attach photos") }
                IconButton({ docs.launch(arrayOf("*/*")) }) { Icon(Icons.Rounded.AttachFile, "Attach files") }
                Spacer(Modifier.weight(1f))
                val ready = progress == null && (text.isNotBlank() || files.isNotEmpty())
                TextButton({ send(false) }, enabled = ready) { Text("Insert") }
                Button({ send(true) }, enabled = ready) {
                    Text("Send")
                    Icon(Icons.AutoMirrored.Rounded.Send, null, Modifier.padding(start = 8.dp).size(16.dp))
                }
            }
        }
    }
}
