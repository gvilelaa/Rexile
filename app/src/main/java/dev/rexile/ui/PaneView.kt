package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.*
import dev.rexile.term.Fonts
import dev.rexile.term.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs

class PaneHooks(
    val onView: (String, TerminalView) -> Unit,
    val onBackground: (String, Int) -> Unit,
    val onAtEnd: (String, Boolean) -> Unit,
    val onZoom: (Float, Boolean) -> Unit,
    /** An answer to this pane's question has to be written. */
    val onWrite: (String, String) -> Unit = { _, _ -> },
    val onFind: (String, String) -> Unit = { _, _ -> },
)

/**
 * Height that the composer and the panels of keys have taken from the terminals above them. The terminals count on the
 * rows that are always there, which is [counted], so none of this reflows them. Plain fields, written and read within
 * one layout pass.
 */
internal class Covered {
    var taken = 0
    var counted = 0
    val height get() = taken - counted

    /** Height that the header and the row over the keys give up while the keyboard is open. */
    var folded = 0

    /** Height that a key bar on its way out has yet to give back. */
    var leaving = 0
}

internal val LocalCovered = compositionLocalOf<Covered?> { null }

/** Whether something else has the foot of the terminal, such as the composer or a search. */
internal val LocalFootTaken = compositionLocalOf { false }

/** Whether these panes only stay until they've faded, because of another layout, session or screen. */
internal val LocalLeaving = compositionLocalOf { false }

/** Phones show one pane at a time. The rest of the session lies to either side, a swipe away. */
@Composable
internal fun PanePager(c: Controller, hub: HostHub, sessionId: String, s: SessionView?, current: String?, fallback: String, hooks: PaneHooks) {
    val panes = remember(s) { s?.let(c::panesOf).orEmpty() }
    val index = panes.indexOfFirst { it.blockId == current }
    if (index < 0) {
        // A pane that was only just made, or one from a notification, before the layout has loaded.
        if (current != null) PaneView(c, hub, sessionId, fallback, focused = true, hooks = hooks)
        else if (s == null) {
            val st by hub.watch { it.link to it.error }
            Box(Modifier.fillMaxSize()) { PaneState(c, hub, hub, StreamState.Loading, st.first, drawn = false, gone = false, st.first == LinkState.Failed, st.second, false, { hub.restart() }) }
        }
        return
    }
    val pager = rememberPagerState(index) { panes.size }
    val ids = panes.map { it.blockId }
    val now by rememberUpdatedState(ids to current)
    val motion = animated()
    // Whether a finger moved the pages last.
    val swiped = remember { BooleanArray(1) }
    LaunchedEffect(ids, current) {
        if (pager.currentPage == index && !pager.isScrollInProgress || pager.targetPage == index && pager.isScrollInProgress) return@LaunchedEffect
        swiped[0] = false
        if (motion && abs(pager.currentPage - index) == 1) pager.animateScrollToPage(index, animationSpec = Motion.size()) else pager.scrollToPage(index)
    }
    LaunchedEffect(pager) {
        launch { pager.interactionSource.interactions.collect { if (it is DragInteraction.Start) swiped[0] = true } }
        snapshotFlow { pager.settledPage }.drop(1).collectLatest { page ->
            val (all, shown) = now
            val id = all.getOrNull(page) ?: return@collectLatest
            if (id == shown || shown == null) return@collectLatest
            // On its way to a pane it can seem to rest on another, when the way there changes. That isn't a choice.
            if (!swiped[0]) {
                delay(300)
                if (pager.isScrollInProgress || id == now.second) return@collectLatest
            }
            c.switchTo(id, towards = if (page > all.indexOf(shown)) 1 else -1)
            c.attempt { hub.focusBlock(sessionId, id) }
        }
    }
    // Pulling the first pane to the right uncovers the sessions, so it goes back to them.
    var pull by remember { mutableFloatStateOf(0f) }
    val far = with(LocalDensity.current) { 84.dp.toPx() }
    val fast = with(LocalDensity.current) { 600.dp.toPx() }
    val feel = LocalFeel.current
    val back = remember(pager, far, fast, feel) {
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
                if (was < far && pull >= far) feel(Feel.Tick)
                return Offset(available.x, 0f)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val gone = pull
                pull = 0f
                if (gone >= far || gone > far / 3 && available.x > fast) c.back()
                return if (gone > 0) available else Velocity.Zero
            }
        }
    }
    val lean by animateFloatAsState(pull / far, if (pull > 0) snap() else moving(Motion.settle()), label = "pull")
    Box(Modifier.fillMaxSize()) {
        Icon(Glyphs.ChevronLeft, null, Modifier.align(Alignment.CenterStart).graphicsLayer {
            val k = lean.coerceIn(0f, 1f)
            alpha = k * k
            translationX = (k * 22.dp.toPx()) - size.width / 2
            scaleX = 0.7f + 0.3f * k
            scaleY = scaleX
        }.size(21.dp), tint = rx.secondary)
        HorizontalPager(
            pager, Modifier.fillMaxSize().nestedScroll(back).graphicsLayer {
                // The arrow clears the edge when letting go would go back. Beyond it the pane resists the pull.
                translationX = 44.dp.toPx() * (lean.coerceIn(0f, 1f) + (lean - 1f).coerceIn(0f, 3f) * 0.18f)
            }, beyondViewportPageCount = 0, pageSpacing = 12.dp, key = { ids.getOrNull(it) ?: it },
            flingBehavior = PagerDefaults.flingBehavior(pager, snapPositionalThreshold = 0.32f),
        ) { page ->
            val p = panes.getOrNull(page) ?: return@HorizontalPager
            PaneView(c, hub, sessionId, p.blockId, focused = p.blockId == current, holding = pager.targetPage == page, hooks = hooks)
        }
    }
}

/** The little that a pane needs to know about its host, so that it isn't drawn again for the rest. */
private data class HubLink(val link: LinkState, val error: String?, val owner: String?, val asking: BlockInfo?, val gone: Boolean, val connectedAt: Long)

/**
 * One terminal, with what its program asks under it, and whatever covers it while it isn't live. With [holding], this
 * screen decides its size. [share] tells how much of the height that the whole tab loses is this pane's.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PaneView(
    c: Controller, hub: HostHub, sessionId: String, blockId: String, focused: Boolean, modifier: Modifier = Modifier, holding: Boolean = true, small: Boolean = false, share: (Int) -> Int = { it }, hooks: PaneHooks, onFocus: () -> Unit = {},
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
        Box(modifier.fillMaxSize().background(Color(theme.background)), contentAlignment = Alignment.Center) {
            EmptyState("Nothing to show here", availability, mood = Mood.Asleep, size = if (small) 72.dp else 96.dp)
        }
        return
    }
    val session = remember(blockId, hub, sessionId) { c.graph.terminal(hub, sessionId, blockId) }
    val stream by session.state.collectAsStateWithLifecycle()
    val native by session.terminal.collectAsStateWithLifecycle()
    val error by session.error.collectAsStateWithLifecycle()
    val st by hub.watch(blockId) { state ->
        val pane = state.findBlock(blockId)?.third
        val asking = state.blocks[blockId]?.takeIf { it.status?.state == ActivityState.Blocked && !it.exited }
        HubLink(state.link, state.error, pane?.owner, asking, pane == null, state.connectedAt)
    }
    val fonts = remember(settings.font) { Fonts.load(context, c.graph.store.fontDir, settings.font) }
    // Someone who follows the computer looks on. Nothing takes its size from it but a tap on Fit here.
    var fit by remember(blockId) { mutableStateOf(settings.resizeOnOpen && !settings.followFocus) }
    val viewing = settings.followFocus && !fit
    val owner = st.owner
    val elsewhere = owner != null && owner != hub.clientId && !(fit && holding)
    val view = remember(blockId) { TerminalView(context) }
    val steady = settings.isSteady(hub.host.id, blockId)
    val covered = LocalCovered.current
    var latest by remember(blockId) { mutableStateOf(true) }
    // Only the server knows that echo is off, so it's asked whenever that may have changed while the keyboard is there. Some
    // keyboards learn or compose whatever they're asked, and Return can do something else after a password.
    val typing = focused && session.hub.renderer(blockId) == dev.rexile.core.TERMINAL && WindowInsets.isImeVisible
    VisibleEffect(session, typing, stream) {
        if (typing && stream == StreamState.Live) try {
            session.output.whenQuiet(quietMs = 150, maxMs = 3_000, initially = true) {
                // Echo off with whole lines read is a password prompt. Full-screen programs turn both off.
                runCatching { hub.terminal(sessionId, blockId, "input_mode") }.onSuccess { view.hidden = !it.bool("echo") && it.bool("canonical") }
            }
        } finally {
            view.hidden = false
        } else view.hidden = false
    }
    if (focused && settings.holdToInterrupt) TellScripts(session, stream, view)
    val calls by rememberUpdatedState(hooks)
    val focus by rememberUpdatedState(onFocus)

    DisposableEffect(session) {
        session.holders++
        session.stream(c.graph.foreground.value)
        onDispose { c.graph.releaseTerminal(session) }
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
    LaunchedEffect(session, settings.followFocus && !c.following.paused) {
        if (settings.followFocus && !c.following.paused && fit) {
            fit = false
            session.hold(view, false)
        }
    }
    LaunchedEffect(focused, view) { if (focused) { calls.onView(blockId, view); view.requestFocus() } }
    VisibleEffect(session) {
        val feedback = if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.REJECT
            else android.view.HapticFeedbackConstants.LONG_PRESS
        session.bell.collect { view.performHapticFeedback(feedback) }
    }
    LaunchedEffect(native) { view.invalidate() }
    KeepScreenOn(c, hub, blockId, view, settings, holding && stream == StreamState.Live)

    val ime = WindowInsets.ime
    val target = WindowInsets.imeAnimationTarget
    val nav = WindowInsets.navigationBars
    val motion = animated()
    val constrained = LocalConstrained.current
    val ended = stream == StreamState.Ended
    val failed = !ended && (stream == StreamState.Failed || st.link == LinkState.Failed)
    val away = st.link != LinkState.Online && native != null
    // A picture of a moment ago. It's paler until it's true again.
    val pale = animateFloatAsState(if (away || ended) 0.5f else 1f, moving(tween(420, if (away) 350 else 0)), label = "live")
    // Height of the question under this terminal. It's measured first, and the terminal reads it in the same pass.
    val foot = remember { IntArray(1) }
    val taken = LocalFootTaken.current && focused
    val leaving = LocalLeaving.current
    Column(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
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
                        override val canCompose get() = hub.renderer(blockId) == dev.rexile.core.TERMINAL
                        override fun onCompose(text: String) = calls.onWrite(blockId, text)
                        override fun onFind(text: String) = calls.onFind(blockId, text)
                        override fun onTyping() = c.attention.here()
                        override fun onAtEnd(atEnd: Boolean) { latest = atEnd; calls.onAtEnd(blockId, atEnd) }
                    }
                    view.acceptFileDrops(c)
                    view.onBackground = { calls.onBackground(blockId, it) }
                    view.setOnFocusChangeListener { _, has -> if (has) focus() }
                    view
                },
                update = { v ->
                    v.cursorMotion = motion
                    v.constrained = constrained
                    v.configure(settings, theme, fonts)
                    v.leaving = leaving
                    v.attach(session)
                    v.fitted = !elsewhere && !viewing
                    v.steady = steady
                },
                modifier = Modifier.fillMaxSize().semantics { contentDescription = "Terminal" }.layout { m, limits ->
                    // Read in the same pass that applies the padding, so both always describe the same frame.
                    fun over(i: WindowInsets) = maxOf(i.getBottom(this), nav.getBottom(this))
                    if (steady) {
                        val lost = over(ime) - nav.getBottom(this) + (covered?.run { height - folded } ?: 0)
                        view.covered = share(lost) + foot[0]
                        view.planHeight(0)
                    } else {
                        // The panes of a split make room for the composer.
                        view.covered = (covered?.height?.takeUnless { small } ?: 0) + foot[0]
                        val slide = over(ime) - over(target) + if (small) covered?.leaving ?: 0 else 0
                        // A pane of a split gets back only its share. Counting on all of it would ask for a wrong size first.
                        view.planHeight(if (slide > 0) share(slide).coerceAtLeast(1) else slide)
                    }
                    // Android takes the focus from a view without any height, and the keyboard with it. A low window that turns gets there.
                    val p = m.measure(if (limits.maxHeight > 0) limits else limits.copy(minHeight = 1, maxHeight = 1))
                    // Without a layer while it's live, which is nearly always.
                    layout(p.width, minOf(p.height, limits.maxHeight)) { if (pale.value == 1f) p.place(0, 0) else p.placeWithLayer(0, 0) { alpha = pale.value } }
                },
            )
            if (settings.followFocus) FollowPill(c, hub, focused && holding && stream == StreamState.Live, viewing, { fit = true; c.following.paused = true }, Modifier.align(Alignment.TopCenter).padding(top = 8.dp, start = 12.dp, end = 12.dp))
            else Elsewhere(elsewhere && holding && stream == StreamState.Live, Modifier.align(Alignment.TopCenter).padding(top = 8.dp, start = 12.dp, end = 12.dp)) { fit = true }
            PaneState(
                c, hub, session, stream, st.link, native != null, st.gone, failed, error ?: st.error.takeIf { st.link == LinkState.Failed }, small, { session.retry(); if (st.link == LinkState.Failed) hub.restart() else hub.nudge() },
                { c.newTab(hub, sessionId, hub.state.value.blocks[blockId]?.run { process?.cwd ?: pwd }) }, { c.closePane(hub, sessionId, blockId) },
            )
            HistoryControls(session, view, !latest && !taken && !ended && !failed, Modifier.align(Alignment.BottomEnd).padding(10.dp)) {
                calls.onFind(blockId, "")
            }
        }
        val split = small || roomHeight() < 560.dp
        Box(Modifier.layout { m, limits -> val p = m.measure(limits); foot[0] = p.height; layout(p.width, p.height) { p.place(0, 0) } }) {
            // The status and its keys must come from the same snapshot. A missing agent must not fall back to shell keys.
            val info = st.asking?.takeIf { stream == StreamState.Live && st.link == LinkState.Online && !st.gone }
            val connectedAt = st.connectedAt
            val keys = if (info != null && Programs.find(info).agent) Suggestions.of(info, LocalServerOs.current, settings.ownKeys) else emptyList()
            AskFoot(
                c, session, info?.status, keys, tight = split || imeTarget(), cramped = roomHeight() < 480.dp && imeTarget(),
                hidden = taken || info?.status?.inferred == true && !latest,
                onRoom = { view.hideKeyboard() }, press = { if (it in keys) it.send(c, view, info, connectedAt) },
            ) { calls.onWrite(blockId, "") }
        }
    }
}

@Composable
private fun Elsewhere(show: Boolean, modifier: Modifier, onFit: () -> Unit) = AnimatedVisibility(show, modifier, enter = fadeIn(tween(200, 500)) + slideInVertically(moving(spring(0.74f, 380f))) { -it / 2 }, exit = fadeOut()) {
    val source = remember { MutableInteractionSource() }
    Floating(Modifier.springy(source, 0.95f)) {
        Row(Modifier.clickable(source, androidx.compose.foundation.LocalIndication.current, role = Role.Button, onClick = onFit).heightIn(min = 44.dp).padding(start = 14.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.MonitorSmartphone, null, Modifier.size(17.dp), tint = rx.secondary)
            Text("Sized for another device", Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = rx.secondary, maxLines = 1)
            Text("Fit here", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), color = rx.accent, maxLines = 1)
        }
    }
}

/** Whether the keyboard is up or on its way up. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun imeTarget() = WindowInsets.imeAnimationTarget.getBottom(LocalDensity.current) > 0

// ---- While it isn't live ----

/** What stands over a terminal that's opening, gone or out of reach. It says what's going on and what can be done. */
@Composable
private fun BoxScope.PaneState(c: Controller, hub: HostHub, of: Any, stream: StreamState, link: LinkState, drawn: Boolean, gone: Boolean, failed: Boolean, why: String?, small: Boolean, onRetry: () -> Unit, onNew: () -> Unit = {}, onClose: () -> Unit = {}) {
    val network by c.graph.network.collectAsStateWithLifecycle()
    // Starts out hidden even when it's needed from the first frame, so that a terminal that opens quickly never shows it.
    val opening = remember(of) { MutableTransitionState(false) }
    opening.targetState = !drawn && !failed && stream != StreamState.Ended
    AnimatedVisibility(opening, Modifier.matchParentSize(), enter = fadeIn(tween(240, 220)), exit = fadeOut(tween(180))) {
        val words = when {
            link == LinkState.Online -> null
            !network -> "No internet connection"
            link == LinkState.Connecting -> "Connecting to ${hub.host.name}…"
            else -> "Reconnecting to ${hub.host.name}…"
        }
        Box(Modifier.fillMaxSize()) {
            Lines(moving = network)
            var late by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { delay(1_400); late = true }
            AnimatedVisibility(late, Modifier.align(Alignment.Center), enter = fadeIn(tween(220)) + scaleIn(moving(Motion.settle()), 0.94f)) {
                Waiting(words ?: "Opening…", if (network) null else Glyphs.WifiOff)
            }
        }
    }
    // The header tells of the connection, so this is only for a stream that broke by itself.
    val behind = remember(of) { MutableTransitionState(false) }
    behind.targetState = drawn && !failed && link == LinkState.Online && (stream == StreamState.Reconnecting || stream == StreamState.Loading)
    AnimatedVisibility(behind, Modifier.align(Alignment.TopCenter).padding(top = 8.dp), enter = fadeIn(tween(200, 700)) + slideInVertically(moving(tween(260, 700, swift))) { -it / 2 }, exit = fadeOut(tween(160)) + slideOutVertically(moving(tween(180))) { -it / 2 }) { Waiting("Catching up…") }

    val over = remember(of) { MutableTransitionState(false) }
    val ended = stream == StreamState.Ended
    over.targetState = failed || ended && !gone
    // The screen moves on to another pane by itself in a moment, so there's nothing to choose.
    AnimatedVisibility(ended && gone, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp), enter = fadeIn(tween(160)) + slideInVertically(moving(spring(0.74f, 380f))) { it / 2 }, exit = fadeOut(tween(160))) { Waiting("This terminal ended", Glyphs.Power, rx.secondary) }
    AnimatedVisibility(
        over, Modifier.align(if (drawn) Alignment.BottomCenter else Alignment.Center).padding(12.dp),
        enter = fadeIn(tween(200, 150)) + slideInVertically(moving(spring(0.78f, 380f))) { it / 4 } + scaleIn(moving(spring(0.78f, 380f)), 0.94f), exit = fadeOut(tween(160)) + scaleOut(moving(tween(200)), 0.96f),
    ) {
        // What it said stays while it leaves.
        val was = remember { ended }
        if (was) Notice(
            Glyphs.Power, rx.secondary, rx.control, "This terminal ended", if (drawn) "Its last output stays here until you close it." else null,
            "New tab here", onNew, "Close", onClose, small,
        )
        else Notice(
            if (network) Glyphs.Unplug else Glyphs.WifiOff, rx.danger, rx.dangerSoft, if (!network && link != LinkState.Online) "No internet connection" else if (link == LinkState.Failed) "Can’t reach ${hub.host.name}" else "Can’t show this terminal", why,
            "Try again", onRetry, null, {}, small,
        )
    }
}

@Composable
private fun Waiting(text: String, icon: ImageVector? = null, tint: Color = rx.warning) = Floating(elevation = 6.dp) {
    Row(Modifier.heightIn(min = 38.dp).padding(start = 13.dp, end = 16.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        if (icon == null) Spinner(Modifier.size(15.dp), rx.accent, 2.dp) else Icon(icon, null, Modifier.size(16.dp), tint = tint)
        Swap(text, Modifier.padding(start = 9.dp), 0.97f) { Text(it, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1) }
    }
}

@Composable
private fun Notice(icon: ImageVector, tint: Color, back: Color, title: String, text: String?, main: String, onMain: () -> Unit, other: String?, onOther: () -> Unit, small: Boolean) =
    Floating(Modifier.widthIn(max = 420.dp).fillMaxWidth(), RoundedCornerShape(26.dp), elevation = 14.dp) {
        Column(Modifier.padding(if (small) 12.dp else 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!small) Box(Modifier.padding(end = 13.dp).popIn()) { Badge(icon, tint, back, 42.dp) }
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (text != null) Text(text, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (other != null) BigButton(other, onOther, Modifier.weight(1f), main = false, height = 46.dp)
                BigButton(main, onMain, Modifier.weight(1f), height = 46.dp)
            }
        }
    }

/** Holds the place of a terminal's text, in lines as uneven as text is, until the first of it arrives. */
@Composable
private fun Lines(moving: Boolean) {
    val t = LocalTermTheme.current
    var time by remember { mutableLongStateOf(0L) }
    if (moving && animated()) Ticks(48) { time = it }
    Box(Modifier.fillMaxSize().background(Color(t.background)).drawBehind {
        val ink = Color(t.foreground)
        val step = 21.dp.toPx()
        val tall = 9.dp.toPx()
        val left = 14.dp.toPx()
        val wide = (size.width - left * 2).coerceAtMost(560.dp.toPx())
        // A light goes over them from top to bottom, as reading does.
        val at = (time % 2_000L) / 2_000f * 1.6f - 0.3f
        widths.forEachIndexed { i, (from, share) ->
            val y = 12.dp.toPx() + i * step
            if (share == 0f || y > size.height) return@forEachIndexed
            val near = (1f - abs(at - i / widths.size.toFloat()) * 4f).coerceAtLeast(0f)
            val fade = 1f - i / widths.size.toFloat() * 0.8f
            drawRoundRect(ink, Offset(left + wide * from, y), Size(wide * share, tall), CornerRadius(tall / 2), alpha = (0.055f + 0.075f * near) * fade)
        }
    })
}

/** Where each line starts and how long it is, as shares of the width. */
private val widths = listOf(0f to 0.42f, 0f to 0f, 0f to 0.71f, 0.05f to 0.36f, 0f to 0f, 0f to 0.55f, 0.05f to 0.62f, 0.05f to 0.8f, 0.05f to 0.27f, 0f to 0f, 0f to 0.48f, 0f to 0.66f, 0f to 0.18f)

/** Only while reading scrollback. The way back to live output stays at the very edge as the label comes in. */
@Composable
private fun HistoryControls(session: TerminalSession, view: TerminalView, show: Boolean, modifier: Modifier, onFind: () -> Unit) {
    var fresh by remember(session) { mutableStateOf(false) }
    if (show) VisibleEffect(session) { fresh = false; session.output.next(); fresh = true }
    val motion = animated()
    AnimatedVisibility(
        show, modifier,
        enter = if (motion) fadeIn(tween(125)) + scaleIn(Motion.settle(), 0.82f, androidx.compose.ui.graphics.TransformOrigin(1f, 1f)) else EnterTransition.None,
        exit = if (motion) fadeOut(tween(105)) + scaleOut(tween(130), 0.86f) else ExitTransition.None,
    ) {
        BoxWithConstraints {
            val enough = maxWidth >= 110.dp && maxHeight >= 90.dp
            val label = enough && maxWidth >= 242.dp && LocalDensity.current.fontScale <= 1.3f
            val feel = LocalFeel.current
            val source = remember { MutableInteractionSource() }
            val back by animateColorAsState(if (fresh) rx.accent else rx.raised, moving(Motion.tint()), label = "end")
            val ink by animateColorAsState(if (fresh) rx.onAccent else rx.content, moving(Motion.tint()), label = "end ink")
            Floating(elevation = 8.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (enough) Box {
                        var menu by remember { mutableStateOf(false) }
                        IconTap(Glyphs.History, "History controls", { feel(Feel.Key); menu = true }, tint = rx.content, size = 18.dp)
                        Menu(menu, { menu = false }) {
                            item("Find in history…", Glyphs.Search, onClick = onFind)
                            item("Oldest output", Glyphs.ArrowUp) { view.jumpToStart() }
                            line()
                            item("Previous prompt", Glyphs.ChevronUp) { view.scrollPrompts(-1) }
                            item("Next prompt", Glyphs.ChevronDown) { view.scrollPrompts(1) }
                        }
                    }
                    Row(
                        Modifier.springy(source, 0.9f).height(44.dp).widthIn(min = 44.dp).clip(CircleShape).background(back)
                            .clickable(source, androidx.compose.foundation.LocalIndication.current, role = Role.Button) { feel(Feel.Key); view.jumpToEnd() }
                            .semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = if (fresh) "New output. Jump to it" else "Jump to the newest output"
                            }, Arrangement.Center, Alignment.CenterVertically,
                    ) {
                        if (fresh && label) Text("New output", Modifier.padding(start = 14.dp, end = 6.dp).clearAndSetSemantics {}, color = ink, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1)
                        Icon(Glyphs.ToEnd, null, Modifier.padding(end = if (fresh && label) 14.dp else 0.dp).size(19.dp), tint = ink)
                    }
                }
            }
        }
    }
}
