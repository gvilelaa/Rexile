package dev.rexile.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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

/** Keep results scoped to the request. Old rows must never respond to Enter while the next folder loads. */
@Composable
private fun listing(p: Controller.Place, files: Boolean, folder: String, refresh: Int, prefix: String = ""): Result<HostHub.Listing>? =
    key(folder, refresh, prefix) {
        var result by remember { mutableStateOf<Result<HostHub.Listing>?>(null) }
        LaunchedEffect(Unit) {
            if (prefix.isNotEmpty()) delay(140)
            result = try {
                Result.success(p.hub.listDir(p.session.id, p.pane.blockId, folder, files, prefix))
            } catch (e: Exception) {
                // A timeout inside listDir is a retryable error. Leaving this folder cancels the effect itself.
                currentCoroutineContext().ensureActive()
                Result.failure(e)
            }
        }
        result
    }

@Composable
internal fun folderShown(c: Controller, p: Controller.Place, page: PalettePage.Folder, query: String, onEnter: (String) -> Unit): PaletteShown =
    key(p.hub, p.session.id, p.pane.blockId, page) {
        folderContents(c, p, page, query, onEnter)
    }

@Composable
private fun folderContents(c: Controller, p: Controller.Place, page: PalettePage.Folder, query: String, onEnter: (String) -> Unit): PaletteShown {
    val (folder, filter) = browserQuery(query)
    var refresh by remember { mutableIntStateOf(0) }
    var hidden by remember { mutableStateOf(false) }
    val history = remember { mutableStateListOf<String>() }
    val feel = LocalFeel.current
    val enter by rememberUpdatedState(onEnter)
    fun go(path: String) {
        if (path == query) return
        if (history.lastOrNull() == query) history.removeAt(history.lastIndex)
        if (history.lastOrNull() == path) history.removeAt(history.lastIndex) else history.add(query)
        feel(Feel.Tick)
        enter(path)
    }
    val host = p.hub.state.collectAsStateWithLifecycle()
    // Output from an unrelated terminal need not rebuild a large directory.
    val access by remember(host, p.pane) {
        derivedStateOf(structuralEqualityPolicy()) {
            val st = host.value
            Triple(st.link == LinkState.Online, st.canOpenItems(p.pane), p.pane.hostId == st.serverHostId)
        }
    }
    val (online, split, local) = access
    val base = if (online) listing(p, page.insert, folder, refresh) else null
    val dir = base?.getOrNull()
    val problem = when {
        !online -> "Waiting for ${p.hub.host.name}" to "This folder will reload when the host reconnects."
        base?.isFailure == true -> "Couldn’t read this folder" to "Check the connection and try again."
        dir == null -> null
        dir.status == "missing" -> "Folder not found" to "Check the path. The folder may have moved."
        dir.status == "denied" -> "You can’t open this folder" to "The user that Rex runs as has no access to it."
        dir.status == "not_dir" -> "This isn’t a folder" to "Go up one level to see it as a file."
        dir.status != "ok" || dir.path.isEmpty() -> "This folder isn’t available" to "Try again, or start from another folder."
        else -> null
    }
    val here = if (problem == null && dir != null) browserFolder(dir.path) else folder
    val home = dir?.home?.takeIf { it.isNotEmpty() }?.let(::browserFolder).orEmpty()
    val up = parentPath(here)
    val narrow = problem == null && dir?.truncated == true && filter.isNotEmpty()
    val extra = if (narrow) listing(p, page.insert, here, refresh, filter) else null
    val more = extra?.getOrNull()?.takeIf { it.status == "ok" && it.path.isNotEmpty() && browserFolder(it.path) == here }
    val searching = narrow && extra == null
    val partial = narrow && !searching && more == null
    val hits = remember(dir, more, filter, hidden) {
        browserHits(dir?.entries.orEmpty(), more?.entries.orEmpty(), filter, hidden)
    }
    val hasHidden = !hidden && !filter.startsWith('.') && hits.isEmpty() &&
        (dir?.entries?.any { it.name.startsWith('.') } == true || more?.entries?.any { it.name.startsWith('.') } == true)
    val inserts = page.insert && !page.browse
    var selection by remember { mutableStateOf<Set<String>?>(null) }
    var reviewing by remember { mutableStateOf(false) }
    val selected = selection.orEmpty()
    val selecting = selection != null
    fun cancelSelection() {
        feel(Feel.Off)
        reviewing = false
        selection = null
    }
    fun toggle(path: String) {
        if (!insertable(path)) return c.toast("This name contains characters that can’t be typed safely.")
        val current = selection.orEmpty()
        feel(if (path in current) Feel.Off else Feel.On)
        selection = if (path in current) (current - path).ifEmpty { null } else current + path
    }
    fun insert(paths: Collection<String>) {
        val terminal = c.terminal
        val target = Screen.Terminal(p.hub.host.id, p.session.id, p.pane.blockId)
        if (terminal?.target != target || c.current != target || c.place()?.hub !== p.hub) return c.toast("The active pane changed. Try again.")
        if (p.hub.state.value.link != LinkState.Online) return c.toast("Wait for the host to reconnect.")
        val text = shellPaths(paths) ?: return c.toast("This name contains characters that can’t be typed safely.")
        terminal.send(text)
        c.palette = null
    }
    fun leaving(f: () -> Unit): () -> Unit = { c.palette = null; f() }
    fun extras(path: String, file: Boolean): List<PaletteExtra> = buildList {
        val safe = insertable(path)
        if (page.insert) {
            val action = if (path in selected) "Deselect" else if (file) "Select file" else "Select folder"
            add(PaletteExtra(action, Glyphs.CircleCheck, enabled = safe) { toggle(path) })
        }
        // The keyboard can leave too little room for the strip. Keep the batch actions within reach.
        if (selecting) {
            if (selected.isNotEmpty()) add(PaletteExtra("Review (${selected.size})", Glyphs.ListTree) { reviewing = true })
            add(PaletteExtra("Copy path", Glyphs.Copy) { c.copy(path) })
            add(PaletteExtra("Cancel selection", Glyphs.Close, run = ::cancelSelection))
            return@buildList
        }
        if (split) add(PaletteExtra(if (file) "View in split" else "Browse in split", Glyphs.SplitRight, run = leaving { c.openItem(p, path, file) }))
        if (file) {
            add(PaletteExtra("Download and open…", Glyphs.External, run = leaving { c.downloadFile(p.hub, p.session.id, p.pane.blockId, path) }))
            add(PaletteExtra("Save to Downloads", Glyphs.ArrowDown, run = leaving { c.downloadFile(p.hub, p.session.id, p.pane.blockId, path, save = true) }))
        } else add(PaletteExtra("Open in new tab", Glyphs.NewTab, run = leaving { c.newTab(p.hub, p.session.id, path) }))
        add(PaletteExtra("Insert path", Glyphs.TextCursor, enabled = safe) { insert(listOf(path)) })
        add(PaletteExtra("Copy path", Glyphs.Copy) { c.copy(path) })
        if (!file && local && parentPath(path) != null && canArchive(path)) add(PaletteExtra("Download as .tar…", Glyphs.Archive, run = leaving {
            c.confirm = Confirm("Download this folder?", "${plainText(path)} and all its contents, including hidden files, will be saved in one archive in Downloads.", "Download", danger = false) {
                c.downloadFile(p.hub, p.session.id, p.pane.blockId, path, archive = true)
            }
        }))
    }
    fun retry() { if (online) refresh++ else p.hub.nudge() }
    // Opening a sheet or moving the keyboard should not rebuild every row and its action menu.
    val accent = rx.accent
    val rows = remember(hits, query, here, selection, split, local, accent, feel, c) {
        val noMatch = IntArray(0)
        hits.map { (e, m) ->
            val path = here.trimEnd('/') + "/" + e.name
            val name = plainText(e.name).ifEmpty { "Unnamed" }
            val entry = PaletteEntry(
                "file:$path", name, detail = if (e.symlink) "link" else "", icon = PaletteSign(if (e.file) fileIcon(e.name) else Glyphs.Folder),
                tint = if (e.file) null else accent, leads = !e.file, chosen = path in selected,
                stay = !e.file || selecting || inserts, extras = extras(path, e.file),
            ) {
                when {
                    !e.file -> go("$path/")
                    selecting -> toggle(path)
                    page.browse -> c.downloadFile(p.hub, p.session.id, p.pane.blockId, path)
                    else -> insert(listOf(path))
                }
            }
            // Highlight only when sanitizing the display name hasn't moved the letters.
            PaletteLine.One(entry, PaletteHit(entry, m.score, if (name == e.name) m.at else noMatch, noMatch))
        }
    }
    val lines = buildList<PaletteLine> {
        if (problem != null) {
            add(PaletteLine.Free("problem") {
                EmptyState(problem.first, problem.second, mood = Mood.Asleep, size = 60.dp) {
                    BigButton("Try again", ::retry, height = 44.dp, icon = Glyphs.Refresh)
                    if (online) BigButton(if (up == null) "Home folder" else "Go up", { go(up ?: "~/") }, Modifier.padding(top = 8.dp), height = 44.dp, main = false)
                }
            })
            return@buildList
        }
        if (dir == null) return@buildList
        if (filter.isEmpty()) {
            val title = when {
                selecting -> if (here in selected) "Deselect this folder" else "Select this folder"
                inserts -> "Insert this folder"
                else -> "Open this folder in a new tab"
            }
            val icon = when {
                selecting -> Glyphs.CircleCheck
                inserts -> Glyphs.TextCursor
                else -> Glyphs.NewTab
            }
            add(PaletteLine.One(PaletteEntry("here", title, note = plainText(shortenHome(here, home)), icon = PaletteSign(icon),
                chosen = here in selected, stay = selecting || inserts, extras = extras(here, false)) {
                when {
                    selecting -> toggle(here)
                    inserts -> insert(listOf(here))
                    else -> c.newTab(p.hub, p.session.id, here)
                }
            }))
        }
        addAll(rows)
        when {
            searching -> add(PaletteLine.Free("search") { PaletteNote("Searching the rest of this folder…") })
            partial -> add(PaletteLine.Free("partial") {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    PaletteNote("Couldn’t search the rest of this folder.")
                    BigButton("Try again", ::retry, height = 44.dp, main = false)
                }
            })
            hits.isEmpty() -> add(PaletteLine.Free("empty") {
                val title = when {
                    filter.isNotEmpty() -> "No matching names"
                    hasHidden -> "Only hidden items here"
                    !page.insert -> "No subfolders here"
                    else -> "This folder is empty"
                }
                val hint = when {
                    narrow -> "In large folders, try the start of a name."
                    hasHidden && filter.isNotEmpty() -> "Hidden items weren’t searched."
                    else -> null
                }
                EmptyState(title, hint, size = 56.dp) {
                    if (hasHidden) BigButton("Show hidden", { hidden = true }, height = 44.dp, main = false, icon = Glyphs.Eye)
                    if (filter.isNotEmpty()) BigButton("Clear filter", { go(folder) }, Modifier.padding(top = if (hasHidden) 8.dp else 0.dp), height = 44.dp, main = false)
                    else if (!hasHidden) BigButton("Refresh", ::retry, height = 44.dp, main = false, icon = Glyphs.Refresh)
                }
            })
            (more ?: dir).truncated -> add(PaletteLine.Free("more") { PaletteNote("There’s more in this folder. Type the start of a name to find it.") })
        }
    }
    fun copySelection() { shellPaths(selected)?.let { c.copy(it) } }
    if (reviewing && selected.isNotEmpty()) SelectedPaths(selected, { reviewing = false }, ::copySelection, { path ->
        toggle(path)
        if (selected.size == 1) reviewing = false
    }) { insert(selected) }
    return PaletteShown(
        listOf(PaletteSection(null, lines)), empty = if (dir == null && problem == null) ({ WaitingRows() }) else null, own = true,
        // Enter must not open the first child of a pasted folder or a partial match while results arrive.
        autoSelect = browserAutoSelect(filter, hits.firstOrNull()?.first?.name, searching || partial),
        strip = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                history.lastOrNull { it != query }?.let { back -> IconTap(Glyphs.ArrowLeft, "Back to previous search", { go(back) }) }
                IconTap(Glyphs.ArrowUp, "Go to parent folder", { up?.let(::go) }, enabled = up != null)
                val path = remember(here, home) { if (here.isEmpty()) emptyList() else crumbs(here, home) }
                Crumbs(path, Modifier.weight(1f), if (filter.isEmpty()) null else folder, ::go)
                IconTap(Glyphs.Copy, "Copy folder path", { c.copy(here) }, enabled = dir != null && problem == null)
            }
            val scroll = key(selecting, selected.isEmpty()) { rememberScrollState() }
            Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selecting) {
                    IconTap(Glyphs.Close, "Cancel selection", ::cancelSelection)
                    if (selected.isEmpty()) Text("Select paths", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelLarge, color = rx.secondary)
                    else {
                        SmallChip("Review (${selected.size})", Glyphs.ListTree) { reviewing = true }
                        SmallChip("Insert", Glyphs.TextCursor) { insert(selected) }
                        SmallChip("Copy for shell", Glyphs.Copy, onClick = ::copySelection)
                    }
                } else if (page.insert) SmallChip("Select", Glyphs.CheckCheck) { feel(Feel.On); selection = emptySet() }
                SmallChip("Home", Glyphs.FolderOpen) { go("~/") }
                SmallChip("Hidden files", if (hidden) Glyphs.Eye else Glyphs.EyeOff, hidden) { hidden = !hidden }
                SmallChip("Working directory", Glyphs.Terminal) { go("") }
                SmallChip("Refresh", Glyphs.Refresh) { retry() }
            }
        },
    )
}

@Composable
private fun SelectedPaths(paths: Set<String>, close: () -> Unit, copy: () -> Unit, remove: (String) -> Unit, insert: () -> Unit) {
    RexSheet(close, "Selected paths", "Paths are inserted in the order you chose them.", scroll = false,
        actions = { IconTap(Glyphs.Copy, "Copy for shell", copy) },
    ) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            items(paths.toList(), key = { it }) { path ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(path, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalMono.current))
                    IconTap(Glyphs.Close, "Remove $path", { remove(path) }, reach = 48.dp)
                }
            }
        }
        BigButton("Insert ${count(paths.size, "path")}", insert, Modifier.fillMaxWidth().padding(top = 12.dp), Glyphs.TextCursor)
    }
}

/** Where the folder is, as steps that lead back up. The end of it is what matters, so that's what shows. */
@Composable
private fun Crumbs(path: List<Pair<String, String>>, modifier: Modifier, clearTo: String?, onGo: (String) -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(modifier.heightIn(min = 44.dp).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
        path.forEachIndexed { i, (raw, at) ->
            val name = plainText(raw).ifEmpty { "Unnamed" }
            val last = i == path.lastIndex
            val source = remember { MutableInteractionSource() }
            if (i > 0 && path[i - 1].first != "/") Text("/", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalMono.current), color = rx.tertiary)
            val spoken = when {
                at == "/" -> "root folder"
                i == 0 && name == "~" -> "home folder"
                else -> name
            }
            // Keep the user's relative prefix when clearing a filter, and reuse that directory listing.
            val target = if (last) clearTo else at
            Box(
                Modifier.springy(source, 0.94f).clip(CircleShape)
                    .then(if (target != null) Modifier.clickable(source, LocalIndication.current, role = Role.Button) { onGo(target) } else Modifier)
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp).padding(horizontal = 7.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = when {
                            !last -> "Go to $spoken"
                            clearTo != null -> "Clear filter in $spoken"
                            else -> "In $spoken"
                        }
                    }, contentAlignment = Alignment.Center,
            ) { Text(name, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalMono.current, fontSize = 13.sp), color = if (last) rx.content else rx.secondary, maxLines = 1) }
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
            .heightIn(min = 44.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        SwapIcon(icon, ink, Modifier.padding(end = 7.dp).size(14.dp))
        Text(text, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = ink, maxLines = 1)
    }
}
