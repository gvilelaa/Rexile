package dev.rexile.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import dev.rexile.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rexile.core.Program

/** A program's tile. Extra tiles peek out behind it when the tab has more panes. */
@Composable
fun ProgramTile(p: Program, size: Dp = 30.dp, stacked: List<Program> = emptyList(), dot: Boolean = false, modifier: Modifier = Modifier) {
    Box(modifier.size(size)) {
        stacked.take(2).reversed().forEachIndexed { i, q ->
            val depth = minOf(2, stacked.size) - i
            Box(
                Modifier.size(size).offset(y = (-3 * depth).dp).padding(horizontal = (2.5f * depth).dp)
                    .clip(RoundedCornerShape(size * 0.28f)).background(Brush.linearGradient(listOf(Color(q.from), Color(q.to)))).alpha(0.7f),
            )
        }
        Box(
            Modifier.size(size).clip(RoundedCornerShape(size * 0.28f))
                .background(Brush.linearGradient(listOf(Color(p.from), Color(p.to))))
                .border(0.5.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(size * 0.28f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                p.glyph.ifEmpty { "▪" }, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1,
                fontSize = (size.value * if (p.glyph.length > 1) 0.4f else 0.54f).sp, lineHeight = (size.value * 0.6f).sp,
            )
        }
        if (dot) {
            Box(
                Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp).size(size * 0.36f).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(1.5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

/** Rexile's dinosaur. It bobs where it greets someone, and loses its color when there's no connection. */
@Composable
fun Mascot(size: Dp, modifier: Modifier = Modifier, lively: Boolean = false, asleep: Boolean = false) {
    val bob = if (lively) {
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

/** Three dots that breathe while a program works. */
@Composable
fun WorkingDots(color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val t = rememberInfiniteTransition(label = "working")
    Row(Modifier.semantics { contentDescription = "Working" }, horizontalArrangement = Arrangement.spacedBy(2.5.dp)) {
        repeat(3) { i ->
            val a by t.animateFloat(
                0.25f, 1f,
                infiniteRepeatable(tween(560, delayMillis = i * 150, easing = LinearEasing), RepeatMode.Reverse), label = "dot$i",
            )
            Box(Modifier.size(4.dp).alpha(a).clip(CircleShape).background(color))
        }
    }
}

@Composable
fun Pill(text: String, color: Color = MaterialTheme.colorScheme.onSurface, container: Color = MaterialTheme.colorScheme.surfaceContainerHighest) {
    Text(
        text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier.clip(CircleShape).background(container).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
fun RoundButton(
    icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 46.dp,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh, tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Surface(
        onClick = onClick, modifier = modifier.size(size).semantics { contentDescription = label }, shape = CircleShape, color = container,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant), shadowElevation = 1.dp,
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(size * 0.46f), tint = tint) }
    }
}

/** A rounded card that holds rows, with hairlines between them. */
@Composable
fun Group(title: String? = null, footer: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(bottom = 22.dp)) {
        if (title != null) Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerLow), content = content)
        if (footer != null) Text(footer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    }
}

@Composable
fun RowDivider(inset: Dp = 16.dp) = HorizontalDivider(Modifier.padding(start = inset), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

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
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (value != null) Text(value, Modifier.padding(start = 12.dp).widthIn(max = 170.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) trailing()
        if (chevron) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.padding(start = 4.dp).size(20.dp), tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable
fun ToggleRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) =
    SettingRow(title, subtitle, onClick = { onChange(!checked) }, chevron = false) { Switch(checked, onChange, Modifier.padding(start = 12.dp)) }

@Composable
fun <T> ChoiceRows(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) = options.forEachIndexed { i, (v, label) ->
    if (i > 0) RowDivider()
    SettingRow(label, onClick = { onSelect(v) }, chevron = false) {
        if (v == selected) Icon(Icons.Rounded.Check, "Selected", tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, show: (Float) -> String, onChange: (Float) -> Unit) {
    var live by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(show(live), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(live, { live = it }, valueRange = range, steps = steps, onValueChangeFinished = { onChange(live) })
    }
}

@Composable
fun IconTile(icon: ImageVector, from: Long, to: Long) = Box(
    Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(Brush.linearGradient(listOf(Color(from), Color(to)))), contentAlignment = Alignment.Center,
) { Icon(icon, null, Modifier.size(17.dp), tint = Color.White) }

/** A page with a title bar that scrolls as one. */
@Composable
fun Page(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
            Text(title, Modifier.weight(1f).padding(horizontal = 14.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
        val inner = Modifier.fillMaxWidth().weight(1f)
        Column(
            (if (scroll) inner.verticalScroll(rememberScrollState()) else inner).padding(horizontal = 16.dp).padding(top = 10.dp).widthIn(max = 720.dp).align(Alignment.CenterHorizontally),
        ) {
            content()
            if (scroll) Spacer(Modifier.height(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp))
        }
    }
}
