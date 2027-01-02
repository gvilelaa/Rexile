package dev.rexile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.core.content.FileProvider
import dev.rexile.core.*
import dev.rexile.core.historyReport as report
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Opens a link from a terminal. [shown] is the address its text names, if the text is an address. A program can
 * print one and link to another, so a different one is worth a question.
 */
fun Controller.openLink(hub: HostHub, link: String, sessionId: String? = null, blockId: String? = null, shown: String? = null) {
    when (val kind = LinkPolicy.sort(link, shown)) {
        is LinkPolicy.Kind.Rex -> handle(kind.link)
        is LinkPolicy.Kind.File -> if (sessionId != null && blockId != null) downloadFile(hub, sessionId, blockId, kind.path) else say("To download that file, open its link from the terminal it’s in.")
        LinkPolicy.Kind.Web -> openWeb(hub, link)
        LinkPolicy.Kind.Disguised -> confirm = Confirm("This link goes somewhere else", "Its text says\n$shown\n\nIt opens\n$link", "Open anyway") { openWeb(hub, link) }
        LinkPolicy.Kind.Mail -> launch(Intent(Intent.ACTION_SENDTO, Uri.parse(link)))
        LinkPolicy.Kind.App -> confirm = Confirm("Open another app?", "A terminal on ${hub.host.name} links to\n$link", "Open", danger = false) {
            launch(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE))
        }
        LinkPolicy.Kind.Blocked -> say("Rexile doesn’t open ${link.substringBefore(':')}: links.")
    }
}

fun Controller.visit(link: String) = attempt { browse(Uri.parse(link)) }

private fun Controller.browse(target: Uri) = CustomTabsIntent.Builder().setShowTitle(true).build().apply { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }.launchUrl(context, target)

private fun Controller.launch(i: Intent) {
    runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { say("No app on this phone opens that link.") }
}

/** Sends files from this phone to a terminal, which gets their paths typed into it. */
fun Controller.sendFiles(hub: HostHub, sessionId: String, blockId: String, uris: List<Uri>, done: () -> Unit = {}) = attempt(unfinished.scope) {
    val context = context.applicationContext
    if (hub.renderer(blockId) != TERMINAL) {
        done()
        say("Choose a shell to upload files.")
        return@attempt
    }
    try {
        val label = if (uris.size == 1) "Sending ${displayName(context, uris[0])}" else "Sending ${uris.size} files"
        val photos = withContext(Dispatchers.IO) { uris.mapNotNull { largePhoto(context, it) } }
        var problem: String? = null
        do {
            val smaller = photos.isNotEmpty() && (askPhotoSize(photos, uris.size, problem) ?: break)
            problem = null
            try {
                transferring(label) { progress -> uploadAll(context, hub, sessionId, blockId, uris, smaller, { transfer = "Preparing photos" to it }, progress) }
            } catch (e: SmallerCopyException) {
                problem = e.message
            }
        } while (problem != null)
    } finally {
        done()
    }
}

/** Whether to send copies, or null to send nothing. */
private suspend fun Controller.askPhotoSize(photos: List<LargePhoto>, files: Int, problem: String?): Boolean? {
    if (transferJob != null || photoAsk != null) {
        say("Wait for the current transfer to finish.")
        return null
    }
    val ask = PhotoAsk(photos, files, problem)
    photoAsk = ask
    return try { ask.answer.await() } finally { photoAsk = null }
}

private fun Controller.openWeb(hub: HostHub, link: String) {
    val target = LinkPolicy.local(link)
    if (target == null) {
        visit(link)
        return
    }
    val local = graph.ports.at(hub, target.port)
    if (local != null) visit(target.url(local))
    else askForward(hub, target.port, keep = false) { browse(Uri.parse(target.url(it))) }
}

/** No listener exists until the person agrees, including for remote client.url.open actions. */
private fun Controller.askForward(hub: HostHub, port: Int, keep: Boolean, opened: suspend (String) -> Unit) {
    if (port !in 1..65535) {
        say("Choose a port from 1 to 65535.")
        return
    }
    val host = hub.host
    val duration = if (keep) "It stays open until you close it or Rexile stops." else "It closes after ${ForwardAccess.MINUTES} minutes, even if in use."
    confirm = Confirm(
        "Forward port $port?",
        "Any app on this phone can reach port $port on ${host.name} through this connection. $duration\n\nTo stop it sooner, choose Close Port Forward.",
        if (keep) "Keep forwarded" else "Forward and open",
    ) {
        attempt {
            val grant = ForwardAccess(host, port, android.os.SystemClock.elapsedRealtime(), keep)
            val local = graph.ports.open(hub, grant)
            try {
                opened(local)
            } catch (e: Exception) {
                if (!keep) graph.ports.revoke(grant)
                throw e
            }
        }
    }
}

fun Controller.forward(hub: HostHub, port: Int) = askForward(hub, port, keep = true) { local ->
    val r = snackbar.showSnackbar("$local leads to $port on ${hub.host.name}", "Open", duration = SnackbarDuration.Long)
    if (r == SnackbarResult.ActionPerformed && graph.ports.at(hub, port) == local) browse(Uri.parse("http://$local"))
}

/** Runs a command in a tab of its own, in the session on screen or the host's first. */
internal fun Controller.runInTab(hub: HostHub, command: String) = attempt {
    val session = place()?.takeIf { it.hub === hub }?.session?.id ?: hub.state.value.order.firstOrNull()
    val (s, b) = if (session == null) hub.newSession("", command = command) else session to hub.newTab(session, command = command)
    await(hub, b)
    open(hub, s, b)
}

/** What's needed to look into a problem. It names no secrets. */
fun Controller.debugInfo(): String = buildString {
    appendLine("Rexile ${dev.rexile.BuildConfig.VERSION_NAME} (${dev.rexile.BuildConfig.BUILD_TYPE}, API revision ${dev.rexile.core.API_REVISION})")
    appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
    appendLine("Network: ${if (graph.network.value) "available" else "none"}. Built-in Tailscale: ${graph.tailscale.state.value.backend}")
    graph.hubs.value.forEach { h ->
        val st = h.state.value
        appendLine()
        appendLine("${h.host.name}: ${st.link}${if (h.host.enabled) "" else ", turned off"}, ${count(st.drops, "drop")}")
        st.route?.let { appendLine("  route: $it") }
        st.serverVersion?.let { appendLine("  server: Rex $it") }
        st.apiRevision?.let { appendLine("  negotiated API revision: $it") }
        h.clientId?.let { appendLine("  client: $it") }
        st.error?.let { appendLine("  error: $it") }
        appendLine("  ${count(st.order.size, "session")}, ${count(st.views.values.sumOf { it.tabs.size }, "tab")}, ${count(st.blocks.size, "terminal")}")
        h.keymap.value?.let { k -> appendLine("  config: ${k.path ?: "none"}, ${count(k.bindings.size, "binding")}, ${count(k.problems.size, "problem")}") }
    }
}.trimEnd()

/** The history of one host for a bug report. Unlike [debugInfo] it can be pasted as it is. */
internal fun Controller.historyReport(hub: HostHub, entries: List<HistoryEntry>): String = report(
    "Rexile ${dev.rexile.BuildConfig.VERSION_NAME}, Android ${android.os.Build.VERSION.RELEASE}",
    graph.hubs.value.indexOf(hub) + 1, hub.history.since, entries,
)

fun Controller.downloadFile(hub: HostHub, sessionId: String, blockId: String, path: String, archive: Boolean = false, save: Boolean = false) = attempt {
    val name = plainText(path.trimEnd('/').substringAfterLast('/'))
    transferring("Downloading $name") { progress ->
        fun mime(filename: String) = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(filename.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
        if (save || archive) {
            val saved = if (archive) {
                hub.downloadFolder(sessionId, blockId, path, progress) { saveToDownloads(context, "application/x-tar") to "application/x-tar" }
            } else {
                hub.download(sessionId, blockId, path, progress) {
                    val type = mime(this.name)
                    saveToDownloads(context, type) to type
                }
            }
            val (uri, type) = saved
            scope.launch {
                if (snackbar.showSnackbar("Saved to Downloads", "Open") == SnackbarResult.ActionPerformed) {
                    this@downloadFile.launch(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
            return@transferring
        }
        val d = hub.download(sessionId, blockId, path, progress) { cache(File(context.cacheDir, "downloads")) }
        val type = mime(d.name)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", d.file)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The chooser offers viewers first and sharing or saving beside them.
        context.startActivity(
            Intent.createChooser(view, d.name).putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(send)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }
}

fun Controller.copy(text: String, label: String = "Rexile") {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    if (android.os.Build.VERSION.SDK_INT < 33) toast("Copied")
}

fun Controller.sessionLink(p: Controller.Place) = tabLink(p.session.id, p.pane.blockId)
fun Controller.tabLink(sessionId: String, blockId: String) = "rex://session?session=$sessionId&block=$blockId"
