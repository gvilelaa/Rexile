package dev.rexile.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.core.Choice
import dev.rexile.core.LinkState
import dev.rexile.data.ColorSchemePref
import dev.rexile.data.Settings
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// ---- Alerts ----

@Composable
internal fun AlertsStep(c: Controller, s: Setup) {
    val settings = remember { c.graph.settings.value }
    var away by rememberSaveable { mutableStateOf(!s.tour || settings.keepConnected && settings.notifyActivity) }
    var denied by rememberSaveable { mutableStateOf(false) }
    fun save(on: Boolean) = c.graph.store.updateSettings { if (on) it.copy(keepConnected = true, notifyActivity = true) else it.copy(keepConnected = false) }
    val access = rememberNotificationAccess(c) { granted ->
        if (granted) { save(true); s.next(SetupStep.Alerts) } else { denied = true; away = false }
    }
    // Allowed after all, in Android's settings.
    LaunchedEffect(access.enabled) { if (denied && access.enabled) { denied = false; away = true } }
    Feels(SetupStep.Alerts, if (away) Mood.Curious else Mood.Calm, Offset(0.1f, 1f))
    StepPage(
        "Know when you’re needed", "Choose when to get alerts if an agent needs an answer, finishes or fails.",
        actions = {
            BigButton("Continue", { if (away && !access.enabled) access.request() else { save(away); s.next(SetupStep.Alerts) } }, Modifier.fillMaxWidth(), height = 54.dp)
        },
    ) {
        val preview = roomHeight() >= 700.dp && LocalDensity.current.fontScale <= 1.25f
        if (preview) Preview(away)
        Column(Modifier.padding(top = if (preview) 14.dp else 0.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Option(
                "Wherever I am", "Rexile stays connected in the background. This uses more battery and shows a quiet notice.",
                Glyphs.Bell, away,
            ) { away = true }
            Option("Only while Rexile is open", "Check who’s waiting when you come back.", Glyphs.Eye, !away) { away = false }
        }
        Reveal(denied) {
            Column(Modifier.padding(top = 14.dp)) {
                Hint("Notifications are off. Continue without them or allow them in Android’s settings.", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                BigButton("Open Android’s settings", access.openSettings, Modifier.padding(top = 10.dp), main = false, height = 44.dp)
            }
        }
        if (!denied) Hint(if (away && !access.enabled) "Android asks for your permission next." else "You can change this at any time in Settings.", Modifier.padding(top = 14.dp))
    }
}

/** What each choice looks like on the phone: the alert and the notice that stays, or nothing at all. */
@Composable
private fun Preview(away: Boolean) {
    val moving = animated()
    val shape = MaterialTheme.shapes.large
    var given by remember { mutableStateOf<Choice?>(null) }
    val feel = LocalFeel.current
    LaunchedEffect(given) { if (given != null) { delay(2_600); given = null } }
    Box(Modifier.fillMaxWidth().heightIn(min = 178.dp).clip(shape).border(1.dp, rx.strokeSubtle, shape)) {
        Aurora(rx.isDark, Modifier.matchParentSize(), moving = false)
        Pictured {
            val ink = if (rx.isDark) Color.White else Color(0xFF1B1B2F)
            androidx.compose.animation.AnimatedVisibility(!away, Modifier.align(Alignment.Center), enter = if (moving) fadeIn(tween(220, 120)) else EnterTransition.None, exit = if (moving) fadeOut(tween(90)) else ExitTransition.None) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Glyphs.BellOff, null, Modifier.size(24.dp), tint = ink.copy(alpha = 0.75f))
                    Text("Quiet until you open Rexile", Modifier.padding(top = 9.dp), color = ink.copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge)
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                away, Modifier.padding(horizontal = 12.dp), enter = if (moving) slideInVertically(spring(0.72f, 260f)) { -it } + fadeIn(tween(160)) else EnterTransition.None,
                exit = if (moving) slideOutVertically(tween(220, easing = swift)) { -it } + fadeOut(tween(160)) else ExitTransition.None,
            ) {
                Column(Modifier.padding(vertical = 12.dp)) {
                    Alert("Claude Code needs you", "May I run the tests?", given) { n -> feel(Feel.Confirm); given = Choice(n, if (n == 1) "Yes" else "No") }
                    Row(Modifier.padding(top = 8.dp).clip(CircleShape).background(rx.raised.copy(alpha = 0.72f)).padding(start = 9.dp, end = 14.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(androidx.compose.ui.res.painterResource(dev.rexile.R.drawable.ic_stat), null, Modifier.size(17.dp), tint = rx.secondary)
                        Text("Connected to your computer", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = rx.secondary)
                    }
                }
            }
        }
    }
}

/** One of a few answers, with enough said about it to choose. */
@Composable
private fun Option(title: String, detail: String, icon: ImageVector, on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val edge by animateColorAsState(if (on) rx.accent else rx.strokeSubtle, moving(Motion.tint()), label = "edge")
    val tap = LocalTap.current
    val shape = MaterialTheme.shapes.large
    Row(
        Modifier.fillMaxWidth().springy(source, 0.98f).clip(shape).background(rx.card).border(if (on) 2.dp else 1.dp, edge, shape)
            .selectable(on, source, null, role = Role.RadioButton) { if (!on) tap(); onClick() }.padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val mine = if (icon === Glyphs.Bell) Modifier.ring(on, on) else Modifier.blink(on)
        Icon(icon, null, Modifier.padding(top = 1.dp).then(mine).size(22.dp), tint = if (on) rx.content else rx.secondary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
        }
        val mark by animateFloatAsState(if (on) 1f else 0f, moving(spring(0.55f, Spring.StiffnessMedium)), label = "mark")
        Box(Modifier.size(24.dp).clip(CircleShape).border(1.5.dp, if (on) rx.accent else rx.stroke, CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(24.dp).graphicsLayer { scaleX = mark; scaleY = mark; alpha = mark.coerceIn(0f, 1f) }.clip(CircleShape).background(rx.accent), contentAlignment = Alignment.Center) {
                Tick(on, 15.dp, rx.onAccent, Modifier.clearAndSetSemantics {})
            }
        }
    }
}

// ---- Look ----

/** A few themes that differ, rather than the whole collection, which is in the settings. */
private val picks = mapOf(
    true to listOf("Rexile Dark", "Catppuccin Mocha", "TokyoNight", "Gruvbox Dark", "Nord", "Dracula", "Rose Pine", "Everforest Dark Med", "Black"),
    false to listOf("Rexile Light", "Catppuccin Latte", "TokyoNight Day", "Gruvbox Light", "Nord Light", "Rose Pine Dawn", "Everforest Light Med", "iTerm2 Solarized Light"),
)

@Composable
internal fun LookStep(c: Controller, s: Setup) {
    val settings by c.graph.settings.collectAsStateWithLifecycle()
    fun set(f: (Settings) -> Settings) = c.graph.store.updateSettings(f)
    val hubs by c.graph.hubs.collectAsStateWithLifecycle()
    val here = hubs.firstOrNull { it.host.id == s.hostId }
    val empty = here?.state?.collectAsStateWithLifecycle()?.value?.let { it.link == LinkState.Online && it.sessions.isEmpty() } == true
    val dark = rx.isDark
    val compact = roomHeight() < 740.dp || LocalDensity.current.fontScale > 1.25f
    Feels(SetupStep.Look, Mood.Happy)
    StepPage(
        "Make it yours", if (compact) "Try a theme and text size." else "Match Rex on your computer or try a new theme. Your terminal updates as you choose.",
        actions = { BigButton(if (s.tour || hubs.isEmpty()) "Done" else if (empty) "Start a terminal" else "See my sessions", { s.next(SetupStep.Look) }, Modifier.fillMaxWidth(), height = 54.dp) },
    ) {
        Sample(c, settings, compact)
        Segments(listOf(ColorSchemePref.Auto to if (compact) "Auto" else "Automatic", ColorSchemePref.Light to "Light", ColorSchemePref.Dark to "Dark"), settings.colorScheme, { v -> set { it.copy(colorScheme = v) } }, Modifier.padding(top = if (compact) 10.dp else 16.dp))
        val themes by produceState(emptyList<TermTheme>(), dark) { value = withContext(Dispatchers.Default) { picks.getValue(dark).mapNotNull(Themes::find) } }
        val tap = LocalTap.current
        LazyRow(Modifier.padding(top = if (compact) 8.dp else 14.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            item("rex") {
                Swatch(if (settings.followRex && settings.rexFrom.isNotEmpty()) c.graph.theme(settings) else null, "Like Rex", settings.followRex) { tap(); c.attempt { c.graph.rexTheme.followRex() } }
            }
            items(themes, key = { it.name }) { t ->
                val on = !settings.followRex && (if (dark) settings.darkTheme else settings.lightTheme) == t.name
                Swatch(t, short(t.name), on) { tap(); set { it.withTheme(t) } }
            }
        }
        Hint(
            when {
                !settings.followRex -> "There are more than 800 themes in Settings, and you can bring your own."
                settings.rexFrom.isNotEmpty() -> "This is the theme of Rex on ${settings.rexFrom}. It changes when you change it there."
                else -> "Rexile will match your computer’s theme once a terminal is open there."
            }, Modifier.padding(top = 10.dp).heightIn(min = 36.dp),
        )
        Column(Modifier.padding(top = 16.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card)) {
            SliderRow("Text size", settings.fontSize.coerceIn(8f, 20f), 8f..20f, 11, { "%.0f".format(it) }, live = true) { v -> set { it.copy(fontSize = v) } }
        }
    }
}

private fun short(name: String) = name.removePrefix("iTerm2 ").removePrefix("Catppuccin ").removeSuffix(" Med").replace("TokyoNight", "Tokyo Night")

/** A theme as a small terminal with something on its screen. */
@Composable
private fun Swatch(t: TermTheme?, name: String, on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val edge by animateColorAsState(if (on) rx.accent else Color.Transparent, moving(Motion.tint()), label = "edge")
    val shape = RoundedCornerShape(14.dp)
    val scale = LocalDensity.current.fontScale
    Column(Modifier.width(if (scale > 1.25f) 112.dp else 92.dp).springy(source, 0.95f).selectable(on, source, null, role = Role.RadioButton, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.border(2.dp, edge, RoundedCornerShape(18.dp)).padding(4.dp).fillMaxWidth().height(68.dp).clip(shape).background(t?.let { Color(it.background) } ?: rx.control).border(0.75.dp, rx.strokeSubtle, shape)) {
            if (t == null) Icon(Glyphs.MonitorSmartphone, null, Modifier.align(Alignment.Center).size(24.dp), tint = rx.content)
            else Canvas(Modifier.fillMaxSize()) {
                val u = 1.dp.toPx()
                var y = 14 * u
                fun line(from: Float, vararg parts: Pair<Int, Int>) {
                    var x = from * u
                    parts.forEach { (color, wide) -> drawLine(Color(color), Offset(x, y), Offset(x + wide * u, y), 4 * u, StrokeCap.Round); x += (wide + 8) * u }
                    y += 10.5f * u
                }
                fun prompt() {
                    drawPath(Path().apply { moveTo(10 * u, y - 3 * u); lineTo(13.5f * u, y); lineTo(10 * u, y + 3 * u) }, Color(t.ansi[2]), style = Stroke(1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                prompt()
                line(21f, t.ansi[4] to 14, t.foreground to 26)
                line(12f, t.ansi[3] to 5, t.foreground to 34)
                line(12f, t.ansi[1] to 5, t.foreground to 22, t.ansi[5] to 12)
                line(12f, t.ansi[6] to 24, t.ansi[2] to 10)
                prompt()
                drawRoundRect(Color(t.cursor), Offset(19 * u, y - 4 * u), Size(5 * u, 8 * u), CornerRadius(1.2f * u))
            }
            androidx.compose.animation.AnimatedVisibility(on, Modifier.align(Alignment.BottomEnd).padding(6.dp), enter = if (animated()) scaleIn(Motion.pop()) + fadeIn(tween(90)) else EnterTransition.None, exit = if (animated()) fadeOut(tween(90)) else ExitTransition.None) {
                Box(Modifier.size(19.dp).clip(CircleShape).background(rx.accent), contentAlignment = Alignment.Center) { Tick(true, 12.dp, rx.onAccent, Modifier.clearAndSetSemantics {}) }
            }
        }
        Text(name, Modifier.padding(top = 5.dp, bottom = 2.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = if (on) rx.content else rx.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A terminal in the app, small: its head, a few lines in the real font, size and colors, and the keys under it. */
@Composable
private fun Sample(c: Controller, settings: Settings, compact: Boolean) {
    val t = LocalTermTheme.current
    val font: FontFamily = terminalFont(c, settings.font)
    val size by animateFloatAsState(settings.fontSize.coerceIn(8f, 20f), moving(spring(0.8f, Spring.StiffnessMediumLow)), label = "size")
    fun ink(i: Int) = SpanStyle(Color(t.ansi[i]))
    val text = remember(t, compact) {
        buildAnnotatedString {
            fun prompt() {
                withStyle(ink(4)) { append("~/shop") }
                if (!compact) withStyle(ink(5)) { append(" main") }
                withStyle(ink(2)) { append(" ❯ ") }
            }
            prompt()
            append(if (compact) "ls\n" else "git status -s\n")
            if (compact) {
                withStyle(ink(5)) { append("src") }
                append("  cart.ts\n")
            } else {
                withStyle(ink(3)) { append(" M ") }; append("cart.ts\n")
                withStyle(ink(2)) { append("A  ") }; append("cart.test.ts\n")
                withStyle(ink(1)) { append(" D ") }; append("old-cart.ts\n")
            }
            prompt()
            withStyle(SpanStyle(background = Color(t.cursor))) { append(" ") }
        }
    }
    val shape = MaterialTheme.shapes.large
    val front = Color(t.foreground)
    Column(Modifier.fillMaxWidth().clip(shape).background(Color(t.background)).border(0.75.dp, rx.stroke, shape).clearAndSetSemantics {}) {
        if (!compact) Pictured {
            Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                ProgramTile(dev.rexile.core.Programs.shell, 24.dp, behind = Color(t.background))
                Text("shop", Modifier.padding(start = 9.dp).weight(1f), color = front, style = MaterialTheme.typography.labelLarge)
                Icon(Glyphs.More, null, Modifier.size(18.dp), tint = front.copy(alpha = 0.6f))
            }
        }
        Box(Modifier.fillMaxWidth().height(if (compact) 92.dp else 116.dp).clipToBounds().padding(horizontal = 14.dp, vertical = 9.dp), contentAlignment = Alignment.CenterStart) {
            Text(text, Modifier.wrapContentHeight(Alignment.Bottom, unbounded = true), color = front, style = TextStyle(fontFamily = font, fontSize = size.sp, lineHeight = (size * 1.36f).sp), softWrap = false)
        }
        if (!compact) Pictured {
            Row(Modifier.background(rx.raised).padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("esc", "tab", "ctrl", "↑", "↓").forEach {
                    Box(Modifier.weight(1f).height(26.dp).clip(RoundedCornerShape(8.dp)).background(rx.control), contentAlignment = Alignment.Center) { Text(it, style = MaterialTheme.typography.labelMedium, color = rx.content) }
                }
            }
        }
    }
}
