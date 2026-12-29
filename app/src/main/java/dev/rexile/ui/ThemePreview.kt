package dev.rexile.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.rexile.term.TermTheme
import dev.rexile.term.contrast
import kotlinx.coroutines.launch

/** Keep the reference still while the other terminal pages through the filtered collection. */
@Composable
internal fun ThemePreviewSheet(
    comparison: ThemeComparison, chosen: String, board: Board,
    following: Boolean, activeMode: Boolean, onClose: () -> Unit, onPin: (TermTheme) -> Unit, onUse: (TermTheme) -> Unit,
) {
    val reference = comparison.reference
    val list = comparison.pages
    val pager = rememberPagerState(comparison.start) { list.size }
    val scope = rememberCoroutineScope()
    val feel = LocalFeel.current
    val motion = animated()
    fun turn(index: Int) {
        feel(Feel.Tick)
        scope.launch { if (motion) pager.animateScrollToPage(index) else pager.scrollToPage(index) }
    }

    val index = pager.currentPage.coerceIn(list.indices)
    val theme = list[index]
    val mode = if (theme.isDark) "dark" else "light"
    val selected = theme.name == chosen && !following
    val short = roomHeight() < 540.dp
    val compact = LocalDensity.current.fontScale > 1.2f || roomWidth() < 380.dp
    RexSheet(onClose, if (reference != null) "Compare themes" else "Theme preview", scroll = false) {
        val hide = LocalSheet.current
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wide = maxWidth >= 510.dp
                val tall = if (short) 112.dp else if (wide || reference != null) 166.dp else 184.dp
                val sample = @Composable { modifier: Modifier ->
                    if (reference != null) ThemeSample(reference, board, if (reference.name == chosen) "Current" else "Pinned", modifier, tall)
                }
                val previews = @Composable { modifier: Modifier ->
                    HorizontalPager(pager, modifier, pageSpacing = 12.dp, verticalAlignment = Alignment.Top, key = { list[it].name }) { page ->
                        val candidate = list[page]
                        val label = if (candidate.name == chosen) "Current" else "Preview"
                        ThemeSample(candidate, board, label, Modifier.fillMaxWidth(), tall)
                    }
                }
                if (wide && reference != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        sample(Modifier.weight(1f))
                        previews(Modifier.weight(1f))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        sample(Modifier.fillMaxWidth())
                        previews(Modifier.fillMaxWidth())
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${index + 1} of ${list.size}", Modifier.weight(1f).clearAndSetSemantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = "${theme.name}, ${index + 1} of ${list.size}"
                    },
                    style = MaterialTheme.typography.bodySmall, color = rx.secondary,
                )
                BigButton(if (compact) "Pin" else "Pin to compare", {
                    feel(Feel.Lift)
                    hide { onPin(theme) }
                }, icon = Glyphs.Pin, main = false, height = 44.dp, enabled = !pager.isScrollInProgress)
            }
            val note = listOfNotNull(
                if (!activeMode) "You’ll see this theme in $mode mode." else null,
                if (following) "Choosing a theme turns off Match Rex." else null,
            ).joinToString(" ")
            if (note.isNotEmpty()) Text(note, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (list.size > 1) IconTap(Glyphs.ChevronLeft, "Previous theme", { turn(index - 1) }, enabled = index > 0, reach = 48.dp)
            val action = if (selected) "Selected" else if (compact) "Use theme" else "Use for $mode mode"
            BigButton(action, { hide { onUse(theme) } }, Modifier.weight(1f), enabled = !selected && !pager.isScrollInProgress)
            if (list.size > 1) IconTap(Glyphs.ChevronRight, "Next theme", { turn(index + 1) }, enabled = index < list.lastIndex, reach = 48.dp)
        }
    }
}

@Composable
private fun ThemeSample(theme: TermTheme, board: Board, label: String, modifier: Modifier, tall: Dp) {
    val ratio = remember(theme) { "%.1f".format(contrast(theme.foreground, theme.background)) }
    Column(modifier) {
        val shape = RoundedCornerShape(18.dp)
        Canvas(
            Modifier.fillMaxWidth().height(tall).clip(shape).background(Color(theme.background)).border(0.75.dp, rx.stroke, shape),
        ) {
            val palette = if (tall >= 150.dp) 22.dp.toPx() else 0f
            val (at, text, line) = place(size.width, size.height - palette, board, density)
            board.draw(this, theme, largeRuns, at, text, line)
            if (palette > 0f) {
                board.palette(this, theme, at.x, size.height - 29.dp.toPx())
                board.palette(this, theme, at.x, size.height - 20.dp.toPx(), bright = true)
            }
        }
        Text(theme.name, Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("$label · Text contrast $ratio:1", Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
    }
}
