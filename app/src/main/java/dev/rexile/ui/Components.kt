package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.R
import dev.rexile.core.KeySpec
import dev.rexile.core.Program

internal val LocalMotion = androidx.compose.runtime.compositionLocalOf { true }

@Composable
internal fun motionEnabled(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(android.os.PowerManager::class.java) }
    var enabled by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleStartEffect(context) {
        fun update() {
            enabled = !power.isPowerSaveMode &&
                android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, intent: android.content.Intent) = update()
        }
        context.registerReceiver(receiver, android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        update()
        onStopOrDispose { context.unregisterReceiver(receiver) }
    }
    return enabled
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
        if (dot) {
            Box(
                Modifier.align(Alignment.TopStart).offset(x = tileWidth - size * 0.24f).size(size * 0.34f).clip(CircleShape)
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

/** Rexile's dinosaur. It bobs where it greets someone, and loses its color when there's no connection. */
@Composable
fun Mascot(size: Dp, modifier: Modifier = Modifier, lively: Boolean = false, asleep: Boolean = false) {
    val bob = if (lively && animated()) {
        rememberInfiniteTransition(label = "mascot").animateFloat(-1f, 1f, infiniteRepeatable(tween(1_900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "bob")
    } else null
    Image(
        painterResource(R.drawable.mascot), null,
        modifier.size(size).graphicsLayer {
            val b = bob?.value ?: 0f
            translationY = b * 5.dp.toPx()
            rotationZ = b * 1.8f
            alpha = if (asleep) 0.55f else 1f
        },
        colorFilter = if (asleep) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null,
    )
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

/** A key as it looks on a keyboard, for showing shortcuts. */
@Composable
fun Keycaps(keys: List<String>, modifier: Modifier = Modifier) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
    keys.forEachIndexed { i, spec ->
        if (i > 0) Spacer(Modifier.width(3.dp))
        KeySpec.label(spec).forEach {
            Text(
                it, color = rx.secondary, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(rx.control).border(0.5.dp, rx.strokeSubtle, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

/** Gives way a little under a finger, and springs back. */
@Composable
fun Modifier.springy(source: MutableInteractionSource, to: Float = 0.93f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val s = animateFloatAsState(if (pressed) to else 1f, spring(0.55f, Spring.StiffnessMedium), label = "press")
    return graphicsLayer {
        scaleX = s.value
        scaleY = s.value
    }
}

/** What floats above content: a hairline that catches the light, and a soft shadow under it. */
@Composable
fun Floating(modifier: Modifier = Modifier, shape: Shape = CircleShape, color: Color = rx.raised, elevation: Dp = 6.dp, content: @Composable () -> Unit) =
    Surface(modifier, shape, color, contentColor = rx.content, shadowElevation = elevation, border = BorderStroke(0.75.dp, if (rx.isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.055f)), content = content)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RoundButton(
    icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 46.dp,
    container: Color = rx.raised, tint: Color = rx.content, elevation: Dp = 0.dp, onLongClick: (() -> Unit)? = null, badge: Boolean = false,
) {
    val source = remember { MutableInteractionSource() }
    Box(modifier) {
        Floating(Modifier.springy(source), color = container, elevation = elevation) {
            Box(
                Modifier.size(size).combinedClickable(source, androidx.compose.foundation.LocalIndication.current, role = Role.Button, onLongClick = onLongClick, onClick = onClick).semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size(size * 0.46f), tint = tint) }
        }
        if (badge) Box(Modifier.align(Alignment.TopEnd).padding(size * 0.1f).size(10.dp).clip(CircleShape).background(container).padding(1.5.dp).clip(CircleShape).background(rx.accent))
    }
}

/** A plain icon that can be tapped, for toolbars that already have a background. */
@Composable
fun IconTap(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = rx.secondary, size: Dp = 20.dp, reach: Dp = 44.dp, enabled: Boolean = true) = Box(
    modifier.size(reach).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center,
) { Icon(icon, null, Modifier.size(size).alpha(if (enabled) 1f else 0.35f), tint = tint) }

/** A wide button. The main one of a screen is solid ink on paper, and the rest stay quiet. */
@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, main: Boolean = true, enabled: Boolean = true, danger: Boolean = false, height: Dp = 52.dp) {
    val source = remember { MutableInteractionSource() }
    val back = when {
        danger -> rx.dangerSoft
        main -> rx.content
        else -> rx.control
    }
    val ink = when {
        danger -> rx.danger
        main -> rx.page
        else -> rx.content
    }
    Row(
        modifier.springy(source, 0.97f).heightIn(min = height).clip(CircleShape).background(back.copy(alpha = if (enabled) back.alpha else 0.4f))
            .clickable(source, null, enabled, role = Role.Button, onClick = onClick).padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 9.dp).size(19.dp), tint = ink)
        Text(text, color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** A choice that can be on or off, in a row of them. */
@Composable
fun Chip(text: String, on: Boolean, onClick: () -> Unit, icon: ImageVector? = null) {
    val back by animateColorAsState(if (on) rx.content else rx.control, label = "chip")
    val ink by animateColorAsState(if (on) rx.page else rx.content, label = "chip ink")
    Row(
        Modifier.clip(CircleShape).background(back).clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 13.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 6.dp).size(15.dp), tint = ink)
        Text(text, color = ink, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1)
    }
}

/** One of a few, side by side, with the choice sliding between them. */
@Composable
fun <T> Segments(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(rx.strokeSubtle).padding(3.dp),
) {
    options.forEach { (v, label) ->
        val on = v == selected
        val back by animateColorAsState(if (on) (if (rx.isDark) rx.pressed else Color.White) else Color.Transparent, label = "segment")
        Box(
            Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(back).clickable(role = Role.RadioButton) { onSelect(v) }.padding(vertical = 8.dp), contentAlignment = Alignment.Center,
        ) { Text(label, color = if (on) rx.content else rx.secondary, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp), maxLines = 1) }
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
        DropdownMenuItem(
            {
                Column(Modifier.padding(vertical = if (note != null) 6.dp else 0.dp)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = if (enabled) ink else rx.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            // [stay] is for items that open a second page of the same menu.
            { if (!stay) close(); onClick() }, enabled = enabled,
            leadingIcon = leading ?: icon?.let { { Icon(it, null, Modifier.size(18.dp), tint = if (!enabled) rx.tertiary else if (danger) rx.danger else rx.secondary) } },
            trailingIcon = if (more) { { Icon(Glyphs.ChevronRight, null, Modifier.size(16.dp), tint = rx.tertiary) } } else keys?.let { { Keycaps(it) } },
        )
    }

    @Composable
    fun line() = HorizontalDivider(Modifier.padding(vertical = 5.dp), thickness = 0.75.dp, color = rx.strokeSubtle)
}

@Composable
fun Menu(open: Boolean, onClose: () -> Unit, offset: DpOffset = DpOffset(0.dp, 6.dp), content: @Composable MenuScope.() -> Unit) = DropdownMenu(
    open, onClose, Modifier.widthIn(min = 210.dp, max = 320.dp), offset, shape = RoundedCornerShape(18.dp), containerColor = rx.raised, shadowElevation = 14.dp, tonalElevation = 0.dp,
    border = BorderStroke(0.75.dp, rx.strokeSubtle),
) { MenuScope(onClose).content() }

// ---- Settings rows ----

/** A rounded card that holds rows, with hairlines between them. */
@Composable
fun Group(title: String? = null, footer: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        if (title != null) Text(title, style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp), color = rx.secondary, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.card), content = content)
        if (footer != null) Text(footer, style = MaterialTheme.typography.bodySmall, color = rx.tertiary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 9.dp))
    }
}

@Composable
fun RowDivider(inset: Dp = 16.dp) = HorizontalDivider(Modifier.padding(start = inset, end = 16.dp), thickness = 0.75.dp, color = rx.strokeSubtle)

@Composable
fun SettingRow(
    title: String, subtitle: String? = null, icon: @Composable (() -> Unit)? = null, value: String? = null, onClick: (() -> Unit)? = null,
    chevron: Boolean = onClick != null, danger: Boolean = false, trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            icon()
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (danger) rx.danger else rx.content)
            if (subtitle != null) Text(subtitle, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        }
        if (value != null) Text(value, Modifier.padding(start = 12.dp).widthIn(max = 170.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) trailing()
        if (chevron) Icon(Glyphs.ChevronRight, null, Modifier.padding(start = 6.dp).size(17.dp), tint = rx.tertiary)
    }
}

@Composable
fun Toggle(checked: Boolean, onChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier) = Switch(
    checked, onChange, modifier,
    colors = SwitchDefaults.colors(
        checkedThumbColor = Color.White, checkedTrackColor = rx.accent, checkedBorderColor = Color.Transparent,
        uncheckedThumbColor = if (rx.isDark) rx.secondary else Color.White, uncheckedTrackColor = rx.pressed, uncheckedBorderColor = Color.Transparent,
    ),
)

@Composable
fun ToggleRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) =
    SettingRow(title, subtitle, onClick = { onChange(!checked) }, chevron = false) { Toggle(checked, onChange, Modifier.padding(start = 12.dp)) }

@Composable
fun <T> ChoiceRows(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) = options.forEachIndexed { i, (v, label) ->
    if (i > 0) RowDivider()
    SettingRow(label, onClick = { onSelect(v) }, chevron = false) {
        if (v == selected) Icon(Glyphs.Check, "Selected", Modifier.size(19.dp), tint = rx.accent)
    }
}

/** Choices that are too many for a line. The row shows the current one, and a tap lists them all. */
@Composable
fun <T> MenuRow(title: String, options: List<Pair<T, String>>, selected: T, subtitle: String? = null, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingRow(title, subtitle, onClick = { open = true }, chevron = false) {
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(options.firstOrNull { it.first == selected }?.second.orEmpty(), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary, maxLines = 1)
                Icon(Glyphs.UpDown, null, Modifier.padding(start = 6.dp).size(14.dp), tint = rx.tertiary)
            }
            Menu(open, { open = false }) { options.forEach { (v, label) -> item(label, if (v == selected) Glyphs.Check else null) { onSelect(v) } } }
        }
    }
}

/** A few choices that fit on one line under their name. */
@Composable
fun <T> SegmentRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
    Text(title, Modifier.padding(bottom = 9.dp), style = MaterialTheme.typography.bodyLarge)
    Segments(options, selected, onSelect)
}

@Composable
fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, show: (Float) -> String, onChange: (Float) -> Unit) {
    var live by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(show(live), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace), color = rx.secondary)
        }
        Slider(
            live, { live = it }, valueRange = range, steps = steps, onValueChangeFinished = { onChange(live) },
            colors = SliderDefaults.colors(thumbColor = rx.accent, activeTrackColor = rx.accent, inactiveTrackColor = rx.pressed, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
        )
    }
}

@Composable
fun IconTile(icon: ImageVector, from: Long, to: Long, size: Dp = 29.dp) = Box(
    Modifier.size(size).clip(RoundedCornerShape(size * 0.27f)).background(Brush.verticalGradient(listOf(Color(from), Color(to))))
        .border(0.75.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.3f), Color.White.copy(alpha = 0.05f))), RoundedCornerShape(size * 0.27f)),
    contentAlignment = Alignment.Center,
) { Icon(icon, null, Modifier.size(size * 0.58f), tint = Color.White) }

/** Fades a list out under what floats over its end. */
@Composable
fun Fade(height: Dp, modifier: Modifier = Modifier, down: Boolean = true, color: Color = rx.page) {
    val clear = color.copy(alpha = 0f)
    Box(modifier.fillMaxWidth().height(height).background(Brush.verticalGradient(if (down) listOf(clear, color.copy(alpha = 0.86f), color) else listOf(color, color.copy(alpha = 0.86f), clear))))
}

/** A page with a title bar that scrolls as one. */
@Composable
fun Page(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(rx.page).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Glyphs.ChevronLeft, "Back", onBack, size = 44.dp)
            Text(title, Modifier.weight(1f).padding(horizontal = 14.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            val inner = Modifier.fillMaxSize()
            Column(if (scroll) inner.verticalScroll(rememberScrollState()) else inner, horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 720.dp).padding(horizontal = 16.dp).padding(top = 14.dp)) {
                    content()
                    if (scroll) Spacer(Modifier.height(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp))
                }
            }
            Fade(14.dp, down = false)
        }
    }
}
