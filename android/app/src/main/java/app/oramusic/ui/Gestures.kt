package app.oramusic.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Reine Entscheidungen beim Loslassen (Unit-Tests). [fling] = ab dieser Geschwindigkeit zählt der Schwung. */
object Swipes {
    private const val PART = 0.3f

    /** Weit genug oder mit Schwung gezogen? Schwung zurück bricht immer ab. */
    fun passed(offset: Float, velocity: Float, size: Float, fling: Float): Boolean {
        val push = velocity * sign(offset)
        return offset != 0f && size > 0f && push > -fling && (abs(offset) > size * PART || push > fling)
    }

    /** Player nach dem Loslassen: offen (true) oder wieder klein. [velocity] nach unten positiv. */
    fun opens(progress: Float, velocity: Float, fling: Float): Boolean = when {
        velocity > fling -> false
        velocity < -fling -> true
        else -> progress > 0.5f
    }
}

/** Wert, der dem Finger sofort folgt und sich nach dem Loslassen animieren lässt. */
@Stable
class DragValue(initial: Float, private val scope: CoroutineScope) {
    var value by mutableFloatStateOf(initial)
    private var job: Job? = null

    fun follow(to: Float) { job?.cancel(); value = to }
    fun run(block: suspend () -> Unit) { job?.cancel(); job = scope.launch { block() } }
    suspend fun glide(to: Float, velocity: Float = 0f) =
        animate(value, to, velocity, spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = VISIBLE)) { v, _ -> value = v }

    private companion object { const val VISIBLE = 0.001f }
}

@Composable
private fun flingSpeed(): Float = with(LocalDensity.current) { 500.dp.toPx() }

/** Seitlich wischen wechselt den Titel: nach links weiter, nach rechts zurück. Die Tasten dafür gibt es weiterhin. */
@Composable
fun Modifier.swipeToSkip(enabled: Boolean, onNext: () -> Unit, onPrevious: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val drag = remember { DragValue(0f, scope) }
    val fling = flingSpeed()
    var width by remember { mutableFloatStateOf(0f) }
    // Die Geste liegt ausserhalb der Verschiebung, sonst wanderte ihr Nullpunkt mit
    return onSizeChanged { width = it.width.toFloat() }
        .draggable(rememberDraggableState { drag.follow(drag.value + it) }, Orientation.Horizontal, enabled = enabled, onDragStopped = { velocity ->
            drag.run {
                if (Swipes.passed(drag.value, velocity, width, fling)) {
                    val side = sign(drag.value)
                    drag.glide(side * width, velocity)
                    if (side < 0) onNext() else onPrevious()
                    drag.value = -side * width / 2
                }
                drag.glide(0f)
            }
        })
        .graphicsLayer {
            translationX = drag.value
            alpha = 1f - 0.8f * (abs(drag.value) / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
        }
}

/**
 * Zeile mit Wischgeste. [toEnd] = nach rechts (Zeile federt zurück), sonst nach links (Zeile verschwindet).
 * Dieselbe Aktion muss auch als Knopf oder Menüpunkt erreichbar sein.
 */
@Composable
fun SwipeRow(icon: ImageVector, toEnd: Boolean, enabled: Boolean, onSwipe: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val drag = remember { DragValue(0f, scope) }
    val fling = flingSpeed()
    val haptic = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    val back = if (toEnd) colors.primaryContainer else colors.errorContainer
    var width by remember { mutableFloatStateOf(0f) }
    val shown by remember { derivedStateOf { drag.value != 0f } }
    Box(
        modifier.onSizeChanged { width = it.width.toFloat() }.draggable(
            rememberDraggableState { d -> drag.follow((drag.value + d).let { if (toEnd) it.coerceIn(0f, width) else it.coerceIn(-width, 0f) }) },
            Orientation.Horizontal, enabled = enabled,
            onDragStopped = { velocity ->
                drag.run {
                    if (Swipes.passed(drag.value, velocity, width, fling)) {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        if (!toEnd) drag.glide(-width, velocity)
                        onSwipe()
                        if (!toEnd) drag.value = 0f
                    }
                    drag.glide(0f)
                }
            },
        ).drawBehind {
            val x = drag.value
            if (x != 0f) drawRect(back, Offset(if (x > 0) 0f else size.width + x, 0f), Size(abs(x), size.height))
        },
    ) {
        if (shown) Icon(
            icon, null,
            Modifier.align(if (toEnd) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 24.dp).size(24.dp)
                .graphicsLayer { alpha = ((abs(drag.value) - 48.dp.toPx()) / 24.dp.toPx()).coerceIn(0f, 1f) },
            tint = if (toEnd) colors.onPrimaryContainer else colors.onErrorContainer,
        )
        Box(Modifier.graphicsLayer { translationX = drag.value }) { content() }
    }
}

/** Grosser Player, der aus dem Mini-Player aufgeht: 0 = zu, 1 = offen. Folgt dem Finger in beide Richtungen. */
@Stable
class PlayerSheet(open: MutableState<Boolean>, scope: CoroutineScope, private val fling: Float) : NestedScrollConnection {
    var open by open
        private set
    private val drag = DragValue(if (open.value) 1f else 0f, scope)
    val progress: Float get() = drag.value
    val visible by derivedStateOf { this.open || drag.value > 0f }

    /** Oberkante des Mini-Players: von hier steigt der Player auf. */
    var travel = 0f

    fun show(on: Boolean) = settle(on, 0f)

    fun drag(dy: Float) = drag.follow((progress - dy / travel.coerceAtLeast(1f)).coerceIn(0f, 1f))

    fun release(velocity: Float) = settle(Swipes.opens(progress, velocity, fling), velocity)

    private fun settle(on: Boolean, velocity: Float) {
        open = on
        drag.run {
            drag.glide(if (on) 1f else 0f, -velocity / travel.coerceAtLeast(1f))
            drag.value = if (on) 1f else 0f
        }
    }

    // Der Text im Player scrollt selbst; erst was er oben nicht mehr braucht, zieht den Player herunter
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y >= 0 || progress >= 1f) return Offset.Zero
        drag(available.y)
        return Offset(0f, available.y)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y <= 0) return Offset.Zero
        drag(available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (progress >= 1f) return Velocity.Zero
        release(available.y)
        return available
    }
}

@Composable
fun rememberPlayerSheet(): PlayerSheet {
    val open = rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val fling = flingSpeed()
    return remember { PlayerSheet(open, scope, fling) }
}
