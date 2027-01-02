package dev.rexile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import dev.rexile.core.HostHub
import dev.rexile.core.moveTab
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The destination is a slot, even when moving forward over several rows. */
internal fun moveTabTo(ids: List<String>, id: String, slot: Int): List<String> {
    val from = ids.indexOf(id)
    if (from < 0 || slot !in ids.indices || from == slot) return ids
    return ids.toMutableList().apply { add(slot, removeAt(from)) }
}

/** Signed share of the maximum scroll speed. Keep a still area even in a short window. */
internal fun edgeSpeed(y: Float, height: Float, margin: Float): Float {
    val edge = minOf(margin, height / 4f)
    if (edge <= 0f) return 0f
    return when {
        y < edge -> (y / edge - 1f).coerceAtLeast(-1f)
        y > height - edge -> ((y - height) / edge + 1f).coerceAtMost(1f)
        else -> 0f
    }
}

/** One local order for both drag and the accessible menu. A new host order replaces it, even mid-drag. */
internal class TabOrder(val original: List<String>) {
    var ids by mutableStateOf(original)
        private set
    var held by mutableStateOf<String?>(null)
        private set
    var pending by mutableStateOf(false)
        private set
    private var finger by mutableStateOf(Offset.Zero)
    private var grip = Offset.Zero

    private fun LazyGridState.origin(id: String): Offset? {
        val layout = layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.key == id } ?: return null
        return item.offset.toOffset() - Offset(0f, layout.viewportStartOffset.toFloat())
    }

    fun translation(grid: LazyGridState, id: String): Offset =
        if (held == id) grid.origin(id)?.let { finger - grip - it } ?: Offset.Zero else Offset.Zero

    fun move(id: String, slot: Int) {
        if (!pending) ids = moveTabTo(ids, id, slot)
    }

    fun commit(c: Controller, hub: HostHub, session: String, id: String) {
        val order = ids
        if (pending || order == original || id !in order) return
        val before = order.getOrNull(order.indexOf(id) + 1)
        pending = true
        c.attempt {
            try {
                // A desktop may have closed or moved a tab since the last frame.
                if (hub.state.value.views[session]?.tabs?.map { it.id } != original) return@attempt
                hub.moveTab(session, id, before)
                withTimeoutOrNull(4_000) { hub.state.first { it.views[session]?.tabs?.map { tab -> tab.id } != original } }
            } finally {
                // If the server refused or never published the move, release the optimistic order.
                if (hub.state.value.views[session]?.tabs?.map { it.id } == original) ids = original
                pending = false
            }
        }
    }

    @Composable
    fun gestures(grid: LazyGridState, enabled: Boolean, onDrop: (String) -> Unit): Modifier {
        if (!enabled || original.size < 2) return Modifier
        val feel by rememberUpdatedState(LocalFeel.current)
        val drop by rememberUpdatedState(onDrop)
        val density = LocalDensity.current
        val margin = with(density) { 72.dp.toPx() }
        val maxSpeed = with(density) { 820.dp.toPx() }
        val inset = with(density) { 12.dp.toPx() }

        fun over(point: Offset, padding: Float): Int? {
            val layout = grid.layoutInfo
            val at = point + Offset(0f, layout.viewportStartOffset.toFloat())
            return layout.visibleItemsInfo.firstOrNull {
                Rect(it.offset.toOffset(), it.size.toSize()).deflate(padding).contains(at)
            }?.index
        }

        fun retarget() {
            val id = held ?: return
            val layout = grid.layoutInfo
            val height = layout.viewportSize.height.toFloat()
            val limit = minOf(layout.beforeContentPadding + inset + 1f, height / 2)
            val point = finger.copy(y = finger.y.coerceIn(limit, height - limit))
            // Two pointer events may arrive before the grid measures the new order. A slot stays put.
            val slot = over(point, inset) ?: return
            if (slot in ids.indices && ids[slot] != id) {
                // Keep the viewport still when moving the leading card.
                grid.requestScrollToItem(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
                move(id, slot)
                feel(Feel.Tick)
            }
        }

        // Scroll while the thumb stays at an edge. Pointer events stop when the finger rests.
        LaunchedEffect(this, held, density) {
            if (held == null) return@LaunchedEffect
            var previous = withFrameNanos { it }
            while (held != null) {
                val time = withFrameNanos { it }
                val dt = ((time - previous) / 1_000_000_000f).coerceAtMost(0.05f)
                previous = time
                val speed = edgeSpeed(finger.y, grid.layoutInfo.viewportSize.height.toFloat(), margin)
                if (speed != 0f && grid.scrollBy(speed * maxSpeed * dt) != 0f) retarget()
            }
        }
        return Modifier.pointerInput(this, grid) {
            detectDragGesturesAfterLongPress(
                onDragStart = { at ->
                    if (!pending) over(at, 0f)?.let { index ->
                        val id = ids.getOrNull(index) ?: return@let
                        val origin = grid.origin(id) ?: return@let
                        finger = at
                        grip = at - origin
                        held = id
                        feel(Feel.Lift)
                    }
                },
                onDragEnd = {
                    held?.let { id ->
                        held = null
                        feel(Feel.Drop)
                        drop(id)
                    }
                },
                onDragCancel = {
                    if (held != null) ids = original
                    held = null
                },
            ) { change, _ ->
                if (held != null) {
                    change.consume()
                    finger = change.position
                    retarget()
                }
            }
        }
    }
}

private const val CLOSE_FRACTION = 0.36f

/** A quick flick still has to cover some ground. Pulling back below the mark disarms the close. */
internal fun shouldCloseTab(distance: Float, upwardVelocity: Float, height: Float): Boolean =
    height > 0f && distance >= height * 0.14f &&
        distance + upwardVelocity.coerceAtLeast(0f) * 0.10f >= height * CLOSE_FRACTION

/** Read the gesture on the stationary frame. The picture underneath it can then follow the finger exactly. */
@Composable
internal fun PullAway(free: () -> Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val feel by rememberUpdatedState(LocalFeel.current)
    val close by rememberUpdatedState(onClose)
    val available by rememberUpdatedState(free)
    val motion by rememberUpdatedState(animated())
    var height by remember { mutableFloatStateOf(1f) }
    var distance by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf(false) }
    val armed by remember { derivedStateOf { distance >= height * CLOSE_FRACTION } }
    val up by remember { derivedStateOf { distance > 1f } }

    Box(Modifier.onSizeChanged { height = it.height.coerceAtLeast(1).toFloat() }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (settling || !available()) return@awaitEachGesture
            val speed = VelocityTracker()
            speed.addPosition(down.uptimeMillis, down.position)
            var past = 0f
            val start = awaitTouchSlopOrCancellation(down.id) { change, over ->
                if (-over.y > abs(over.x) && change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                    past = -over.y
                    change.consume()
                }
            } ?: return@awaitEachGesture
            speed.addPosition(start.uptimeMillis, start.position)
            distance = past
            val whole = verticalDrag(start.id) { change ->
                speed.addPosition(change.uptimeMillis, change.position)
                val was = armed
                distance = (distance + change.previousPosition.y - change.position.y).coerceAtLeast(0f)
                if (was != armed) feel(Feel.Tick)
                change.consume()
            }
            // Include the release time. A finger resting after a flick has no velocity left.
            currentEvent.changes.firstOrNull { it.id == start.id }?.let { speed.addPosition(it.uptimeMillis, it.position) }
            val v = speed.calculateVelocity().y
            val dismiss = whole && available() && shouldCloseTab(distance, -v, height)
            settling = true
            scope.launch {
                try {
                    if (dismiss) {
                        feel(Feel.Drop)
                        close()
                        if (motion) {
                            animate(distance, height * 1.25f, -v.coerceAtMost(0f), spring(1f, 340f)) { x, _ -> distance = x }
                            // Usually removed by the host during the exit. A rejected close must stay reachable.
                            delay(1_200)
                        }
                    }
                    if (motion) animate(distance, 0f, animationSpec = spring(0.78f, 460f)) { x, _ -> distance = x.coerceAtLeast(0f) }
                } finally {
                    distance = 0f
                    settling = false
                }
            }
        }
    }) {
        if (up) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp).graphicsLayer {
            val k = (distance / (height * CLOSE_FRACTION)).coerceIn(0f, 1f)
            alpha = k
            scaleX = 0.5f + 0.5f * k
            scaleY = scaleX
        }) {
            val back by animateColorAsState(if (armed) rx.danger else rx.dangerSoft, moving(tween(120)), label = "away")
            Box(Modifier.size(44.dp).clip(CircleShape).background(back), contentAlignment = Alignment.Center) {
                Icon(Glyphs.Close, null, Modifier.size(20.dp), tint = if (armed) rx.onDanger else rx.danger)
            }
        }
        Box(Modifier.graphicsLayer {
            translationY = -distance
            val k = (distance / height).coerceIn(0f, 1f)
            scaleX = 1f - 0.08f * k
            scaleY = scaleX
            alpha = 1f - 0.7f * k * k
        }) { content() }
    }
}
