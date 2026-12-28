package dev.rexile.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.rexile.data.PinchPref
import dev.rexile.data.Settings
import kotlinx.coroutines.delay

private enum class Tip(val title: String, val text: String) {
    Stick("Arrow keys under a thumb", "Drag this key in the bar. Hold it to one side to repeat."),
    Up("Two keys in one", "Slide up on a key for the one in its corner."),
    Pinch("Pinch to change the text size", "Try it on the terminal."),
}

/**
 * What can't be seen by looking, told once, in the first terminal and next to what it's about. One at a time, and
 * [pinched] shows that the last one is learned.
 */
@Composable
internal fun Tips(c: Controller, settings: Settings, ready: Boolean, pinched: Boolean, modifier: Modifier) {
    val tip = Tip.entries.getOrNull(settings.tipsRead)?.takeIf { it != Tip.Pinch || settings.pinch == PinchPref.TextSize }
    var shown by remember { mutableStateOf(false) }
    if (tip == null && !shown) return
    LaunchedEffect(ready) { if (ready) delay(1_600); shown = ready }
    fun read(to: Int) = c.graph.store.updateSettings { it.copy(tipsRead = to) }
    LaunchedEffect(pinched) { if (pinched && tip == Tip.Pinch) read(Tip.entries.size) }
    val moving = animated()
    // The last one stays readable while it leaves.
    var last by remember { mutableStateOf(tip) }
    if (tip != null) last = tip
    AnimatedVisibility(
        shown && tip != null, modifier.padding(12.dp),
        enter = if (moving) slideInVertically(spring(0.75f, 300f)) { it / 2 } + fadeIn(tween(180)) else fadeIn(), exit = if (moving) slideOutVertically(tween(180)) { it / 3 } + fadeOut(tween(140)) else fadeOut(),
    ) {
        Floating(Modifier.widthIn(max = 440.dp).fillMaxWidth(), MaterialTheme.shapes.large, elevation = 12.dp) {
            AnimatedContent(last, transitionSpec = { fadeIn(tween(200, 80)) togetherWith fadeOut(tween(80)) }, label = "tip") { t ->
                if (t != null) Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(when (t) { Tip.Stick -> Glyphs.Pad; Tip.Up -> Glyphs.ArrowUp; Tip.Pinch -> Glyphs.Type }, null, Modifier.size(22.dp), tint = rx.accent)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                        Text(t.title, style = MaterialTheme.typography.titleSmall)
                        Text(t.text, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
                    }
                    TextButton({ read(t.ordinal + 1) }, Modifier.heightIn(min = 48.dp)) { Text(if (t == Tip.entries.last()) "Got it" else "Next", color = rx.content, style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }
}
