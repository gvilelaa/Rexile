package dev.rexile.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.HostHub
import dev.rexile.core.HostState
import dev.rexile.core.LabelKind
import dev.rexile.core.LinkState
import dev.rexile.core.Pane
import dev.rexile.core.Programs
import dev.rexile.core.SessionView
import dev.rexile.core.StreamState
import dev.rexile.core.Tab
import dev.rexile.term.Fonts
import dev.rexile.term.TermTheme
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TerminalScreen(c: Controller, at: Screen.Terminal, embedded: Boolean = false) {
    val hub = c.graph.hub(at.hostId)
    if (hub == null) {
        LaunchedEffect(Unit) { c.home() }
        return
    }
    val st by hub.state.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val theme = LocalTermTheme.current
    val found = st.findBlock(at.blockId)
    var active by remember { mutableStateOf<TerminalView?>(null) }
    var composer by remember { mutableStateOf<String?>(null) }
    var background by remember { mutableIntStateOf(theme.background) }
    val keyboardUp = WindowInsets.isImeVisible
    val bg = Color(background)
    val dark = TermTheme.luminance(background) < 0.5

    StatusBarStyle(dark, active = !embedded)
    LaunchedEffect(theme) { background = theme.background }
    // Something closed this pane elsewhere, such as "exit" typed in the shell.
    LaunchedEffect(found == null, st.link) {
        if (found == null && st.link == LinkState.Online) {
            delay(1_500)
            if (hub.state.value.findBlock(at.blockId) == null && c.current == at) {
                val s = hub.state.value.views[at.sessionId]
                val next = s?.tabs?.firstNotNullOfOrNull { it.primary }
                c.graph.closeTerminal(at.blockId)
                if (next != null) c.switchTo(next.blockId) else c.back()
            }
        }
    }
    LaunchedEffect(at.blockId) { hub.markRead(at.blockId) }
    val up by rememberUpdatedState(keyboardUp)
    val view by rememberUpdatedState(active)
    DisposableEffect(Unit) {
        onDispose {
            c.keyboardWasUp = up
            view?.hideKeyboard()
        }
    }
    LaunchedEffect(active != null) {
        if (active != null && c.keyboardWasUp && settings.keepKeyboardOpen && !settings.manualKeyboard) active?.showKeyboard()
        c.keyboardWasUp = false
    }
    DisposableEffect(active) {
        c.terminal = object : TerminalActions {
            override fun showKeyboard() { active?.showKeyboard() }
            override fun paste() { active?.pasteClipboard() }
            override fun selectAll() { active?.selectAll() }
            override fun openComposer(text: String) { composer = text }
            override fun send(text: String) { active?.session()?.type(text) }
        }
        onDispose { c.terminal = null }
    }
    LaunchedEffect(c.shares, c.sharedText) { if (c.shares.isNotEmpty() || c.sharedText != null) composer = c.sharedText.orEmpty().also { c.sharedText = null } }

    val session = found?.first
    val tab = found?.second
    Column(Modifier.fillMaxSize().background(bg).statusBarsPadding().imePadding()) {
        Header(c, hub, st, at, session, tab, found?.third, dark, embedded)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val wide = maxWidth >= 640.dp && (tab?.panes?.size ?: 1) > 1 && tab?.zoomedBlock == null
            if (wide && session != null && tab != null) {
                PaneLayout(c, hub, session, tab, at.blockId, settings.barKeys.hashCode(), { active = it }) { background = it }
            } else {
                AnimatedContent(
                    at.blockId, transitionSpec = {
                        val d = c.direction
                        (slideInHorizontally(tween(220)) { it * d } + fadeIn(tween(160))) togetherWith (slideOutHorizontally(tween(220)) { -it * d } + fadeOut(tween(160)))
                    }, label = "pane",
                ) { block ->
                    PaneView(c, hub, at.sessionId, block, focused = block == at.blockId, onView = { if (block == at.blockId) active = it }, onBackground = { if (block == at.blockId) background = it }, onSwipe = c::step)
                }
            }
            if (!keyboardUp && session != null && tab != null) {
                PaneSwitcher(c, hub, st, session, at.blockId, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp))
            }
        }
        Box(Modifier.background(MaterialTheme.colorScheme.surfaceContainer).then(if (keyboardUp) Modifier else Modifier.navigationBarsPadding())) {
            KeyBar(active, settings, keyboardUp, { composer = "" }, { c.palette = true })
        }
    }
    composer?.let { text ->
        Composer(c, hub, at.sessionId, at.blockId, text) {
            composer = null
            if (settings.keepKeyboardOpen && !settings.manualKeyboard) active?.showKeyboard()
        }
    }
}

@Composable
private fun StatusBarStyle(dark: Boolean, active: Boolean) {
    val view = LocalView.current
    val system = MaterialTheme.colorScheme.background
    DisposableEffect(dark, active) {
        val window = (view.context as? android.app.Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        if (active) bars?.isAppearanceLightStatusBars = !dark
        onDispose { bars?.isAppearanceLightStatusBars = (system.red + system.green + system.blue) / 3 > 0.5f }
    }
}

@Composable
private fun Header(c: Controller, hub: HostHub, st: HostState, at: Screen.Terminal, s: SessionView?, tab: Tab?, pane: Pane?, dark: Boolean, embedded: Boolean) {
    val info = st.blocks[at.blockId]
    val program = Programs.find(info)
    val ink = if (dark) Color(0xFFF1F4F5) else Color(0xFF1C2320)
    val chip = ink.copy(alpha = if (dark) 0.13f else 0.08f)
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!embedded) RoundButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back to sessions", { c.back() }, size = 42.dp, container = chip, tint = ink)
        Row(
            Modifier.weight(1f).padding(horizontal = 10.dp).clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "Show tab overview") { s?.let { c.push(Screen.Overview(hub.host.id, it.id)) } }.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProgramTile(program, 28.dp, tab?.panes?.filter { it.blockId != at.blockId }?.map { Programs.find(st.blocks[it.blockId]) }.orEmpty())
            Column(Modifier.padding(start = 12.dp)) {
                Text(
                    buildAnnotatedString {
                        append(program.name.ifEmpty { pane?.label ?: "Terminal" })
                        info?.cwd?.let { withStyle(SpanStyle(color = ink.copy(alpha = 0.55f), fontWeight = FontWeight.Normal)) { append("  $it") } }
                    },
                    color = ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(listOfNotNull(s?.label, hub.host.name).joinToString(" · "), color = ink.copy(alpha = 0.55f), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            RoundButton(Icons.Rounded.MoreHoriz, "More actions", { menu = true }, size = 42.dp, container = chip, tint = ink)
            DropdownMenu(menu, { menu = false }) {
                @Composable
                fun item(title: String, name: String, danger: Boolean = false) {
                    val a = c.actions.first { it.name == name }
                    DropdownMenuItem({ Text(title, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) }, { menu = false; a.run(null) }, enabled = a.enabled())
                }
                DropdownMenuItem({ Text("Command Palette…") }, { menu = false; c.palette = true })
                HorizontalDivider()
                item("New tab", "tab.new")
                item("Split right", "pane.split_right")
                item("Split down", "pane.split_down")
                item("New floating pane", "pane.new_floating")
                HorizontalDivider()
                item("Open composer", "composer.open")
                if (pane != null && s != null) DropdownMenuItem({ Text("Rename pane…") }, { menu = false; c.rename = RenameRequest(hub, LabelKind.Pane, s.id, pane.blockId, pane.label) })
                item("Hand off…", "pane.handoff")
                item("Copy session link", "session.copy_link")
                info?.ports?.take(4)?.forEach { p -> DropdownMenuItem({ Text("Open localhost:$p") }, { menu = false; c.openLink(hub, "http://localhost:$p") }) }
                HorizontalDivider()
                item("Clear terminal", "terminal.clear")
                item("Close pane", "pane.close", danger = true)
            }
        }
    }
}

/** One terminal, with whatever covers it while it isn't live. */
@Composable
fun PaneView(
    c: Controller, hub: HostHub, sessionId: String, blockId: String, focused: Boolean, onView: (TerminalView) -> Unit, onBackground: (Int) -> Unit,
    onSwipe: (Int) -> Unit, onFocus: () -> Unit = {}, modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val theme = LocalTermTheme.current
    val session = remember(blockId, hub) { c.graph.terminal(hub, sessionId, blockId) }
    val stream by session.state.collectAsStateWithLifecycle()
    val native by session.terminal.collectAsStateWithLifecycle()
    val error by session.error.collectAsStateWithLifecycle()
    val st by hub.state.collectAsStateWithLifecycle()
    val foreground by c.graph.foreground.collectAsStateWithLifecycle()
    val fonts = remember(settings.font) { Fonts.load(context, c.graph.store.fontDir, settings.font) }
    var fit by remember(blockId) { mutableStateOf(settings.resizeOnOpen) }
    val owner = st.findBlock(blockId)?.third?.owner
    val elsewhere = !fit && owner != null && owner != hub.clientId
    val view = remember(blockId) { TerminalView(context) }

    DisposableEffect(blockId) {
        hub.visibleBlocks.value += blockId
        onDispose { hub.visibleBlocks.value -= blockId }
    }
    // Hold the size only while it's on screen, so the desktop gets its layout back on leaving.
    DisposableEffect(blockId, fit, foreground) {
        session.setOwning(fit && foreground)
        onDispose { session.setOwning(false) }
    }
    LaunchedEffect(focused, view) { if (focused) { onView(view); view.requestFocus() } }
    LaunchedEffect(session) { session.bell.collect { view.performHapticFeedback(android.view.HapticFeedbackConstants.REJECT) } }
    LaunchedEffect(native) { view.invalidate() }

    Box(modifier.fillMaxSize()) {
        AndroidView(
            factory = { view },
            update = { v ->
                v.configure(settings, theme, fonts)
                v.attach(session)
                v.onBackground = onBackground
                v.host = object : TerminalView.Host {
                    override fun onSwipe(direction: Int) = onSwipe(direction)
                    override fun onPinchIn() = c.push(Screen.Overview(hub.host.id, sessionId))
                    override fun onOpenLink(uri: String) = c.openLink(hub, uri)
                    override fun onDownload(path: String) { c.downloadFile(hub, sessionId, blockId, path) }
                }
                v.setOnFocusChangeListener { _, has -> if (has) onFocus() }
            },
            modifier = Modifier.fillMaxSize().semantics { contentDescription = "Terminal" },
        )
        if (elsewhere) {
            Surface(onClick = { fit = true }, Modifier.align(Alignment.TopCenter).padding(top = 8.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 3.dp) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(16.dp))
                    Text("Sized for another device. Fit to this one", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        val waiting = stream != StreamState.Live
        AnimatedVisibility(waiting, Modifier.align(Alignment.Center), enter = fadeIn(tween(250, delayMillis = 350)), exit = fadeOut()) {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f), shadowElevation = 6.dp) {
                Column(Modifier.widthIn(max = 300.dp).padding(horizontal = 22.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    when (stream) {
                        StreamState.Ended -> Text("This terminal ended.", style = MaterialTheme.typography.titleSmall)
                        else -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (stream != StreamState.Failed) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(
                                    when {
                                        stream == StreamState.Failed -> "Can't show this terminal"
                                        st.link != LinkState.Online -> "Reconnecting to ${hub.host.name}…"
                                        else -> "Opening…"
                                    },
                                    Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleSmall,
                                )
                            }
                            val why = error ?: st.error.takeIf { st.link == LinkState.Failed }
                            if (why != null) {
                                Text(why, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                                TextButton({ session.retry(); hub.nudge() }) { Text("Try again") }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Tablets and unfolded phones draw the tab as the desktop does: splits, with floating panes on top. */
@Composable
private fun PaneLayout(c: Controller, hub: HostHub, s: SessionView, tab: Tab, focused: String, version: Int, onView: (TerminalView) -> Unit, onBackground: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        tab.panes.filter { it.isTerminal && !it.minimized }.sortedBy { it.floating }.forEach { p ->
            key(p.blockId, version) {
                val isFocused = p.blockId == focused
                val edge = if (isFocused) MaterialTheme.colorScheme.primary.copy(alpha = 0.75f) else MaterialTheme.colorScheme.outlineVariant
                val shape = RoundedCornerShape(if (p.floating) 14.dp else 8.dp)
                Box(
                    Modifier.offset(w * p.rect.x, h * p.rect.y).size(w * p.rect.w, h * p.rect.h).padding(2.dp).clip(shape)
                        .background(Color(LocalTermTheme.current.background)).border(if (isFocused) 1.5.dp else 1.dp, edge, shape).padding(1.dp),
                ) {
                    PaneView(
                        c, hub, s.id, p.blockId, isFocused, onView, { if (isFocused) onBackground(it) }, onSwipe = {},
                        onFocus = { if (c.place()?.pane?.blockId != p.blockId) { c.switchTo(p.blockId); hub.post("session.focus_block") { put("session_id", kotlinx.serialization.json.JsonPrimitive(s.id)); put("block_id", kotlinx.serialization.json.JsonPrimitive(p.blockId)) } } },
                    )
                }
            }
        }
    }
}

/** The pill of programs at the bottom: every pane of the session, one tap away. */
@Composable
private fun PaneSwitcher(c: Controller, hub: HostHub, st: HostState, s: SessionView, current: String, modifier: Modifier) {
    val panes = s.tabs.flatMap { it.panes }.filter { it.isTerminal }
    val dark = LocalTermTheme.current.isDark
    val back = if (dark) Color(0xE6262D33) else Color(0xF2FFFFFF)
    Row(modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (panes.size > 1) Surface(shape = CircleShape, color = back, shadowElevation = 4.dp) {
            Row(Modifier.widthIn(max = 250.dp).horizontalScroll(rememberScrollState()).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                panes.forEachIndexed { i, p ->
                    val info = st.blocks[p.blockId]
                    val prog = Programs.find(info)
                    val on = p.blockId == current
                    Box(
                        Modifier.clip(CircleShape).background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.28f) else Color.Transparent)
                            .clickable(onClickLabel = "Show ${prog.name}") {
                                val from = panes.indexOfFirst { it.blockId == current }
                                c.switchTo(p.blockId, towards = if (i >= from) 1 else -1)
                                c.attempt { hub.focusBlock(s.id, p.blockId) }
                            }.padding(horizontal = 8.dp, vertical = 5.dp),
                    ) { ProgramTile(prog, 22.dp, dot = info?.unread == true) }
                }
            }
        }
        RoundButton(Icons.Rounded.Add, "New tab", { c.actions.first { it.name == "tab.new" }.run(null) }, size = 38.dp, container = back, tint = if (dark) Color.White else Color(0xFF1C2320))
    }
}
