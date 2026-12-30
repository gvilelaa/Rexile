package dev.rexile.ui

import android.view.inputmethod.EditorInfo
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.term.TerminalView
import dev.rexile.term.blend
import dev.rexile.term.contrast
import dev.rexile.term.legible
import kotlinx.coroutines.delay

/** Colors for what sits on the terminal's own background, which a program may have changed. */
@Stable
class Ink(val back: Color) {
    private val under = back.toArgbInt()
    // Programs can set an arbitrary saturated background, including one right between light and dark.
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()
    val dark = contrast(under, white) >= contrast(under, black)
    private val label = legible(if (dark) 0xFFF0F3F6.toInt() else 0xFF1B1F24.toInt(), 4.5, under)
    val text = Color(label)
    private val cap = blend(under, label, if (dark) 0.1 else 0.065).takeIf { contrast(it, label) >= 4.5 }
        ?: blend(under, if (dark) black else white, 0.12)
    val chip = Color(cap)
    val soft = Color(legible(blend(under, label, if (dark) 0.62 else 0.68), 4.5, under, cap))
    val faint = Color(legible(blend(under, label, if (dark) 0.42 else 0.5), 3.0, under, cap))
    val pressed = text.copy(alpha = if (dark) 0.22f else 0.15f)
    val line = text.copy(alpha = if (dark) 0.16f else 0.13f)
    private val tones = HashMap<Color, Color>()

    /** One of the app's colors, moved as far as it takes to read here. */
    fun tone(c: Color): Color = tones.getOrPut(c) { Color(legible(c.toArgbInt(), 3.0, under, cap)) }
}

private fun Color.toArgbInt() = (0xFF shl 24) or ((red * 255).toInt() shl 16) or ((green * 255).toInt() shl 8) or (blue * 255).toInt()

private data class PaneInput(val blockId: String, val text: String, val find: Boolean)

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
    var readingHistory by remember { mutableStateOf(false) }
    val shell = found?.third?.creator == dev.rexile.core.TERMINAL
    val draftKey = at.hostId to at.blockId
    // Both come back with an activity that Android makes again. The next letters belong to the message, not to the shell.
    var composing by rememberSaveable(at) { mutableStateOf(false) }
    var editing by rememberSaveable(at) { mutableStateOf(false) }
    val composer = if (composing) c.drafts[draftKey] else null
    val covered = remember { Covered() }
    var finding by remember(at) { mutableStateOf(false) }
    var needle by remember(at) { mutableStateOf("") }
    var restoreKeyboard by remember(at) { mutableStateOf(false) }
    var background by remember { mutableIntStateOf(theme.background) }
    var writing by remember(hub) { mutableStateOf<PaneInput?>(null) }
    var zoom by remember { mutableStateOf<Float?>(null) }
    val spare = settings.hideKeyBar && hasSettledKeyboard()
    // Next to a hardware keyboard, the one on the screen may be no more than a strip of tools.
    val strip = with(LocalDensity.current) { if (spare) 120.dp.roundToPx() else 0 }
    // Where the keyboard is going, not where it is, so that what changes with it moves along.
    val keyboardUp = WindowInsets.imeAnimationTarget.getBottom(LocalDensity.current) > strip
    val ink = remember(background) { Ink(Color(background)) }
    // The keyboard on the screen can't press Ctrl or Escape, so the bar always comes along with it.
    val bare = spare && !c.keyBarAsked
    val barHidden = bare && !keyboardUp

    StatusBarStyle(c, ink.dark, active = !embedded)
    LaunchedEffect(theme) { background = theme.background }
    LaunchedEffect(spare) {
        c.keyBarSpare = spare
        if (!spare) c.keyBarAsked = false
    }
    // A latch that nothing shows would change the next key of the hardware keyboard.
    LaunchedEffect(barHidden, active) { if (barHidden) active?.mods?.release() }
    // The block ID survives a transfer to another session, but requests must use its new session.
    LaunchedEffect(at, found?.first?.id) {
        val sid = found?.first?.id
        if (sid != null && sid != at.sessionId && c.current == at) c.switchTo(at.blockId, sid, chosen = false)
    }
    // Something closed this pane elsewhere, such as "exit" typed in the shell.
    LaunchedEffect(found == null, st.link) {
        if (found == null && st.link == LinkState.Online) {
            delay(1_500)
            if (hub.state.value.findBlock(at.blockId) == null && c.current == at) {
                val s = hub.state.value.views[at.sessionId]
                val next = s?.tabs?.firstNotNullOfOrNull { it.primary }
                c.graph.closeTerminal(at.hostId, at.blockId)
                if (next != null) c.switchTo(next.blockId, chosen = false) else c.back()
            }
        }
    }
    LaunchedEffect(at.blockId) { hub.markRead(at.blockId) }
    val up by rememberUpdatedState(keyboardUp)
    fun startFind(query: String) {
        if (!finding) restoreKeyboard = up
        composing = false
        needle = query
        finding = true
    }
    fun compose(text: String = "") {
        finding = false
        val draft = c.drafts.getOrPut(draftKey) { ComposerDraft() }
        draft.addText(text)
        editing = true
        composing = true
    }
    fun closeComposer() {
        composing = false
        if (up) active?.showKeyboard() else active?.requestFocus()
    }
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
        val v = active?.takeIf { it.session()?.blockId == at.blockId }
        val actions = object : TerminalActions {
            override val target get() = v?.session()?.let { Screen.Terminal(it.hub.host.id, it.sessionId, it.blockId) }
            override val focused get() = v?.isFocused == true && v.hasWindowFocus()
            override fun showKeyboard() { v?.showKeyboard() }
            override fun hideKeyboard() { v?.hideKeyboard() }
            override fun paste() { v?.pasteClipboard() }
            override val hasSelection get() = v?.hasSelection == true
            override fun copy() { v?.copySelection() }
            override fun selectAll() { v?.selectAll() }
            override fun openComposer(text: String) = compose(text)
            override fun send(text: String) { v?.session()?.type(text) }
            override fun key(k: KeyInput, prefix: List<String>) { v?.session()?.key(k, prefix) }
            override fun find() = startFind("")
            override fun findStep(older: Boolean) { if (finding) v?.findStep(older) else find() }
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
            if (shell) compose(c.sharedText.orEmpty().also { c.sharedText = null })
            else if (found != null) c.say("Choose a shell for the shared message.")
        }
    }
    FollowFocus(c, hub, busy = keyboardUp || composer != null || finding || readingHistory) { active?.hasSelection == true }
    LaunchedEffect(zoom) { if (zoom != null) { delay(700); zoom = null } }

    val session = found?.first
    val tab = found?.second
    val hooks = remember(c, hub) {
        PaneHooks(
            onView = { b, v ->
                if ((c.current as? Screen.Terminal)?.blockId == b) {
                    active = v
                    background = v.displayedBackground
                    readingHistory = !v.atEnd
                }
            },
            onBackground = { b, color -> if ((c.current as? Screen.Terminal)?.blockId == b) background = color },
            onAtEnd = { b, end -> if ((c.current as? Screen.Terminal)?.blockId == b) readingHistory = !end },
            onZoom = { size, done ->
                zoom = size
                if (done) c.graph.store.updateSettings { it.copy(fontSize = size) }
            },
            onWrite = { b, text -> writing = PaneInput(b, text, false) },
            onFind = { b, text -> writing = PaneInput(b, text, true) },
        )
    }
    // A selection or question can belong to another pane of a split. Give that pane the keyboard first.
    LaunchedEffect(writing, at.blockId) {
        val request = writing ?: return@LaunchedEffect
        if (request.blockId != at.blockId) return@LaunchedEffect c.switchTo(request.blockId)
        writing = null
        if (request.find) startFind(request.text) else if (shell) compose(request.text)
    }
    // One padding for the keyboard and the gesture bar, so that nothing jumps where one takes over from the other.
    val bottom = WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)
    // With three buttons the navigation bar of a phone on its side is at a side too.
    val sides = WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Horizontal)
    // A phone on its side has no height to spare, so the dock joins the header.
    val low = roomHeight() < 480.dp
    val density = LocalDensity.current
    val header = remember(density) { intArrayOf(with(density) { 55.dp.roundToPx() }) }
    // A keyboard that starts to move is laid out once before anything here is composed for it, so the layout asks again.
    val reserve: Density.(Int) -> Unit = { keyboard ->
        val up = keyboard > strip
        val slot = !low && (!up || settings.suggestedKeys)
        covered.counted = ((if (bare && !up) 0 else KEY_ROW) + if (slot) SLOT else 0).dp.roundToPx()
        covered.folded = ((if (bare) 0 else KEY_ROW) + if (low) 0 else SLOT).dp.roundToPx() - covered.counted + if (low && up) header[0] else 0
        covered.leaving = if (bare && !up && composer == null && !finding) covered.height.coerceAtLeast(0) else 0
    }
    val info = st.blocks[at.blockId]
    val hasDraft = composer == null && c.drafts[draftKey]?.let { it.field.text.isNotEmpty() || it.files.isNotEmpty() } == true
    val bar = if (spare && !keyboardUp) BarSwitch(c.keyBarAsked, hasDraft) { c.keyBarAsked = !c.keyBarAsked; active?.requestFocus() } else null
    val dock: (@Composable () -> Unit)? = if (session == null) null else { { Dock(c, hub, st, session, at.blockId, ink, settings.generatedTitles, low, bar) } }
    Column(Modifier.fillMaxSize().background(ink.back).statusBarsPadding().windowInsetsPadding(bottom).windowInsetsPadding(sides)) {
        // With a keyboard as well, there's room for a few lines of text and the keys.
        if (!low || !keyboardUp) Box(Modifier.onSizeChanged { header[0] = it.height }) {
            TerminalHeader(c, hub, st, at, session, tab, found?.third, ink, embedded, dock.takeIf { low }, bar.takeIf { low })
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val leaving = LocalLeaving.current
            val wide = maxWidth >= 600.dp && (tab?.panes?.size ?: 1) > 1 && tab?.zoomedBlock == null
            CompositionLocalProvider(LocalCovered provides covered, LocalFootTaken provides (composer != null || finding)) {
                val still = !animated()
                AnimatedContent(
                    Triple(at.hostId, at.sessionId, wide),
                    transitionSpec = {
                        val d = if (initialState.second == targetState.second) 0 else c.direction
                        if (still) EnterTransition.None togetherWith ExitTransition.None
                        // A pane that fills the tab comes forward out of the split, and goes back into it.
                        else if (initialState.third != targetState.third) {
                            val from = if (targetState.third) 1.05f else 0.94f
                            (fadeIn(tween(200)) + scaleIn(tween(300, easing = swift), from)) togetherWith (fadeOut(tween(150)) + scaleOut(tween(300, easing = swift), 2f - from))
                        } else (slideInHorizontally(tween(320, easing = swift)) { it / 3 * d } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(320, easing = swift)) { -it / 3 * d } + fadeOut(tween(140)))
                    }, label = "session",
                ) { (_, sid, split) ->
                    val s = st.views[sid]
                    val here = s?.id == at.sessionId
                    CompositionLocalProvider(LocalLeaving provides (leaving || transition.targetState == EnterExitState.PostExit)) {
                        if (split && here && tab != null) PaneLayout(c, hub, s, tab, at.blockId, hooks)
                        else PanePager(c, hub, sid, s, if (here) at.blockId else null, at.blockId, hooks)
                    }
                }
            }
            if (!wide) PaneMap(tab, at.blockId, ink, Modifier.align(Alignment.TopEnd).padding(10.dp))
            Tips(c, settings, active != null && !barHidden && maxHeight >= 180.dp && !readingHistory && composer == null && !finding && c.keyHint == null && info?.status?.state != ActivityState.Blocked, zoom != null, Modifier.align(Alignment.BottomCenter))
            SizeHud(zoom, Modifier.align(Alignment.Center))
            KeyHint(c.keyHint?.first, c.keyHint?.second, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) { c.leaveMode() }
        }
        TerminalControls(covered, reserve, settings.incognito || info?.status?.kind == "auth") {
            val draft = composer
            if (draft != null) key(draft) {
                Composer(c, hub, at.sessionId, at.blockId, draft, editing, onEditing = { editing = it }, onSent = {
                    val hide = settings.hideKeyboardAfterSend && draft.enter
                    if (up && !hide) active?.showKeyboard() else active?.requestFocus()
                    if (hide) active?.hideKeyboard()
                }, onClose = ::closeComposer)
                if (editing) {
                    ComposerKeys(draft.field, ink, { c.say(it) }, ::closeComposer)
                }
            }
            val still = !animated()
            if (draft == null || !editing) AnimatedContent(
                finding, Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter, label = "find", transitionSpec = {
                    if (still) EnterTransition.None togetherWith ExitTransition.None using SizeTransform(false) { _, _ -> snap() }
                    else (slideInVertically(tween(260, easing = swift)) { it / 4 } + fadeIn(tween(180, 50))) togetherWith (slideOutVertically(tween(220, easing = swift)) { it / 4 } + fadeOut(tween(90))) using SizeTransform(false) { _, _ -> Motion.size() }
                },
            ) { find ->
                if (find) FindBar(active?.takeIf { it.session()?.blockId == at.blockId }, at.blockId, ink, needle) {
                    finding = false
                    active?.find("")
                    active?.requestFocus()
                    if (!restoreKeyboard) active?.hideKeyboard()
                } else {
                    val os = LocalServerOs.current
                    val view = active?.takeIf { it.session()?.blockId == at.blockId }
                    val question = info?.status?.takeIf { it.state == ActivityState.Blocked }
                    val connectedAt = st.connectedAt
                    // Keep a single set of answers. Parsed choices are rechecked against the live screen when tapped.
                    val shortcuts = Suggestions.allowed(info?.status) && (question == null ||
                        st.link == LinkState.Online && view?.session()?.state?.collectAsStateWithLifecycle()?.value == StreamState.Live &&
                            !Asks.answers(hub, at.blockId))
                    val working = info?.takeIf { shortcuts && it.status?.state == ActivityState.Working && Programs.find(it).agent }
                    val suggestions = remember(info, os, settings.ownKeys, shortcuts) {
                        if (shortcuts) Suggestions.of(info, os, settings.ownKeys) else emptyList()
                    }
                    key(question, connectedAt) { KeyBar(
                        view, settings, keyboardUp, ink,
                        suggestions, working?.let { stopOf(it, os) }, composing = composer != null,
                        blockActions = !shell,
                        onBlockActions = { c.run("client.block.shortcuts") },
                        onComposer = { if (composer == null) compose() else closeComposer() }, onPalette = { c.palette = PalettePage.Commands },
                        onOwnKeys = { ownKeys = Suggestions.id(info) to Programs.find(info).name.ifEmpty { "this program" } }, low = low, dock = dock.takeIf { !low },
                        hasDraft = hasDraft,
                        shortcuts = shortcuts, startsLine = settings.returnStartsLine && EnterRole.lineKey(info) != null, hidden = barHidden, onTell = c::toast, onSend = { if (view != null && shortcuts) it.send(c, view, info, connectedAt) },
                    ) }
                }
            }
        }
    }
    ownKeys?.let { (id, name) -> OwnKeysDialog(settings.ownKeys, id, name, { f -> c.graph.store.updateSettings { it.copy(ownKeys = f(it.ownKeys)) } }) { ownKeys = null } }
    if (c.arranging) c.place()?.let { ArrangeSheet(c, it) { c.arranging = false } }
}

/** The composer and search field share the terminal's request to keep typing out of the keyboard's dictionary. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TerminalControls(covered: Covered, reserve: Density.(keyboard: Int) -> Unit, incognito: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val interceptor = remember(incognito) {
        PlatformTextInputInterceptor { request, next ->
            if (!incognito) next.startInputMethod(request)
            next.startInputMethod { editor ->
                request.createInputConnection(editor).also {
                    // Compose sets its flags when it creates the connection. Add ours afterwards.
                    editor.imeOptions = editor.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
            }
        }
    }
    val target = WindowInsets.imeAnimationTarget
    InterceptPlatformTextInput(interceptor) {
        // Measured before the terminals above it, which read this in the same pass.
        Column(Modifier.fillMaxWidth().layout { m, limits ->
            val p = m.measure(limits)
            covered.taken = p.height
            reserve(target.getBottom(this))
            layout(p.width, p.height) { p.place(0, 0) }
        }, content = content)
    }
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

// ---- Over the terminal ----

/** The text size that two fingers ask for, on its scale. It stays while it fades. */
@Composable
private fun SizeHud(size: Float?, modifier: Modifier) {
    var last by remember { mutableFloatStateOf(12f) }
    if (size != null) last = size
    AnimatedVisibility(size != null, modifier, enter = fadeIn(tween(80)) + scaleIn(moving(Motion.pop()), 0.8f), exit = fadeOut(tween(220)) + scaleOut(moving(tween(220)), 0.94f)) {
        Floating(shape = RoundedCornerShape(26.dp), elevation = 12.dp) {
            Column(Modifier.width(168.dp).padding(horizontal = 20.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("%.1f".format(last).removeSuffix(".0"), style = MaterialTheme.typography.headlineMedium)
                    Text("pt", Modifier.padding(start = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary)
                }
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("A", style = MaterialTheme.typography.labelSmall, color = rx.secondary)
                    val track = rx.pressed
                    val fill = rx.accent
                    Canvas(Modifier.weight(1f).padding(horizontal = 9.dp).height(5.dp)) {
                        val round = CornerRadius(this.size.height / 2)
                        drawRoundRect(track, cornerRadius = round)
                        drawRoundRect(fill, Offset.Zero, Size((this.size.width * ((last - 6f) / 22f)).coerceAtLeast(this.size.height), this.size.height), cornerRadius = round)
                    }
                    Text("A", style = MaterialTheme.typography.titleMedium, color = rx.secondary)
                }
            }
        }
    }
}

@Composable
private fun KeyHint(mode: String?, keys: List<String>?, modifier: Modifier, onLeave: () -> Unit) {
    // What it said stays while it leaves.
    var last by remember { mutableStateOf(mode to keys.orEmpty()) }
    if (keys != null) last = mode to keys
    AnimatedVisibility(
        keys != null, modifier, enter = fadeIn(tween(90)) + slideInVertically(moving(spring(0.7f, 600f))) { it / 2 } + scaleIn(moving(spring(0.7f, 600f)), 0.9f), exit = fadeOut(tween(110)) + slideOutVertically(moving(tween(130))) { it / 3 },
    ) { KeyHintCard(last.first, last.second, onLeave) }
}

/** The keys that were pressed so far, large, and that more are to come. */
@Composable
private fun KeyHintCard(mode: String?, keys: List<String>, onLeave: () -> Unit) = Floating(shape = RoundedCornerShape(20.dp), elevation = 10.dp) {
    Row(Modifier.heightIn(min = 54.dp).padding(start = 12.dp, end = 5.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        if (mode != null) Row(Modifier.padding(end = 10.dp).clip(CircleShape).background(rx.accentSoft).padding(horizontal = 12.dp, vertical = 5.dp)) { Text("$mode mode", style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), color = rx.accent) }
        keys.forEachIndexed { i, spec ->
            if (i > 0) Spacer(Modifier.width(9.dp))
            KeySpec.label(spec, LocalServerOs.current).forEachIndexed { n, cap ->
                if (n > 0) Spacer(Modifier.width(4.dp))
                Box(Modifier.popIn().heightIn(min = 32.dp).widthIn(min = 32.dp).clip(RoundedCornerShape(9.dp)).background(rx.control).border(0.75.dp, rx.stroke, RoundedCornerShape(9.dp)).padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
                    Text(cap, style = MaterialTheme.typography.labelLarge, color = rx.content, maxLines = 1)
                }
            }
        }
        if (keys.isNotEmpty()) Text("then…", Modifier.padding(start = 11.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
        IconTap(Glyphs.Close, "Leave", onLeave, Modifier.padding(start = 4.dp), size = 16.dp)
    }
}
