package dev.rexile.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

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
        label, null, null, null, Modifier.selectable(v == selected, source, LocalIndication.current, role = Role.RadioButton) { if (v != selected) tap(); onSelect(v) }, chevron = false, danger = false, source,
    ) { Tick(v == selected) }
}

/** Whether something was done a moment ago, and what to call when it is. */
@Composable
internal fun rememberDone(): Pair<Boolean, () -> Unit> {
    var times by remember { mutableIntStateOf(0) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(times) { if (times > 0) { done = true; delay(1_500); done = false } }
    return done to { times++ }
}

/** A row that copies something, and says so where it was tapped. */
@Composable
fun CopyRow(title: String, subtitle: String? = null, onCopy: () -> Unit) {
    val (done, say) = rememberDone()
    val tap = LocalTap.current
    SettingRow(title, subtitle, chevron = false, action = "Copy", onClick = { tap(); onCopy(); say() }) {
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
