package dev.rexile.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal fun quote(path: String) = if (path.all { it.isLetterOrDigit() || it in "/._-~+@%:=," }) path else "'" + path.replace("'", "'\\''") + "'"

/** A Windows server also accepts forward slashes, but a backslash on Unix is a legal filename. */
internal fun browserPath(path: String): String =
    if (path.getOrNull(1) == ':' || path.startsWith("\\\\")) path.replace('\\', '/') else path

internal fun parentPath(path: String): String? {
    val clean = path.trimEnd('/')
    if (clean.isEmpty() || clean.endsWith(':') && clean.length == 2) return null
    if (clean.startsWith("//") && clean.count { it == '/' } <= 3) return null
    return clean.substringBeforeLast('/', "") + "/"
}

// Never type a filename containing a terminal command separator, escape or invisible override.
internal fun insertable(path: String) = path.isNotEmpty() && plainText(path) == path && path.none { it.isISOControl() }

/** The folders that lead to [path], each with its name and where it is. What's above the home folder is left to "~". */
internal fun crumbs(path: String, home: String): List<Pair<String, String>> {
    val out = ArrayDeque<Pair<String, String>>()
    val base = home.trimEnd('/')
    var at: String? = path.trimEnd('/') + "/"
    while (at != null) {
        val clean = at.trimEnd('/')
        if (base.isNotEmpty() && clean == base) { out.addFirst("~" to "$clean/"); break }
        val up = parentPath(at)
        out.addFirst((if (up == null) clean.ifEmpty { "/" } else clean.substringAfterLast('/')) to at)
        at = up
    }
    return out
}

private val kinds: Map<String, ImageVector> by lazy {
    buildMap {
        fun of(icon: ImageVector, ends: String) = ends.split(' ').forEach { put(it, icon) }
        of(Glyphs.FileCode, "kt kts java js mjs cjs ts tsx jsx py rb go rs c h cc cpp hpp cs swift php lua zig ex exs hs ml scala clj vue svelte css scss dart r jl nix tf")
        of(Glyphs.FileImage, "png jpg jpeg gif webp svg ico bmp heic avif tiff")
        of(Glyphs.Play, "mp4 mov mkv webm avi mp3 wav flac ogg m4a")
        of(Glyphs.Archive, "zip tar gz tgz bz2 xz zst 7z rar jar apk deb rpm dmg iso")
        of(Glyphs.Database, "db sqlite sqlite3 sql csv parquet")
        of(Glyphs.SlidersHorizontal, "json yaml yml toml ini conf cfg env xml properties plist")
        of(Glyphs.FileText, "md txt log rst pdf doc docx tex org")
        of(Glyphs.Terminal, "sh bash zsh fish ps1 bat")
        of(Glyphs.KeyRound, "pem key pub crt cer p12 gpg")
        of(Glyphs.Globe, "html htm")
        of(Glyphs.Package, "lock")
    }
}

private val known: Map<String, ImageVector> by lazy {
    buildMap {
        for (n in listOf("package.json", "package-lock.json", "cargo.toml", "go.mod", "pyproject.toml", "gemfile", "pom.xml", "composer.json")) put(n, Glyphs.Package)
        for (n in listOf("dockerfile", "makefile", "justfile")) put(n, Glyphs.Wrench)
        for (n in listOf("readme", "license", "changelog")) put(n, Glyphs.FileText)
    }
}

/** A picture for what a file most likely is, going by its name. */
internal fun fileIcon(name: String): ImageVector {
    val low = name.lowercase()
    return known[low] ?: when {
        low.startsWith(".git") -> Glyphs.Branch
        low.startsWith(".env") -> Glyphs.SlidersHorizontal
        else -> kinds[low.substringAfterLast('.', "")] ?: Glyphs.File
    }
}

/**
 * The folder that [query] leads to, with what's in it. The search is a path whose last part is still being typed, so
 * [onEnter] goes to another folder by writing it there.
 */
@Composable
internal fun folderShown(c: Controller, p: Controller.Place, page: PalettePage.Folder, query: String, onEnter: (String) -> Unit): PaletteShown {
    val input = browserPath(query)
    val folder = if (input == "~") "~/" else input.substringBeforeLast('/', "").let { if ('/' in input) "$it/" else "" }
    val filter = if (input == "~") "" else input.substringAfterLast('/')
    var refresh by remember { mutableIntStateOf(0) }
    var hidden by remember { mutableStateOf(false) }
    var base by remember(p, page, folder, refresh) { mutableStateOf<HostHub.Listing?>(null) }
    var failed by remember(p, page, folder, refresh) { mutableStateOf(false) }
    // The folder before this one stays in view for a moment, because the next is usually there right away.
    var last by remember(p, page) { mutableStateOf<HostHub.Listing?>(null) }
    var slow by remember(p, page, folder, refresh) { mutableStateOf(false) }
    LaunchedEffect(p, page, folder, refresh) { delay(220); slow = true }
    LaunchedEffect(p, page, folder, refresh) {
        try {
            base = p.hub.listDir(p.session.id, p.pane.blockId, folder, page.insert)
            if (base?.status == "ok") last = base
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            failed = true
        }
    }
    val dir = base
    val prefix = if (dir?.truncated == true) filter else ""
    var narrower by remember(dir, prefix) { mutableStateOf<HostHub.Listing?>(null) }
    var prefixFailed by remember(dir, prefix) { mutableStateOf(false) }
    LaunchedEffect(dir, prefix) {
        if (dir != null && prefix.isNotEmpty()) {
            delay(140)
            try {
                narrower = p.hub.listDir(p.session.id, p.pane.blockId, dir.path, page.insert, prefix)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                prefixFailed = true
            }
        }
    }
    val ready = if (prefix.isEmpty()) dir else narrower
    val problem = when {
        failed || prefixFailed -> "Couldn’t read this folder" to "${p.hub.host.name} didn’t answer. Check the connection and try again."
        ready == null -> null
        ready.status == "missing" -> "This folder no longer exists" to "It may have been moved or renamed."
        ready.status == "denied" -> "You can’t open this folder" to "The user that Rex runs as has no access to it."
        ready.status == "not_dir" -> "This isn’t a folder" to "Go up one, and you’ll find it as a file."
        ready.status != "ok" || ready.path.isEmpty() -> "This folder isn’t available" to "Try again, or start from another one."
        else -> null
    }
    val waiting = ready == null && problem == null
    val l = ready?.takeIf { problem == null } ?: last.takeIf { waiting && !slow }
    val spot = l ?: last
    val here = spot?.let { browserPath(it.path) }.orEmpty()
    val home = spot?.let { browserPath(it.home) }.orEmpty()
    fun insert(path: String) {
        if (c.terminal?.target?.blockId != p.pane.blockId || c.place()?.hub !== p.hub) return c.toast("The active pane changed. Try again.")
        if (!insertable(path)) return c.toast("This name contains characters that can’t be typed safely.")
        c.terminal?.send(quote(path))
    }
    fun leaving(f: () -> Unit): () -> Unit = { c.palette = null; f() }
    fun extras(path: String, file: Boolean): List<PaletteExtra> = buildList {
        if (p.hub.state.value.canOpenItems(p.pane)) add(PaletteExtra(if (file) "View in split" else "Browse in split", Glyphs.SplitRight, run = leaving { c.openItem(p, path, file) }))
        if (file) {
            add(PaletteExtra("Download and open…", Glyphs.External, run = leaving { c.downloadFile(p.hub, p.session.id, p.pane.blockId, path) }))
            add(PaletteExtra("Save to Downloads", Glyphs.ArrowDown, run = leaving { c.downloadFile(p.hub, p.session.id, p.pane.blockId, path, save = true) }))
        } else add(PaletteExtra("Open in new tab", Glyphs.NewTab, run = leaving { c.newTab(p.hub, p.session.id, path) }))
        add(PaletteExtra("Insert path", Glyphs.TextCursor, enabled = insertable(path), run = leaving { insert(path) }))
        add(PaletteExtra("Copy path", Glyphs.Copy) { c.copy(path) })
        if (!file && p.pane.hostId == p.hub.state.value.serverHostId && canArchive(path)) add(PaletteExtra("Download as .tar…", Glyphs.Archive, run = leaving {
            c.confirm = Confirm("Download this folder?", "${plainText(path)} and all its contents, including hidden files, will be saved in one archive in Downloads.", "Download", danger = false) {
                c.downloadFile(p.hub, p.session.id, p.pane.blockId, path, archive = true)
            }
        }))
    }
    val hits = remember(l, filter, hidden) {
        l?.entries.orEmpty().filter { hidden || filter.startsWith('.') || !it.name.startsWith('.') }
            .mapNotNull { e -> match(filter, e.name)?.let { e to it } }
            .sortedWith(compareByDescending<Pair<HostHub.DirEntry, Match>> { if (filter.isEmpty()) 0 else it.second.score }.thenBy { it.first.file }.thenBy { it.first.name.lowercase() })
    }
    val dotted = l?.entries.orEmpty().count { it.name.startsWith('.') }
    val inserts = page.insert && !page.browse
    val lines = buildList<PaletteLine> {
        if (l == null) return@buildList
        if (filter.isEmpty()) {
            val name = plainText(here.trimEnd('/').substringAfterLast('/')).ifEmpty { "/" }
            add(PaletteLine.One(PaletteEntry("here", if (inserts) "Insert this folder" else "Open this folder in a new tab", note = plainText(shortenHome(here, home)), icon = PaletteSign(if (inserts) Glyphs.TextCursor else Glyphs.NewTab), extras = extras(here, false), section = name) {
                if (inserts) insert(here) else c.newTab(p.hub, p.session.id, here)
            }))
        }
        for ((e, m) in hits) {
            val path = here.trimEnd('/') + "/" + e.name
            val name = plainText(e.name).ifEmpty { "Unnamed" }
            // The letters that were found are only where the search says if nothing had to be left out of the name.
            val entry = PaletteEntry("file:${e.name}", name, detail = if (e.symlink) "link" else "", icon = PaletteSign(if (e.file) fileIcon(e.name) else Glyphs.Folder), tint = if (e.file) null else rx.accent, leads = false, stay = !e.file, extras = extras(path, e.file)) {
                if (!e.file) onEnter("$path/") else if (page.browse) c.downloadFile(p.hub, p.session.id, p.pane.blockId, path) else insert(path)
            }
            add(PaletteLine.One(entry, PaletteHit(entry, m.score, if (name == e.name) m.at else IntArray(0), IntArray(0))))
        }
        if (l.truncated) add(PaletteLine.Free("more") { PaletteNote("There’s more in this folder. Type the start of a name to find it.") })
    }
    val empty: (@Composable () -> Unit)? = when {
        problem != null -> ({
            EmptyState(problem.first, problem.second, mood = Mood.Asleep, size = 72.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton("Try again", { refresh++ }, height = 44.dp, icon = Glyphs.Refresh)
                    parentPath(folder)?.let { up -> BigButton("Go up", { onEnter(up) }, height = 44.dp, main = false) } ?: BigButton("Home folder", { onEnter("~/") }, height = 44.dp, main = false)
                }
            }
        })
        l == null -> ({ WaitingRows() })
        hits.isEmpty() -> ({
            if (filter.isNotEmpty()) EmptyState("Nothing here is called “$filter”", if (!hidden && dotted > 0 && !filter.startsWith('.')) "Hidden files weren’t searched." else null, size = 72.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton("Show the whole folder", { onEnter(folder) }, height = 44.dp, main = false)
                    if (!hidden && dotted > 0) BigButton("Search hidden", { hidden = true }, height = 44.dp, main = false)
                }
            } else EmptyState(if (dotted > 0) "Only hidden files here" else "This folder is empty", size = 72.dp) {
                if (dotted > 0) BigButton("Show hidden files", { hidden = true }, height = 44.dp, main = false, icon = Glyphs.Eye)
                else BigButton("Look again", { refresh++ }, height = 44.dp, main = false, icon = Glyphs.Refresh)
            }
        })
        else -> null
    }
    return PaletteShown(
        listOf(PaletteSection(null, lines)), empty = empty, own = true,
        strip = {
            Crumbs(if (here.isEmpty()) emptyList() else crumbs(here, home)) { onEnter(it) }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallChip("Working directory", Glyphs.Terminal) { onEnter("") }
                SmallChip("Home", Glyphs.FolderOpen) { onEnter("~/") }
                SmallChip("Hidden files", if (hidden) Glyphs.Eye else Glyphs.EyeOff, hidden) { hidden = !hidden }
                SmallChip("Refresh", Glyphs.Refresh) { refresh++ }
            }
        },
    )
}

/** Where the folder is, as steps that lead back up. The end of it is what matters, so that's what shows. */
@Composable
private fun Crumbs(path: List<Pair<String, String>>, onGo: (String) -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(path, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).horizontalScroll(scroll).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        path.forEachIndexed { i, (name, at) ->
            val last = i == path.lastIndex
            val source = remember { MutableInteractionSource() }
            if (i > 0 && path[i - 1].first != "/") Text("/", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalMono.current), color = rx.tertiary)
            Box(
                Modifier.springy(source, 0.94f).clip(CircleShape).clickable(source, LocalIndication.current, !last, role = Role.Button) { onGo(at) }.heightIn(min = 40.dp).padding(horizontal = 7.dp)
                    .semantics { contentDescription = if (last) "In $name" else "Go to $name" }, contentAlignment = Alignment.Center,
            ) { Text(plainText(name), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalMono.current, fontSize = 13.sp), color = if (last) rx.content else rx.secondary, maxLines = 1) }
        }
    }
}

/** A chip small enough for a few of them over the search. With [on] it's one that can be on or off. */
@Composable
internal fun SmallChip(text: String, icon: ImageVector, on: Boolean? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    val back by androidx.compose.animation.animateColorAsState(if (on == true) rx.accentSoft else rx.control, moving(Motion.tint()), label = "chip")
    val ink by androidx.compose.animation.animateColorAsState(if (on == true) rx.accent else rx.secondary, moving(Motion.tint()), label = "chip ink")
    Row(
        Modifier.springy(source, 0.94f).clip(CircleShape).background(back)
            .then(if (on != null) Modifier.toggleable(on, source, LocalIndication.current, role = Role.Switch) { feel(if (it) Feel.On else Feel.Off); onClick() } else Modifier.clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick))
            .heightIn(min = 36.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        SwapIcon(icon, ink, Modifier.padding(end = 7.dp).size(14.dp))
        Text(text, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = ink, maxLines = 1)
    }
}
