package dev.rexile.ui

import android.os.PowerManager
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.LayoutDirection
import dev.rexile.core.ServerOs
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.KeySpec
import dev.rexile.core.Program

/**
 * The window's size in pixels, from its own layout. It follows split-screen and freeform resizing even when the device
 * configuration is unchanged. Before Android 13 Compose's own [LocalWindowInfo] can keep the size from before a turn.
 */
internal val LocalRoom = compositionLocalOf<IntSize?> { null }

@Composable
internal fun room(): IntSize = LocalRoom.current ?: LocalWindowInfo.current.containerSize

@Composable
internal fun roomHeight(): Dp = with(LocalDensity.current) { room().height.toDp() }

@Composable
internal fun roomWidth(): Dp = with(LocalDensity.current) { room().width.toDp() }

internal val LocalMotion = compositionLocalOf { true }
internal val LocalConstrained = compositionLocalOf { false }

internal data class DisplayPolicy(val motion: Boolean, val constrained: Boolean)

/** Observe changes only while visible. An accessibility preference for reduced motion on its
 * own doesn't change the cadence of terminal output. */
@Composable
internal fun displayPolicy(): DisplayPolicy {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    fun policy(thermal: Int): DisplayPolicy {
        val constrained = power.isPowerSaveMode || thermal >= PowerManager.THERMAL_STATUS_SEVERE
        val motion = !constrained && android.provider.Settings.Global.getFloat(
            context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        ) > 0f
        return DisplayPolicy(motion, constrained)
    }
    var display by remember(context) { mutableStateOf(policy(power.currentThermalStatus)) }
    androidx.lifecycle.compose.LifecycleStartEffect(context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, intent: android.content.Intent) {
                display = policy(power.currentThermalStatus)
            }
        }
        val listener = PowerManager.OnThermalStatusChangedListener { display = policy(it) }
        context.registerReceiver(receiver, android.content.IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        val animations = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { display = policy(power.currentThermalStatus) }
        }
        context.contentResolver.registerContentObserver(
            android.provider.Settings.Global.getUriFor(android.provider.Settings.Global.ANIMATOR_DURATION_SCALE), false, animations,
        )
        power.addThermalStatusListener(listener)
        display = policy(power.currentThermalStatus)
        onStopOrDispose {
            context.contentResolver.unregisterContentObserver(animations)
            power.removeThermalStatusListener(listener)
            context.unregisterReceiver(receiver)
        }
    }
    return display
}

@Composable
fun animated(): Boolean = LocalMotion.current

/** A program's tile. The tiles of a tab's other panes peek out behind it, like cards in a stack. */
@Composable
fun ProgramTile(p: Program, size: Dp = 30.dp, stacked: List<Program> = emptyList(), dot: Boolean = false, modifier: Modifier = Modifier, behind: Color = rx.card) {
    val t = rx
    val depth = minOf(2, stacked.size)
    val tileWidth = size * (1f - depth * 0.09f)
    val tileHeight = tileWidth * 0.79f
    Box(modifier.size(size), contentAlignment = Alignment.CenterStart) {
        for (back in depth downTo 0) {
            val program = if (back == 0) p else stacked[back - 1]
            val face = Modifier.offset(x = size * 0.09f * back).size(tileWidth, tileHeight * (1f - 0.06f * back))
                .then(if (depth > 0 && back == 0) Modifier.graphicsLayer { rotationZ = -4f } else Modifier)
            if (program.tile != null) {
                Image(painterResource(program.tile), null, face)
            } else {
                ProgramMark(program, tileHeight, face)
            }
        }
        // One that was there from the start doesn't make a show of it.
        val old = remember { dot }
        if (dot) {
            Box(
                Modifier.align(Alignment.TopStart).offset(x = tileWidth - size * 0.24f).popIn(!old).size(size * 0.34f).clip(CircleShape)
                    .background(behind).padding(1.5.dp).clip(CircleShape).background(t.accent),
            )
        }
    }
}

/** Programs outside the Superlogical catalog use a bundled vector or their initial. */
@Composable
private fun ProgramMark(p: Program, height: Dp, modifier: Modifier) {
    val shape = RoundedCornerShape(height * 0.29f)
    Box(
        modifier.clip(shape).background(Brush.verticalGradient(listOf(Color(p.from), Color(p.to))))
            .border(0.75.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.34f), Color.Black.copy(alpha = 0.12f))), shape),
        contentAlignment = Alignment.Center,
    ) {
        val logo = p.logo?.let(Logos::of)
        if (logo != null) Icon(logo, null, Modifier.size(height * 0.64f), tint = Color.White)
        else Text(
            p.glyph.ifEmpty { "▪" }, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1,
            fontSize = (height.value * 0.62f).sp, lineHeight = (height.value * 0.75f).sp,
        )
    }
}

/** Three dots that breathe while a program works. An agent can work for hours, so they move in small steps. */
@Composable
fun WorkingDots(color: Color = rx.tertiary) {
    var time by remember { mutableLongStateOf(0L) }
    val moving = animated()
    if (moving) Ticks(80) { time = it }
    androidx.compose.foundation.Canvas(Modifier.size(21.dp, 5.dp).semantics { contentDescription = "Working" }) {
        val r = size.height / 2
        repeat(3) { i ->
            val at = ((time - i * 150L).mod(1_120L)) / 560f
            val a = if (!moving) 1f else 0.3f + 0.7f * (if (at < 1f) at else 2f - at)
            drawCircle(color, r, androidx.compose.ui.geometry.Offset(r + i * 8.dp.toPx(), r), alpha = a)
        }
    }
}

/** Turns while something is on its way. That can be long without a network, so it's lighter than the usual one. */
@Composable
fun Spinner(modifier: Modifier, color: Color, stroke: Dp) {
    var time by remember { mutableLongStateOf(0L) }
    if (animated()) Ticks(40) { time = it }
    androidx.compose.foundation.Canvas(modifier.semantics { contentDescription = "Loading" }) {
        val w = stroke.toPx()
        drawArc(
            color, time.mod(1_000L) * 0.36f, 270f, false, androidx.compose.ui.geometry.Offset(w / 2, w / 2), androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
            style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
    }
}

@Composable
fun Pill(text: String, color: Color = rx.content, container: Color = rx.control) {
    Text(text, color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1, modifier = Modifier.clip(CircleShape).background(container).padding(horizontal = 8.dp, vertical = 3.dp))
}

/** The system of the server whose keys are on screen. */
val LocalServerOs = compositionLocalOf { ServerOs.Mac }

/** The command palette's icon: ⌘ for a Mac, which other keyboards don't have. */
val commandGlyph: ImageVector @Composable get() = if (LocalServerOs.current.pc) Glyphs.Search else Glyphs.Command

/** A key as it looks on a keyboard, for showing shortcuts. */
@Composable
fun Keycaps(keys: List<String>, modifier: Modifier = Modifier) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
    keys.forEachIndexed { i, spec ->
        if (i > 0) Spacer(Modifier.width(3.dp))
        KeySpec.label(spec, LocalServerOs.current).forEach {
            Text(
                it, color = rx.secondary, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(rx.control).border(0.5.dp, rx.strokeSubtle, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

/** What floats above content: a hairline that catches the light, and a soft shadow under it. */
@Composable
fun Floating(modifier: Modifier = Modifier, shape: Shape = CircleShape, color: Color = rx.raised, elevation: Dp = 6.dp, content: @Composable () -> Unit) =
    Surface(modifier, shape, color, contentColor = rx.content, shadowElevation = elevation, border = BorderStroke(0.75.dp, rx.sheen), content = content)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RoundButton(
    icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 46.dp,
    container: Color = rx.raised, tint: Color = rx.content, elevation: Dp = 0.dp, onLongClick: (() -> Unit)? = null, badge: Boolean = false,
    source: MutableInteractionSource = remember { MutableInteractionSource() }, iconModifier: Modifier = Modifier,
) {
    val back by animateColorAsState(container, moving(Motion.tint()), label = "button")
    val ink by animateColorAsState(tint, moving(Motion.tint()), label = "button ink")
    Box(modifier) {
        Floating(Modifier.springy(source, 0.9f), color = back, elevation = elevation) {
            Box(
                Modifier.size(size).combinedClickable(source, androidx.compose.foundation.LocalIndication.current, role = Role.Button, onLongClick = onLongClick, onClick = onClick).semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) { SwapIcon(icon, ink, iconModifier.size(size * 0.46f)) }
        }
        val old = remember { badge }
        if (badge) Box(Modifier.align(Alignment.TopEnd).padding(size * 0.1f).popIn(!old).size(10.dp).clip(CircleShape).background(container).padding(1.5.dp).clip(CircleShape).background(rx.accent))
    }
}

/** A plain icon that can be tapped, for toolbars that already have a background. */
@Composable
fun IconTap(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = rx.secondary, size: Dp = 20.dp, reach: Dp = 44.dp, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.size(reach).clip(CircleShape).clickable(source, LocalIndication.current, enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.springy(source, 0.8f).size(size).alpha(if (enabled) 1f else 0.35f), tint = tint) }
}

/** A wide button. The main one of a screen is solid ink on paper, and the rest stay quiet. */
@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, main: Boolean = true, enabled: Boolean = true, danger: Boolean = false, height: Dp = 52.dp, quiet: Color = rx.control, busy: Boolean = false) {
    val source = remember { MutableInteractionSource() }
    val back = when {
        danger -> rx.dangerSoft
        main -> rx.content
        else -> quiet
    }
    val ink = when {
        danger -> rx.danger
        main -> rx.page
        else -> rx.content
    }
    val fill by animateColorAsState(back.copy(alpha = if (enabled) back.alpha else 0.4f), moving(Motion.tint()), label = "button")
    val words by animateColorAsState(ink, moving(Motion.tint()), label = "button ink")
    Row(
        modifier.springy(source, 0.965f).heightIn(min = height.coerceAtLeast(44.dp)).clip(RoundedCornerShape(height / 2)).background(fill)
            .clickable(source, LocalIndication.current, enabled && !busy, role = Role.Button, onClick = onClick)
            .semantics { if (busy) stateDescription = "In progress" }
            .padding(horizontal = if (height < 48.dp) 15.dp else 19.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (busy) Spinner(Modifier.padding(end = 10.dp).size(17.dp), words, 2.dp)
        else if (icon != null) Icon(icon, null, Modifier.padding(end = 9.dp).size(19.dp), tint = words)
        Swap(text, from = 0.97f) {
            Text(it, color = words, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A choice that can be on or off, in a row of them. */
@Composable
fun Chip(text: String, on: Boolean, onClick: () -> Unit, icon: ImageVector? = null) {
    val source = remember { MutableInteractionSource() }
    val tap = LocalTap.current
    val back by animateColorAsState(if (on) rx.content else rx.control, moving(Motion.tint()), label = "chip")
    val ink by animateColorAsState(if (on) rx.page else rx.content, moving(Motion.tint()), label = "chip ink")
    Row(
        Modifier.springy(source, 0.94f).heightIn(min = 40.dp).clip(CircleShape).background(back).selectable(on, source, null, role = Role.RadioButton) { if (!on) tap(false); onClick() }.padding(horizontal = 13.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 6.dp).size(15.dp), tint = ink)
        Text(text, color = ink, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1)
    }
}

/** One of a few, side by side, with the choice sliding between them. */
@Composable
fun <T> Segments(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val i = options.indexOfFirst { it.first == selected }
    val slide = rememberSlide(i.coerceAtLeast(0).toFloat())
    val thumb = if (rx.isDark) rx.pressed else Color.White
    val tap = LocalTap.current
    Row(
        modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup().clip(RoundedCornerShape(13.dp)).background(rx.strokeSubtle).padding(3.dp).drawBehind {
            if (i < 0) return@drawBehind
            val w = size.width / options.size
            val left = if (layoutDirection == LayoutDirection.Rtl) options.size - 1 - slide.end else slide.start
            drawRoundRect(thumb, Offset(left * w, 0f), Size((slide.end - slide.start + 1) * w, size.height), CornerRadius(10.dp.toPx()))
        },
    ) {
        options.forEach { (v, label) -> Segment(label, v == selected, Modifier.weight(1f)) { if (v != selected) tap(false); onSelect(v) } }
    }
}

@Composable
private fun Segment(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val ink by animateColorAsState(if (on) rx.content else rx.secondary, moving(Motion.tint()), label = "segment")
    Box(modifier.fillMaxHeight().heightIn(min = 38.dp).clip(RoundedCornerShape(10.dp)).selectable(on, source, null, role = Role.RadioButton, onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(label, Modifier.springy(source, 0.92f), color = ink, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(11.sp, 14.sp, 0.5.sp))
    }
}

// ---- Menus ----

class MenuScope(private val close: () -> Unit) {
    @Composable
    fun item(
        title: String, icon: ImageVector? = null, danger: Boolean = false, enabled: Boolean = true, keys: List<String>? = null, leading: (@Composable () -> Unit)? = null,
        note: String? = null, more: Boolean = false, stay: Boolean = false, onClick: () -> Unit,
    ) {
        val ink = if (danger) rx.danger else rx.content
        val source = remember { MutableInteractionSource() }
        Row(
            // [stay] is for items that open a second page of the same menu.
            Modifier.padding(horizontal = 6.dp).fillMaxWidth().clip(RoundedCornerShape(13.dp)).clickable(source, LocalIndication.current, enabled, role = Role.Button) { if (!stay) close(); onClick() }
                .heightIn(min = 45.dp).padding(horizontal = 11.dp, vertical = 7.dp).alpha(if (enabled) 1f else 0.4f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null || icon != null) Box(Modifier.springy(source, 0.82f).padding(end = 13.dp).size(20.dp), contentAlignment = Alignment.Center) {
                if (leading != null) leading() else icon?.let { Icon(it, null, Modifier.size(18.dp), tint = if (danger) rx.danger else rx.secondary) }
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!more && keys != null && hasKeyboard()) Spacer(Modifier.width(10.dp))
            if (more) Icon(Glyphs.ChevronRight, null, Modifier.size(16.dp), tint = rx.tertiary) else if (keys != null && hasKeyboard()) Keycaps(keys)
        }
    }

    /** What's used most, side by side and larger, at the head of a long menu. */
    @Composable
    fun tiles(content: @Composable TileScope.() -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(top = 2.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { TileScope(this, close).content() }

    /** Names what the items under it are about. */
    @Composable
    fun label(text: String) = Text(text, Modifier.padding(start = 17.dp, end = 17.dp, top = 8.dp, bottom = 4.dp), style = MaterialTheme.typography.labelMedium, color = rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)

    @Composable
    fun line() = HorizontalDivider(Modifier.padding(horizontal = 17.dp, vertical = 5.dp), thickness = 0.75.dp, color = rx.strokeSubtle)
}

class TileScope(private val row: RowScope, private val close: () -> Unit) {
    @Composable
    fun tile(title: String, icon: ImageVector, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) = with(row) {
        ActionTile(title, icon, Modifier.weight(1f), enabled, danger) { close(); onClick() }
    }
}

/** An action with its icon over its name, for a few of them side by side. */
@Composable
fun ActionTile(title: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false, on: Boolean = false, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val shown by animateFloatAsState(if (enabled) 1f else 0.35f, moving(Motion.tint()), label = "tile")
    val back by animateColorAsState(if (on) rx.accentSoft else if (danger) rx.dangerSoft else rx.control, moving(Motion.tint()), label = "tile back")
    val ink by animateColorAsState(if (on) rx.accent else if (danger) rx.danger else rx.content, moving(Motion.tint()), label = "tile ink")
    Column(
        modifier.springy(source, 0.93f).clip(RoundedCornerShape(16.dp)).background(back).clickable(source, LocalIndication.current, enabled, role = Role.Button, onClick = onClick).heightIn(min = 66.dp).padding(horizontal = 4.dp, vertical = 11.dp).alpha(shown),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        SwapIcon(icon, ink, Modifier.size(20.dp))
        Swap(title, Modifier.padding(top = 6.dp), 0.96f) { Text(it, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(11.sp, 12.sp, 0.5.sp)) }
    }
}

@Composable
fun Menu(open: Boolean, onClose: () -> Unit, offset: DpOffset = DpOffset(0.dp, 6.dp), content: @Composable MenuScope.() -> Unit) = DropdownMenu(
    open, onClose, Modifier.widthIn(min = 220.dp, max = 330.dp), offset, shape = RoundedCornerShape(22.dp), containerColor = rx.raised, shadowElevation = 18.dp, tonalElevation = 0.dp,
    border = BorderStroke(0.75.dp, rx.sheen),
) { MenuScope(onClose).content() }

// ---- Settings rows ----

/** A rounded card that holds rows, with hairlines between them. A [fluid] one gains and loses rows. */
@Composable
fun Group(title: String? = null, footer: String? = null, modifier: Modifier = Modifier, fluid: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.cascade().fillMaxWidth().padding(bottom = 24.dp)) {
        if (title != null) Text(title, style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp), color = rx.secondary, modifier = Modifier.fillMaxWidth().spotted(title).padding(start = 16.dp, bottom = 8.dp).semantics { heading() })
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card).then(if (fluid && animated()) Modifier.animateContentSize(Motion.size()) else Modifier), content = content)
        if (footer != null) Text(footer, style = MaterialTheme.typography.bodySmall, color = rx.secondary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 9.dp))
    }
}

@Composable
fun RowDivider(inset: Dp = 16.dp) = HorizontalDivider(Modifier.padding(start = inset, end = 16.dp), thickness = 0.75.dp, color = rx.strokeSubtle)

@Composable
fun SettingRow(
    title: String, subtitle: String? = null, icon: @Composable (() -> Unit)? = null, value: String? = null, onClick: (() -> Unit)? = null,
    chevron: Boolean = onClick != null, danger: Boolean = false, source: MutableInteractionSource = remember { MutableInteractionSource() }, action: String? = null, trailing: @Composable (RowScope.() -> Unit)? = null,
) = RowBody(title, subtitle, icon, value, if (onClick != null) Modifier.clickable(source, LocalIndication.current, role = Role.Button, onClickLabel = action, onClick = onClick) else Modifier, chevron, danger, source, trailing)

@Composable
private fun RowBody(title: String, subtitle: String?, icon: @Composable (() -> Unit)?, value: String?, press: Modifier, chevron: Boolean, danger: Boolean, source: MutableInteractionSource, trailing: @Composable (RowScope.() -> Unit)?) = Row(
    Modifier.fillMaxWidth().spotted(title).then(press).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
) {
    if (icon != null) {
        Box(Modifier.springy(source, 0.9f)) { icon() }
        Spacer(Modifier.width(14.dp))
    }
    val stacked = value != null && (LocalDensity.current.fontScale > 1.2f || value.length > 18 ||
        roomWidth() < 360.dp)
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = if (danger) rx.danger else rx.content)
        if (subtitle != null) Text(subtitle, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        if (stacked && value != null) Text(value, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    if (!stacked && value != null) Text(value, Modifier.padding(start = 12.dp).widthIn(max = 150.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (trailing != null) trailing()
    if (chevron) Icon(Glyphs.ChevronRight, null, Modifier.leaning(source).padding(start = 6.dp).size(17.dp), tint = rx.tertiary)
}

/** A switch whose thumb leans the way it will go while it's held. [row] is what else presses it, such as the row it's in. */
@Composable
fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, row: MutableInteractionSource? = null) {
    val own = remember { MutableInteractionSource() }
    val touched by own.collectIsPressedAsState()
    val rowTouched by (row ?: own).collectIsPressedAsState()
    val at = animateFloatAsState(if (checked) 1f else 0f, moving(spring(0.74f, 640f)), label = "toggle")
    val held = animateFloatAsState(if (touched || rowTouched) 1f else 0f, moving(spring(0.8f, 900f)), label = "held")
    val feel = LocalFeel.current
    val off = rx.pressed
    val on = rx.accent
    val thumbOff = if (rx.isDark) rx.secondary else Color.White
    val thumbOn = rx.onAccent
    Canvas(modifier.toggleable(checked, own, null, role = Role.Switch) { feel(if (it) Feel.On else Feel.Off); onChange(it) }.minimumInteractiveComponentSize().size(50.dp, 30.dp)) {
        val k = at.value
        val tone = k.coerceIn(0f, 1f)
        drawRoundRect(lerp(off, on, tone), cornerRadius = CornerRadius(size.height / 2))
        val inset = 3.5.dp.toPx()
        val tall = size.height - inset * 2
        val wide = tall + 5.dp.toPx() * held.value
        val x = inset + (size.width - inset * 2 - wide) * k
        val left = if (layoutDirection == LayoutDirection.Rtl) size.width - x - wide else x
        drawRoundRect(lerp(thumbOff, thumbOn, tone), Offset(left, inset), Size(wide, tall), CornerRadius(tall / 2))
        // The mark writes itself in the thumb once it's most of the way there.
        val mark = ((k - 0.55f) / 0.45f).coerceIn(0f, 1f)
        if (mark > 0f) {
            val u = tall / 24f
            val o = Offset(left + (wide - tall) / 2, inset)
            val a = o + Offset(7.2f * u, 12.4f * u)
            val b = o + Offset(10.7f * u, 15.8f * u)
            val c = o + Offset(17f * u, 8.8f * u)
            val stroke = 2.4f * u
            drawLine(on, a, a + (b - a) * (mark / 0.35f).coerceAtMost(1f), stroke, StrokeCap.Round)
            if (mark > 0.35f) drawLine(on, b, b + (c - b) * ((mark - 0.35f) / 0.65f), stroke, StrokeCap.Round)
        }
    }
}

/** The whole row is the switch, for a finger and for a screen reader alike. */
@Composable
fun ToggleRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val feel = LocalFeel.current
    RowBody(
        title, subtitle, null, null, Modifier.toggleable(checked, source, LocalIndication.current, role = Role.Switch) { feel(if (it) Feel.On else Feel.Off); onChange(it) }, chevron = false, danger = false, source,
    ) { Box(Modifier.padding(start = 12.dp).clearAndSetSemantics {}) { Toggle(checked, onChange, row = source) } }
}

@Composable
fun <T> ChoiceRows(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) = options.forEachIndexed { i, (v, label) ->
    if (i > 0) RowDivider()
    val tap = LocalTap.current
    val source = remember { MutableInteractionSource() }
    RowBody(
        label, null, null, null, Modifier.selectable(v == selected, source, LocalIndication.current, role = Role.RadioButton) { if (v != selected) tap(false); onSelect(v) }, chevron = false, danger = false, source,
    ) { Tick(v == selected) }
}

/** A row that copies something, and says so where it was tapped. */
@Composable
fun CopyRow(title: String, subtitle: String? = null, onCopy: () -> Unit) {
    var times by remember { mutableIntStateOf(0) }
    var done by remember { mutableStateOf(false) }
    val tap = LocalTap.current
    LaunchedEffect(times) { if (times > 0) { done = true; kotlinx.coroutines.delay(1_500); done = false } }
    SettingRow(title, subtitle, chevron = false, action = "Copy", onClick = { tap(false); onCopy(); times++ }) {
        SwapIcon(if (done) Glyphs.Check else Glyphs.Copy, if (done) rx.success else rx.secondary, Modifier.padding(start = 12.dp).size(19.dp))
    }
}

/** Choices that are too many for a line. The row shows the current one, and a tap lists them all. */
@Composable
fun <T> MenuRow(title: String, options: List<Pair<T, String>>, selected: T, subtitle: String? = null, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingRow(title, subtitle, onClick = { open = true }, chevron = false) {
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Swap(options.firstOrNull { it.first == selected }?.second.orEmpty(), Modifier.padding(start = 12.dp), 0.94f) { Text(it, style = MaterialTheme.typography.bodyMedium, color = rx.secondary, maxLines = 1) }
                Icon(Glyphs.UpDown, null, Modifier.padding(start = 6.dp).size(14.dp), tint = rx.tertiary)
            }
            Menu(open, { open = false }) { options.forEach { (v, label) -> item(label, if (v == selected) Glyphs.Check else null) { onSelect(v) } } }
        }
    }
}

/** A few choices that fit on one line under their name. */
@Composable
fun <T> SegmentRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) = Column(Modifier.fillMaxWidth().spotted(title).padding(horizontal = 16.dp, vertical = 13.dp)) {
    Text(title, Modifier.padding(bottom = 10.dp), style = MaterialTheme.typography.bodyLarge)
    Segments(options, selected, onSelect)
}

@Composable
fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, show: (Float) -> String, live: Boolean = false, onChange: (Float) -> Unit) {
    var at by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.fillMaxWidth().spotted(title).padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(show(at), Modifier.clip(RoundedCornerShape(8.dp)).background(rx.control).padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium.copy(fontFamily = LocalMono.current), color = rx.secondary)
        }
        RexSlider(at, { v -> at = v; if (live) onChange(v) }, range, steps = steps, label = title, say = show, onDone = { onChange(at) })
    }
}

/** An icon on a tile of the app's own colors. It gets another tone only to say something, such as yellow for what needs a look. */
@Composable
fun IconTile(icon: ImageVector, size: Dp = 34.dp, tint: Color = rx.content, back: Color = rx.control) = Box(
    Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(back).border(0.75.dp, rx.sheen, RoundedCornerShape(size * 0.3f)), contentAlignment = Alignment.Center,
) { SwapIcon(icon, tint, Modifier.size(size * 0.54f)) }

/** The same tile. It had a gradient of its own once, which [from] and [to] still say. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun IconTile(icon: ImageVector, from: Long, to: Long, size: Dp = 34.dp) = IconTile(icon, size)

/** Fades a list out under what floats over its end. */
@Composable
fun Fade(height: Dp, modifier: Modifier = Modifier, down: Boolean = true, color: Color = rx.page) {
    val clear = color.copy(alpha = 0f)
    Box(modifier.fillMaxWidth().height(height).background(Brush.verticalGradient(if (down) listOf(clear, color.copy(alpha = 0.86f), color) else listOf(color, color.copy(alpha = 0.86f), clear))))
}

/**
 * A page whose title starts out large and folds into the bar once it's scrolled. A page that scrolls by itself, such as a
 * long list, passes [scroll] false and gives the bar its small title from the start, or [folded] to say when. [at] is where
 * it's scrolled to, for one that has to be there again on the way back. Text reads best up to the usual [width].
 */
@Composable
fun Page(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, scroll: Boolean = true, subtitle: String? = null, back: Boolean = true, folded: (() -> Boolean)? = null, at: ScrollState? = null, width: Dp = 720.dp, content: @Composable ColumnScope.() -> Unit) {
    val state = at ?: rememberScrollState()
    val edge = with(LocalDensity.current) { 44.dp.toPx() }
    val low = lowWindow()
    val small by remember(scroll, folded, low) { derivedStateOf { if (low) true else if (folded != null) folded() else !scroll || state.value > edge } }
    val k = animateFloatAsState(if (small) 1f else 0f, moving(spring(0.9f, 520f)), label = "title")
    Column(Modifier.fillMaxSize().background(rx.page).statusBarsPadding()) {
        Row(Modifier.align(Alignment.CenterHorizontally).widthIn(max = width).fillMaxWidth().height(60.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back) RoundButton(Glyphs.ChevronLeft, "Back", onBack, size = 44.dp)
            Text(
                title, Modifier.weight(1f).padding(start = if (back) 14.dp else 4.dp, end = 14.dp).graphicsLayer { alpha = k.value.coerceIn(0f, 1f); translationY = (1f - k.value) * 10.dp.toPx() }.then(if (small) Modifier else Modifier.clearAndSetSemantics {}),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            actions()
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            val inner = Modifier.fillMaxSize()
            Column(if (scroll) inner.verticalScroll(state) else inner, horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = width).padding(horizontal = 16.dp).padding(top = if (scroll) 6.dp else 0.dp)) {
                    if (scroll) PageTitle(title, subtitle)
                    content()
                    if (scroll) Spacer(Modifier.height(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp))
                }
            }
            // Fixed controls such as settings search must stay clear of the scroll fade.
            if (scroll && state.canScrollBackward) Fade(14.dp, down = false)
        }
    }
}

/** A phone on its side has no height to spare for large titles, so the bar has them from the start. */
@Composable
private fun lowWindow() = roomHeight() < 480.dp

/** The large title of a page, for pages that scroll by themselves and put it first in their list. */
@Composable
fun PageTitle(title: String, subtitle: String? = null) = Column(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = if (lowWindow() && subtitle == null) 6.dp else 18.dp)) {
    if (!lowWindow()) Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
    if (subtitle != null) Text(subtitle, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
}
