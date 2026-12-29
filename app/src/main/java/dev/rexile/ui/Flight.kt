package dev.rexile.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.rexile.core.Program

/**
 * Carries a program's tile between its row in the list and the header of its terminal, so that it's plain that the two
 * are the same thing. Only the tile flies, over both screens. Compose's own shared elements measure everything under
 * them twice, and that includes the terminal.
 */
@Stable
internal class Flight {
    private class Trip(val program: Program, val others: List<Program>, val keys: Set<String>, val from: Offset, val wide: Int, val to: LayoutCoordinates)

    // Only read when a flight starts, so placing a row costs one write to a map.
    private val places = HashMap<String, LayoutCoordinates>()
    private var trip by mutableStateOf<Trip?>(null)
    private val at = Animatable(0f)

    fun place(key: String, c: LayoutCoordinates) { places[key] = c }
    fun forget(key: String, c: LayoutCoordinates?) { if (places[key] === c) places -= key }

    /** Whether the tile there is in the air right now. */
    fun away(key: String) = trip?.keys?.contains(key) == true

    private fun seen(key: String) = places[key]?.takeIf { it.isAttached && !it.boundsInRoot().isEmpty }

    suspend fun go(from: String, to: String, program: Program, others: List<Program>) {
        // An agent that waits has a card over the list too, and that's the likelier one to have been touched.
        val here = seen(card(from)) ?: seen(from) ?: return
        val start = here.positionInRoot()
        val wide = here.size.width
        // The next screen takes a frame or two to be laid out. A row that's scrolled out of sight never is.
        var end: LayoutCoordinates? = null
        repeat(4) {
            if (end == null) {
                withFrameNanos { }
                end = seen(card(to)) ?: seen(to)
            }
        }
        try {
            at.snapTo(0f)
            trip = Trip(program, others, setOf(from, to, card(from), card(to)), start, wide, end ?: return)
            at.animateTo(1f, spring(0.84f, 340f))
        } finally {
            trip = null
        }
    }

    @Composable
    fun Tile() {
        val t = trip ?: return
        ProgramTile(
            t.program, 30.dp, t.others,
            modifier = Modifier.clearAndSetSemantics {}.graphicsLayer {
                // The place to land moves too, with the screen that it's on.
                val end = if (t.to.isAttached) t.to.positionInRoot() else t.from
                val k = at.value
                translationX = t.from.x + (end.x - t.from.x) * k
                translationY = t.from.y + (end.y - t.from.y) * k
                val lift = 1f + 0.16f * (4f * k * (1f - k)).coerceIn(0f, 1f)
                // The two ends don't have it in the same size.
                val to = if (t.to.isAttached) t.to.size.width else t.wide
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = lift * (t.wide + (to - t.wide) * k) / size.width
                scaleY = scaleX
            },
        )
    }

    companion object {
        const val HEADER = "header"
        fun row(blockId: String) = "row:$blockId"

        /** The place of the same program on its card, by the one in its [row]. */
        private fun card(row: String) = "card:" + row.removePrefix("row:")
    }
}

internal val LocalFlight = staticCompositionLocalOf<Flight?> { null }

/** Marks where a flying tile leaves from or lands. */
@Composable
internal fun Modifier.landing(key: String?): Modifier {
    val f = LocalFlight.current
    if (f == null || key == null) return this
    val here = remember(key) { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(f, key) { onDispose { f.forget(key, here[0]) } }
    return onPlaced { here[0] = it; f.place(key, it) }.drawWithContent { if (!f.away(key)) drawContent() }
}
