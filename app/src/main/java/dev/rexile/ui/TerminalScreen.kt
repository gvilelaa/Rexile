package dev.rexile.ui

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.TransformOrigin
import dev.rexile.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.runtime.*
import androidx.compose.foundation.*
import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.term.Fonts
import dev.rexile.term.TermTheme
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Colors for what sits on the terminal's own background, which a program may have changed. */
class Ink(val back: Color) {
    val dark = TermTheme.luminance(back.toArgbInt()) < 0.5
    val text = if (dark) Color(0xFFF0F3F6) else Color(0xFF1B1F24)
    val soft = text.copy(alpha = 0.6f)
    val faint = text.copy(alpha = 0.4f)
    val chip = text.copy(alpha = if (dark) 0.1f else 0.065f)
    val pressed = text.copy(alpha = if (dark) 0.22f else 0.15f)
}

private fun Color.toArgbInt() = (0xFF shl 24) or ((red * 255).toInt() shl 16) or ((green * 255).toInt() shl 8) or (blue * 255).toInt()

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
    var ownKeys by remember { mutableStateOf<Pair<String, String>?>(null) }
    val theme = LocalTermTheme.current
    val found = st.findBlock(at.blockId)
    var active by remember { mutableStateOf<TerminalView?>(null) }
    val shell = found?.third?.creator == dev.rexile.core.TERMINAL
    var composer by remember(at) { mutableStateOf<String?>(null) }
    val covered = remember { Covered() }
    var finding by remember { mutableStateOf(false) }
    var background by remember { mutableIntStateOf(theme.background) }
    var atEnd by remember { mutableStateOf(true) }
    var zoom by remember { mutableStateOf<Float?>(null) }
    // Where the keyboard is going, not where it is, so that what changes with it moves along.
    val keyboardUp = WindowInsets.imeAnimationTarget.getBottom(LocalDensity.current) > 0
    val ink = remember(background) { Ink(Color(background)) }

    StatusBarStyle(c, ink.dark, active = !embedded)
    LaunchedEffect(theme) { background = theme.background }
    // The block ID survives a transfer to another session, but requests must use its new session.
    LaunchedEffect(at, found?.first?.id) {
        val sid = found?.first?.id
        if (sid != null && sid != at.sessionId && c.current == at) c.switchTo(at.blockId, sid)
    }
    // Something closed this pane elsewhere, such as "exit" typed in the shell.
    LaunchedEffect(found == null, st.link) {
        if (found == null && st.link == LinkState.Online) {
            delay(1_500)
            if (hub.state.value.findBlock(at.blockId) == null && c.current == at) {
                val s = hub.state.value.views[at.sessionId]
                val next = s?.tabs?.firstNotNullOfOrNull { it.primary }
                c.graph.closeTerminal(at.hostId, at.blockId)
                if (next != null) c.switchTo(next.blockId) else c.back()
            }
        }
    }
    LaunchedEffect(at.blockId) {
        hub.markRead(at.blockId)
        finding = false
        atEnd = true
    }
    val up by rememberUpdatedState(keyboardUp)
    val window = LocalView.current
    DisposableEffect(Unit) {
        onDispose {
            c.keyboardWasUp = up
            // Through the window, because the terminal's own view may be gone from it already.
            window.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(window.windowToken, 0)
        }
    }
    LaunchedEffect(active != null) {
        if (active != null && c.keyboardWasUp && settings.keepKeyboardOpen && !settings.manualKeyboard) active?.showKeyboard()
        c.keyboardWasUp = false
    }
    DisposableEffect(active, at) {
        val v = active
        val actions = object : TerminalActions {
            override val target get() = v?.session()?.let { Screen.Terminal(it.hub.host.id, it.sessionId, it.blockId) }
            override val focused get() = v?.isFocused == true && v.hasWindowFocus()
            override fun showKeyboard() { v?.showKeyboard() }
            override fun hideKeyboard() { v?.hideKeyboard() }
            override fun paste() { v?.pasteClipboard() }
            override val hasSelection get() = v?.hasSelection == true
            override fun copy() { v?.copySelection() }
            override fun selectAll() { v?.selectAll() }
            override fun openComposer(text: String) { composer = text }
            override fun send(text: String) { v?.session()?.type(text) }
            override fun key(k: KeyInput, prefix: List<String>) { v?.session()?.key(k, prefix) }
            override fun find() { finding = true }
            override fun findStep(older: Boolean) { if (finding) v?.findStep(older) else finding = true }
            override fun scroll(to: ScrollTo) {
                when (to) {
                    ScrollTo.Start -> v?.jumpToStart()
                    ScrollTo.End -> v?.jumpToEnd()
                    is ScrollTo.Lines -> v?.scrollLines(to.count)
                    is ScrollTo.Pages -> v?.scrollPages(to.count)
                    is ScrollTo.Prompts -> v?.scrollPrompts(to.count)
                }
            }
        }
        c.terminal = actions
        onDispose { if (c.terminal === actions) c.terminal = null }
    }
    LaunchedEffect(c.shares, c.sharedText, shell) {
        if (c.shares.isNotEmpty() || c.sharedText != null) {
            if (shell) composer = c.sharedText.orEmpty().also { c.sharedText = null }
            else if (found != null) c.say("Choose a shell for the shared message.")
        }
    }
    LaunchedEffect(zoom) { if (zoom != null) { delay(700); zoom = null } }

    val session = found?.first
    val tab = found?.second
    val hooks = remember(c) {
        PaneHooks(
            onView = { b, v -> if ((c.current as? Screen.Terminal)?.blockId == b) active = v },
            onBackground = { b, color -> if ((c.current as? Screen.Terminal)?.blockId == b) background = color },
            onAtEnd = { b, end -> if ((c.current as? Screen.Terminal)?.blockId == b) atEnd = end },
            onZoom = { size, done ->
                zoom = size
                if (done) c.graph.store.updateSettings { it.copy(fontSize = size) }
            },
        )
    }
    // One padding for the keyboard and the gesture bar, so that nothing jumps where one takes over from the other.
    val bottom = WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)
    covered.open = composer != null
    covered.dock = if (keyboardUp) 0 else with(LocalDensity.current) { 46.dp.roundToPx() }
    Column(Modifier.fillMaxSize().background(ink.back).statusBarsPadding().windowInsetsPadding(bottom)) {
        Header(c, hub, st, at, session, tab, found?.third, ink, embedded)
        Reveal(finding) {
            FindBar(active, at.blockId, ink) {
                finding = false
                active?.find("")
                active?.requestFocus()
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val wide = maxWidth >= 600.dp && (tab?.panes?.size ?: 1) > 1 && tab?.zoomedBlock == null
            CompositionLocalProvider(LocalCovered provides covered.takeUnless { wide }) {
            AnimatedContent(
                Triple(at.hostId, at.sessionId, wide),
                transitionSpec = {
                    val d = if (initialState.second == targetState.second) 0 else c.direction
                    (slideInHorizontally(tween(320, easing = swift)) { it / 3 * d } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(320, easing = swift)) { -it / 3 * d } + fadeOut(tween(140)))
                }, label = "session",
            ) { (_, sid, split) ->
                val s = st.views[sid]
                val here = s?.id == at.sessionId
                if (split && here && tab != null) PaneLayout(c, hub, s, tab, at.blockId, hooks)
                else PanePager(c, hub, sid, s, if (here) at.blockId else null, at.blockId, hooks)
            }
            }
            if (!wide) PaneMap(tab, at.blockId, ink, Modifier.align(Alignment.TopEnd).padding(10.dp))
            ScrollDown(!atEnd && !finding, ink, Modifier.align(Alignment.BottomEnd).padding(14.dp)) { active?.jumpToEnd() }
            Tips(c, settings, active != null && composer == null && !finding && c.keyHint == null, zoom != null, Modifier.align(Alignment.BottomCenter))
            Hud(zoom?.let { "%.1f pt".format(it) }, Modifier.align(Alignment.Center))
            KeyHint(c.keyHint?.first, c.keyHint?.second, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)) { c.leaveMode() }
        }
        // The composer takes the row's place at once, so that the space it covers adds up in every frame.
        if (composer == null) AnimatedVisibility(!keyboardUp && session != null, enter = expandVertically(tween(180)) + fadeIn(), exit = shrinkVertically(tween(180)) + fadeOut(tween(90))) {
            if (session != null) Dock(c, hub, st, session, at.blockId, ink)
        }
        composer?.let { text ->
            // Measured before the terminal above it, which reads this in the same pass.
            Box(Modifier.layout { m, limits -> val p = m.measure(limits); covered.composer = p.height; layout(p.width, p.height) { p.place(0, 0) } }) {
                Composer(c, hub, at.sessionId, at.blockId, text, onSent = { active?.showKeyboard() }) {
                    composer = null
                    if (keyboardUp) active?.showKeyboard()
                }
            }
        }
        val info = st.blocks[at.blockId]
        KeyBar(
            active?.takeIf { it.session()?.blockId == at.blockId }, settings, keyboardUp, ink, Suggestions.of(info, LocalServerOs.current, settings.ownKeys), info?.status, composing = composer != null,
            blockActions = !shell,
            onBlockActions = { c.run("client.block.shortcuts") },
            onComposer = { if (composer == null) composer = "" else { composer = null; active?.showKeyboard() } }, onPalette = { c.palette = PalettePage.Commands },
            onOwnKeys = { ownKeys = Suggestions.id(info) to Programs.find(info).name.ifEmpty { "this program" } },
        )
    }
    ownKeys?.let { (id, name) -> OwnKeysDialog(settings.ownKeys, id, name, { f -> c.graph.store.updateSettings { it.copy(ownKeys = f(it.ownKeys)) } }) { ownKeys = null } }
    if (c.arranging) c.place()?.let { ArrangeSheet(c, it) { c.arranging = false } }
}

/**
 * Light or dark icons in the system bars, to suit what's under them. A screen that's leaving is disposed after
 * the next one appears, so each one says its piece again once the transition is over.
 */
@Composable
fun StatusBarStyle(c: Controller, dark: Boolean, active: Boolean = true) {
    val view = LocalView.current
    val light = !rx.isDark
    val bars = remember(view) { (view.context as? android.app.Activity)?.window?.let { WindowCompat.getInsetsController(it, view) } }
    LaunchedEffect(dark, active) {
        if (!active) return@LaunchedEffect
        bars?.isAppearanceLightStatusBars = !dark
        delay(500)
        bars?.isAppearanceLightStatusBars = !dark
    }
    DisposableEffect(active, light) {
        onDispose {
            // Terminals and the overview set their own.
            if (active && c.current !is Screen.Terminal && c.current !is Screen.Overview) bars?.isAppearanceLightStatusBars = light
        }
    }
}

/**
 * Height that the composer has taken from the terminals behind it, less what the row of tabs it replaces gave
 * back. Plain fields, written and read within one layout pass.
 */
private class Covered {
    var open = false
    var composer = 0
    var dock = 0
    val height get() = if (open) (composer - dock).coerceAtLeast(0) else 0
}

private val LocalCovered = compositionLocalOf<Covered?> { null }

/** Which pane of a split this is, shown for a moment after moving to another. */
@Composable
private fun PaneMap(tab: Tab?, current: String, ink: Ink, modifier: Modifier) {
    var last by remember { mutableStateOf(current) }
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(current) {
        if (current == last) return@LaunchedEffect
        last = current
        show = true
        delay(1_400)
        show = false
    }
    val now = tab?.panes?.filter { it.isTerminal && !it.minimized }.orEmpty()
    // The map outlives its tab by a moment, while it fades. It then shows what was there.
    var panes by remember { mutableStateOf(now) }
    if (now.size > 1 && panes != now) panes = now
    AnimatedVisibility(show && now.size > 1, modifier, enter = fadeIn(tween(100)) + scaleIn(moving(Motion.pop()), 0.8f, TransformOrigin(1f, 0f)), exit = fadeOut(tween(260))) {
        val on = rx.accent
        val off = ink.text.copy(alpha = 0.25f)
        Canvas(Modifier.size(width = 46.dp, height = 30.dp).semantics { contentDescription = "Pane position in the split" }) {
            if (panes.isEmpty()) return@Canvas
            val left = panes.minOf { it.rect.x }
            val top = panes.minOf { it.rect.y }
            val wide = (panes.maxOf { it.rect.x + it.rect.w } - left).coerceAtLeast(0.001f)
            val tall = (panes.maxOf { it.rect.y + it.rect.h } - top).coerceAtLeast(0.001f)
            val gap = 2.dp.toPx()
            // Floating windows lie over the tiled panes, and the one on screen over everything.
            panes.sortedBy { if (it.blockId == current) 2 else if (it.floating) 1 else 0 }.forEach { p ->
                val at = Offset((p.rect.x - left) / wide * size.width + gap / 2, (p.rect.y - top) / tall * size.height + gap / 2)
                val area = Size((p.rect.w / wide * size.width - gap).coerceAtLeast(gap), (p.rect.h / tall * size.height - gap).coerceAtLeast(gap))
                val round = CornerRadius(3.dp.toPx())
                if (p.floating) drawRoundRect(ink.back, at - Offset(gap / 2, gap / 2), Size(area.width + gap, area.height + gap), round)
                drawRoundRect(if (p.blockId == current) on else off, at, area, round)
            }
        }
    }
}

// ---- Header ----

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Header(c: Controller, hub: HostHub, st: HostState, at: Screen.Terminal, s: SessionView?, tab: Tab?, pane: Pane?, ink: Ink, embedded: Boolean) {
    val info = st.blocks[at.blockId]
    var menu by remember { mutableStateOf(false) }
    var tabMenu by remember { mutableStateOf(false) }
    LaunchedEffect(menu, at, st.link) {
        if (menu && st.link == LinkState.Online && pane?.creator == dev.rexile.core.TERMINAL) runCatching { hub.refreshPorts(at.sessionId, at.blockId) }
    }
    val hosts by c.graph.hubs.collectAsStateWithLifecycle()
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!embedded) RoundButton(Glyphs.ChevronLeft, "Back to sessions", { c.back() }, size = 42.dp, container = ink.chip, tint = ink.text)
        else IconTap(Glyphs.Panels, "Toggle sidebar", { c.run("client.sidebar.toggle") }, tint = ink.soft)
        Box(Modifier.weight(1f)) {
            var pull by remember { mutableFloatStateOf(0f) }
            var pulling by remember { mutableStateOf(false) }
            val tap = LocalTap.current
            val lean = animateFloatAsState(pull * 0.3f, if (pulling) snap() else moving(spring(0.6f, 420f)), label = "title")
            val source = remember { MutableInteractionSource() }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(14.dp))
                    .combinedClickable(source, LocalIndication.current, onClickLabel = "Show tab overview", onLongClickLabel = "Tab options", onLongClick = { tabMenu = true }) { s?.let { c.push(Screen.Overview(hub.host.id, it.id)) } }
                    // Sideways across the title goes to the next session, as sideways across the terminal goes to the next pane.
                    .pointerInput(at.sessionId) {
                        val far = 48.dp.toPx()
                        detectHorizontalDragGestures({ pull = 0f; pulling = true }, { pulling = false; if (abs(pull) > far) c.stepSession(if (pull < 0) 1 else -1); pull = 0f }, { pulling = false; pull = 0f }) { change, d ->
                            change.consume()
                            val was = abs(pull)
                            pull += d
                            if (was <= far && abs(pull) > far) tap(false)
                        }
                    }.graphicsLayer { translationX = lean.value }.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val network by c.graph.network.collectAsStateWithLifecycle()
                val offline = when {
                    st.link == LinkState.Online -> null
                    !network -> "No internet connection"
                    st.link == LinkState.Failed -> "Can’t reach ${hub.host.name}"
                    else -> "Reconnecting to ${hub.host.name}…"
                }
                val still = !animated()
                AnimatedContent(
                    at, Modifier.fillMaxWidth(), label = "title", transitionSpec = {
                        // The same way as the terminals under it, and by less.
                        val d = c.direction
                        if (still) EnterTransition.None togetherWith ExitTransition.None using null
                        else (slideInHorizontally(tween(280, easing = swift)) { it / 9 * d } + fadeIn(tween(180, 50))) togetherWith (slideOutHorizontally(tween(280, easing = swift)) { -it / 9 * d } + fadeOut(tween(110))) using null
                    },
                ) { here -> Title(st, here.blockId, settings, listOfNotNull(st.findBlock(here.blockId)?.first?.label, hub.host.name.takeIf { hosts.size > 1 }).joinToString(" · "), offline, ink, source, here.blockId == at.blockId) }
            }
            if (s != null && tab != null) Menu(tabMenu, { tabMenu = false }) {
                item("Rename tab…", Glyphs.Pencil) { c.run("client.tab.rename") }
                item("Rename session…", Glyphs.Pencil) { c.run("session.rename") }
                item("Move tab to new window", Glyphs.External) { c.run("client.tab.move_to_new_window") }
                item("Copy tab link", Glyphs.Link) { c.run("session.copy_link") }
                item("Mark as unread", Glyphs.Eye) { (tab.primary ?: pane)?.let { hub.markUnread(it.blockId) }; c.home() }
                line()
                item("Close other tabs", Glyphs.Close, enabled = s.tabs.size > 1) { c.run("client.tab.close_others") }
                item("Close tab", Glyphs.Close, danger = true) { c.run("client.tab.close") }
            }
        }
        Box {
            RoundButton(Glyphs.More, "More actions", { menu = true }, size = 42.dp, container = ink.chip, tint = ink.text)
            Menu(menu, { menu = false }) {
                item("Command palette…", commandGlyph) { c.palette = PalettePage.Commands }
                item("Find…", Glyphs.Search) { c.run("client.find.open") }
                line()
                item("New tab", Glyphs.NewTab) { c.run("client.tab.new") }
                item("Split right", Glyphs.SplitRight) { c.run("pane.split.right") }
                item("Split down", Glyphs.SplitDown) { c.run("pane.split.down") }
                item("Arrange panes…", Glyphs.Panels) { c.arranging = true }
                line()
                if (pane?.creator == dev.rexile.core.TERMINAL) {
                    item("Compose…", Glyphs.Compose) { c.run("client.composer.open") }
                    item("Browse files…", Glyphs.Folder) { c.run("client.files.browse") }
                    item("Insert path…", Glyphs.File) { c.run("pane.insert_path") }
                } else if (pane?.flavor == dev.rexile.core.BROWSER_FLAVOR || pane?.flavor == dev.rexile.core.VIEWER_FLAVOR) {
                    item("Block shortcuts…", Glyphs.Keyboard) { c.run("client.block.shortcuts") }
                }
                item("Pane details…", Glyphs.Terminal) { c.run("client.pane.details") }
                item("Hand off…", Glyphs.Handoff) { c.run("pane.handoff") }
                if (info != null && info.ports.size > 4) item("Listening ports…", Glyphs.Network) { c.palette = PalettePage.Ports }
                else info?.ports?.forEach { p -> item("Open localhost:$p", Glyphs.External) { c.openLink(hub, "http://localhost:$p") } }
                line()
                if (pane?.creator == dev.rexile.core.TERMINAL) item("Clear terminal", Glyphs.Eraser) { c.run("com.superlogical.terminal.clear") }
                item("Close pane", Glyphs.Close, danger = true) { c.run("pane.close") }
            }
        }
    }
}

@Composable
private fun Title(st: HostState, blockId: String, settings: dev.rexile.data.Settings, place: String, offline: String?, ink: Ink, source: MutableInteractionSource, current: Boolean) = Row(verticalAlignment = Alignment.CenterVertically) {
    val info = st.blocks[blockId]
    val program = Programs.find(info)
    val (_, tab, pane) = st.findBlock(blockId) ?: Triple(null, null, null)
    val heading = tab?.let { TabRow(it, st, settings.generatedTitles, blockId).heading }
    ProgramTile(
        program, 30.dp, tab?.panes?.filter { it.blockId != blockId }?.map { Programs.find(st.blocks[it.blockId]) }.orEmpty(),
        modifier = Modifier.springy(source, 0.88f).landing(Flight.HEADER.takeIf { current }).pop(program.name), behind = ink.back,
    )
    Column(Modifier.padding(start = 12.dp)) {
        Text(
            buildAnnotatedString {
                append(heading ?: program.name.ifEmpty { pane?.label ?: "Terminal" })
                info?.cwd?.let { withStyle(SpanStyle(color = ink.soft, fontWeight = FontWeight.Medium)) { append(" $it") } }
            },
            color = ink.text, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Swap(offline, Modifier.weight(1f, fill = false), 0.97f) {
                Text(it ?: place, color = if (it != null) rx.warning else ink.soft, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Glyphs.ChevronDown, null, Modifier.padding(start = 2.dp, top = 1.dp).size(14.dp), tint = ink.soft)
        }
    }
}

// ---- Panes ----

class PaneHooks(
    val onView: (String, TerminalView) -> Unit,
    val onBackground: (String, Int) -> Unit,
    val onAtEnd: (String, Boolean) -> Unit,
    val onZoom: (Float, Boolean) -> Unit,
)

/** Phones show one pane at a time. The rest of the session lies to either side, a swipe away. */
@Composable
private fun PanePager(c: Controller, hub: HostHub, sessionId: String, s: SessionView?, current: String?, fallback: String, hooks: PaneHooks) {
    val panes = remember(s) { s?.let(c::panesOf).orEmpty() }
    val index = panes.indexOfFirst { it.blockId == current }
    if (index < 0) {
        // A pane that was only just made, or one from a notification, before the layout has loaded.
        if (current != null) PaneView(c, hub, sessionId, fallback, focused = true, hooks = hooks)
        return
    }
    val pager = rememberPagerState(index) { panes.size }
    val ids = panes.map { it.blockId }
    val now by rememberUpdatedState(ids to current)
    LaunchedEffect(ids, current) {
        if (pager.currentPage == index && !pager.isScrollInProgress || pager.targetPage == index && pager.isScrollInProgress) return@LaunchedEffect
        if (abs(pager.currentPage - index) == 1) pager.animateScrollToPage(index, animationSpec = spring(1f, Spring.StiffnessMediumLow)) else pager.scrollToPage(index)
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            val (all, shown) = now
            val id = all.getOrNull(page) ?: return@collect
            if (id == shown || shown == null) return@collect
            c.switchTo(id, towards = if (page > all.indexOf(shown)) 1 else -1)
            c.attempt { hub.focusBlock(sessionId, id) }
        }
    }
    // Pulling the first pane to the right uncovers the sessions, so it goes back to them.
    var pull by remember { mutableFloatStateOf(0f) }
    val far = with(LocalDensity.current) { 84.dp.toPx() }
    val haptics = LocalView.current
    val back = remember(pager) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pull <= 0f || available.x >= 0) return Offset.Zero
                val take = maxOf(available.x, -pull)
                pull += take
                return Offset(take, 0f)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.x <= 0 || pager.currentPage != 0 || c.stack.size < 2) return Offset.Zero
                val was = pull
                pull += available.x
                if (was < far && pull >= far) haptics.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                return Offset(available.x, 0f)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val gone = pull
                pull = 0f
                if (gone > far || gone > far / 3 && available.x > 1_800) c.back()
                return if (gone > 0) available else Velocity.Zero
            }
        }
    }
    val lean by animateDpAsState(with(LocalDensity.current) { (pull * 0.45f).toDp() }, if (pull > 0) spring(1f, Spring.StiffnessHigh) else spring(0.8f, Spring.StiffnessMediumLow), label = "pull")
    HorizontalPager(
        pager, Modifier.fillMaxSize().nestedScroll(back).graphicsLayer { translationX = lean.toPx() }, beyondViewportPageCount = 0, pageSpacing = 12.dp, key = { ids.getOrNull(it) ?: it },
        flingBehavior = PagerDefaults.flingBehavior(pager, snapPositionalThreshold = 0.32f),
    ) { page ->
        val p = panes.getOrNull(page) ?: return@HorizontalPager
        PaneView(c, hub, sessionId, p.blockId, focused = p.blockId == current, holding = pager.targetPage == page, hooks = hooks)
    }
}

/** The little that a pane needs to know about its host, so that it isn't drawn again for the rest. */
private data class HubLink(val link: LinkState, val error: String?, val owner: String?)

/** One terminal, with whatever covers it while it isn't live. With [holding], this screen decides its size. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PaneView(
    c: Controller, hub: HostHub, sessionId: String, blockId: String, focused: Boolean, modifier: Modifier = Modifier, holding: Boolean = true, hooks: PaneHooks, onFocus: () -> Unit = {},
) {
    val context = LocalContext.current
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    val theme = LocalTermTheme.current
    val availability by hub.watch(blockId) { state ->
        state.findBlock(blockId)?.third?.let { pane ->
            pane.unavailable ?: if (pane.isTerminal) null else "This block has no terminal display."
        }
    }
    if (availability != null) {
        Box(modifier.fillMaxSize().background(rx.raised), contentAlignment = Alignment.Center) {
            Text(availability.orEmpty(), Modifier.padding(20.dp), color = rx.secondary)
        }
        return
    }
    val session = remember(blockId, hub, sessionId) { c.graph.terminal(hub, sessionId, blockId) }
    val stream by session.state.collectAsStateWithLifecycle()
    val native by session.terminal.collectAsStateWithLifecycle()
    val error by session.error.collectAsStateWithLifecycle()
    val st by hub.watch(blockId) { HubLink(it.link, it.error, it.findBlock(blockId)?.third?.owner) }
    val fonts = remember(settings.font) { Fonts.load(context, c.graph.store.fontDir, settings.font) }
    var fit by remember(blockId) { mutableStateOf(settings.resizeOnOpen) }
    val owner = st.owner
    val elsewhere = owner != null && owner != hub.clientId && !(fit && holding)
    val view = remember(blockId) { TerminalView(context) }
    val covered = LocalCovered.current
    // Only the server knows that echo is off, so it's asked whenever that may have changed while the keyboard could be learning.
    val typing = focused && session.hub.renderer(blockId) == dev.rexile.core.TERMINAL && settings.autocorrect && WindowInsets.isImeVisible
    VisibleEffect(session, typing, stream) {
        if (typing && stream == StreamState.Live) try {
            session.output.onSubscription { emit(Unit) }.conflate().collect {
                // A prompt for a password prints something and then waits, so ask once the output pauses. While a
                // program goes on printing, look every few seconds.
                withTimeoutOrNull(3_000) { while (withTimeoutOrNull(150) { session.output.first() } != null) Unit }
                // Echo off with whole lines read is a password prompt. Full-screen programs turn both off.
                runCatching { hub.terminal(sessionId, blockId, "input_mode") }.onSuccess { view.hidden = !it.bool("echo") && it.bool("canonical") }
            }
        } finally {
            view.hidden = false
        } else view.hidden = false
    }
    val calls by rememberUpdatedState(hooks)
    val focus by rememberUpdatedState(onFocus)

    DisposableEffect(session) {
        session.holders++
        session.stream(c.graph.foreground.value)
        onDispose {
            if (--session.holders == 0) session.stream(false, if (c.graph.foreground.value) 5_000 else 0)
        }
    }
    androidx.lifecycle.compose.LifecycleStartEffect(hub, blockId, holding) {
        if (holding) hub.show(blockId, true)
        onStopOrDispose { if (holding) hub.show(blockId, false) }
    }
    // Hold the size while it's on screen. The desktop gets its layout back a little after leaving, so that a
    // look at the next pane doesn't reflow this one twice, and at once when the app goes away.
    androidx.lifecycle.compose.LifecycleStartEffect(session, fit, holding) {
        val mine = fit && holding
        if (mine) session.hold(view, true) else session.hold(view, false, 12_000)
        onStopOrDispose { if (mine) session.hold(view, false, 5_000) }
    }
    LaunchedEffect(focused, view) { if (focused) { calls.onView(blockId, view); view.requestFocus() } }
    VisibleEffect(session) {
        val feedback = if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.REJECT
            else android.view.HapticFeedbackConstants.LONG_PRESS
        session.bell.collect { view.performHapticFeedback(feedback) }
    }
    LaunchedEffect(native) { view.invalidate() }

    val ime = WindowInsets.ime
    val target = WindowInsets.imeAnimationTarget
    val nav = WindowInsets.navigationBars
    val motion = animated()
    Box(modifier.fillMaxSize()) {
        AndroidView(
            factory = {
                view.host = object : TerminalView.Host {
                    override fun onKey(k: KeyInput) = c.onKey(k)
                    override val inSequence get() = c.keyHint != null
                    override fun onPinchIn() = c.push(Screen.Overview(hub.host.id, sessionId))
                    override fun onZoom(fontSize: Float, done: Boolean) = calls.onZoom(fontSize, done)
                    override val repeats get() = c.repeats
                    override fun onOpenLink(uri: String, shown: String?) = c.openLink(hub, uri, sessionId, blockId, shown)
                    override fun onPasteFiles(uris: List<android.net.Uri>, done: () -> Unit) { c.sendFiles(hub, sessionId, blockId, uris, done) }
                    override fun onDownload(path: String) { c.downloadFile(hub, sessionId, blockId, path) }
                    override fun onAtEnd(atEnd: Boolean) = calls.onAtEnd(blockId, atEnd)
                }
                view.acceptFileDrops(c)
                view.onBackground = { calls.onBackground(blockId, it) }
                view.setOnFocusChangeListener { _, has -> if (has) focus() }
                view
            },
            update = { v ->
                v.cursorMotion = motion
                v.configure(settings, theme, fonts)
                v.attach(session)
                v.fitted = !elsewhere
            },
            modifier = Modifier.fillMaxSize().semantics { contentDescription = "Terminal" }.layout { m, limits ->
                // Read in the same pass that applies the padding, so both always describe the same frame.
                fun over(i: WindowInsets) = maxOf(i.getBottom(this), nav.getBottom(this))
                view.covered = covered?.height ?: 0
                view.planHeight(over(ime) - over(target))
                val p = m.measure(limits)
                layout(p.width, p.height) { p.place(0, 0) }
            },
        )
        AnimatedVisibility(elsewhere && holding && stream == StreamState.Live, Modifier.align(Alignment.TopCenter).padding(top = 8.dp), enter = fadeIn(tween(200, 500)) + slideInVertically(moving(spring(0.74f, 380f))) { -it / 2 }, exit = fadeOut()) {
            Floating {
                Row(Modifier.combinedClickableOnce { fit = true }.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyphs.Phone, null, Modifier.size(15.dp), tint = rx.accent)
                    Text("Sized for another device. Fit to this one", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        val failed = stream == StreamState.Failed || st.link == LinkState.Failed
        val network by c.graph.network.collectAsStateWithLifecycle()
        val waiting = stream != StreamState.Live || failed
        // Starts out hidden even when it's needed from the first frame, so that a terminal that opens quickly never shows it.
        val notice = remember(blockId) { MutableTransitionState(false) }
        notice.targetState = waiting
        AnimatedVisibility(notice, Modifier.align(Alignment.Center), enter = fadeIn(tween(250, delayMillis = 450)) + scaleIn(moving(tween(320, 450, swift)), 0.92f), exit = fadeOut(tween(160)) + scaleOut(moving(tween(200)), 0.96f)) {
            Floating(shape = RoundedCornerShape(22.dp), elevation = 12.dp) {
                Column(Modifier.widthIn(max = 300.dp).padding(horizontal = 22.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (stream == StreamState.Ended) {
                        Text("This terminal ended.", style = MaterialTheme.typography.titleSmall)
                        return@Column
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!failed) Spinner(Modifier.padding(end = 10.dp).size(16.dp), rx.accent, 2.dp)
                        Text(
                            when {
                                !network && st.link != LinkState.Online -> "No internet connection"
                                failed -> "Can’t show this terminal"
                                st.link != LinkState.Online -> "Reconnecting to ${hub.host.name}…"
                                else -> "Opening…"
                            },
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    val why = error ?: st.error.takeIf { st.link == LinkState.Failed }
                    if (why != null) {
                        Text(why, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary, textAlign = TextAlign.Center)
                        BigButton("Try again", { session.retry(); if (st.link == LinkState.Failed) hub.restart() else hub.nudge() }, Modifier.padding(top = 14.dp), main = false, height = 40.dp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.combinedClickableOnce(onClick: () -> Unit) = combinedClickable(onClick = onClick)

// ---- Under the terminal ----

/** How wide a pane's place in the dock is, in dp. */
private const val DOCK_ITEM = 40

/** Every pane of the session, one tap away, with a line between tabs. Holding one shows what it can do. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Dock(c: Controller, hub: HostHub, st: HostState, s: SessionView, current: String, ink: Ink) {
    val panes = remember(s) { c.panesOf(s) }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val i = panes.indexOfFirst { it.blockId == current }
    // A line between two tabs takes 7 dp, and there's one for each time the tab changes on the way.
    val tabOf = remember(s) { s.tabs.flatMap { t -> t.panes.map { it.blockId to t.id } }.toMap() }
    val lines = (1..i).count { tabOf[panes[it].blockId] != tabOf[panes[it - 1].blockId] }
    val slide = rememberSlide((i.coerceAtLeast(0) * DOCK_ITEM + lines * 7).toFloat())
    LaunchedEffect(i, panes.size) { if (i >= 0) scroll.animateScrollTo(with(density) { (i * DOCK_ITEM + lines * 7 - 110).coerceAtLeast(0).dp.roundToPx() }) }
    Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        if (panes.size > 1) Row(
            Modifier.weight(1f, fill = false).clip(CircleShape).background(ink.chip).horizontalScroll(scroll).padding(3.dp).drawBehind {
                // One mark that goes from pane to pane, under the tiles.
                if (i < 0) return@drawBehind
                val from = slide.start.dp.toPx()
                drawRoundRect(ink.pressed, Offset(from, 0f), Size(slide.end.dp.toPx() - from + DOCK_ITEM.dp.toPx(), size.height), CornerRadius(size.height / 2))
            }, verticalAlignment = Alignment.CenterVertically,
        ) {
            panes.forEachIndexed { n, p ->
                val info = st.blocks[p.blockId]
                val prog = Programs.find(info)
                val tab = s.tabs.firstOrNull { t -> t.panes.any { it.blockId == p.blockId } }
                if (n > 0 && tab?.panes?.none { it.blockId == panes[n - 1].blockId } == true) Box(Modifier.padding(horizontal = 3.dp).width(1.dp).height(16.dp).background(ink.chip))
                var menu by remember(p.blockId) { mutableStateOf(false) }
                fun go() {
                    c.switchTo(p.blockId, towards = if (n >= i) 1 else -1)
                    c.attempt { hub.focusBlock(s.id, p.blockId) }
                }
                val source = remember(p.blockId) { MutableInteractionSource() }
                Box {
                    Box(
                        Modifier.width(DOCK_ITEM.dp).clip(CircleShape)
                            .combinedClickable(source, LocalIndication.current, onClickLabel = "Show ${prog.name}", onLongClickLabel = "Pane options", onLongClick = { menu = true }, onClick = ::go).padding(horizontal = 9.dp, vertical = 6.dp),
                    ) { ProgramTile(prog, 22.dp, dot = info?.unread == true || info?.status?.state == ActivityState.Blocked, modifier = Modifier.springy(source, 0.84f), behind = ink.back) }
                    if (tab != null) Menu(menu, { menu = false }) { paneItems(c, Controller.Place(hub, s, tab, p), ::go) }
                }
            }
        }
        Box {
            var add by remember { mutableStateOf(false) }
            RoundButton(Glyphs.Plus, "New tab. Hold for more", { c.run("client.tab.new") }, size = 38.dp, container = ink.chip, tint = ink.text, onLongClick = { add = true })
            Menu(add, { add = false }) {
                item("New tab", Glyphs.NewTab) { c.run("client.tab.new") }
                item("New tab in folder…", Glyphs.Folder) { c.run("pane.go_to_directory") }
                item("New session…", Glyphs.Terminal) { c.newSessionOn = hub }
                line()
                item("Split right", Glyphs.SplitRight) { c.run("pane.split.right") }
                item("Split down", Glyphs.SplitDown) { c.run("pane.split.down") }
                item("Floating pane", Glyphs.Float) { c.run("pane.new_floating") }
            }
        }
        if (panes.size > 1) RoundButton(Glyphs.Panels, "Arrange panes", { c.arranging = true }, size = 38.dp, container = ink.chip, tint = ink.text)
    }
}

/** What can be done with one pane, for its menus. */
@Composable
fun MenuScope.paneItems(c: Controller, p: Controller.Place, show: () -> Unit) {
    val split = p.tab.panes.size > 1
    item("Show", Glyphs.Eye, onClick = show)
    item(if (p.tab.zoomedBlock == p.pane.blockId) "Restore" else "Zoom", if (p.tab.zoomedBlock == p.pane.blockId) Glyphs.Unzoom else Glyphs.Zoom, enabled = split) { c.toggleZoom(p) }
    item(if (p.pane.floating) "Dock" else "Float", Glyphs.Float, enabled = split) { c.float(p) }
    item("Move to a new tab", Glyphs.NewTab, enabled = split) { c.breakOut(p) }
    item("Rename…", Glyphs.Pencil) { c.rename = RenameRequest(p.hub, LabelKind.Pane, p.session.id, p.pane.blockId, p.pane.label) }
    line()
    item("Close pane", Glyphs.Close, danger = true) { c.closePane(p.hub, p.session.id, p.pane.blockId) }
}

@Composable
private fun ScrollDown(show: Boolean, ink: Ink, modifier: Modifier, onClick: () -> Unit) =
    AnimatedVisibility(show, modifier, enter = fadeIn(tween(120)) + scaleIn(spring(0.7f, Spring.StiffnessMedium), 0.6f), exit = fadeOut(tween(120)) + scaleOut(tween(120), 0.6f)) {
        RoundButton(Glyphs.ToEnd, "Jump to the newest output", onClick, size = 44.dp, container = rx.raised, tint = rx.content, elevation = 8.dp)
    }

/** A short message in the middle of the screen, which stays while it fades. */
@Composable
private fun Hud(text: String?, modifier: Modifier) {
    var last by remember { mutableStateOf("") }
    if (text != null) last = text
    AnimatedVisibility(text != null, modifier, enter = fadeIn(tween(80)) + scaleIn(moving(Motion.pop()), 0.8f), exit = fadeOut(tween(220)) + scaleOut(moving(tween(220)), 0.94f)) {
        Floating(elevation = 10.dp) { Text(last, Modifier.padding(horizontal = 18.dp, vertical = 10.dp), style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun KeyHint(mode: String?, keys: List<String>?, modifier: Modifier, onLeave: () -> Unit) {
    // What it said stays while it leaves.
    var last by remember { mutableStateOf(mode to keys.orEmpty()) }
    if (keys != null) last = mode to keys
    AnimatedVisibility(
        keys != null, modifier, enter = fadeIn(tween(90)) + slideInVertically(moving(spring(0.7f, 600f))) { it / 2 }, exit = fadeOut(tween(110)) + slideOutVertically(moving(tween(130))) { it / 3 },
    ) { KeyHintCard(last.first, last.second, onLeave) }
}

@Composable
private fun KeyHintCard(mode: String?, keys: List<String>, onLeave: () -> Unit) = Floating(elevation = 8.dp) {
    Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (mode != null) Text("$mode mode", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelLarge, color = rx.accent)
        if (keys.isNotEmpty()) {
            Keycaps(keys)
            Text("…", Modifier.padding(start = 6.dp), color = rx.secondary)
        }
        IconTap(Glyphs.Close, "Leave", onLeave, size = 15.dp, reach = 38.dp)
    }
}

/** What an agent is asking, in words, for the strip above the keys. */
fun blockedText(s: dev.rexile.core.ProgramStatus?): String? = s?.takeIf { it.state == ActivityState.Blocked }?.let { it.message ?: it.title ?: activityLabel(it.state, it.kind) }
