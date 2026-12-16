package com.efira.app.ui.modem

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * State of a pop-up that expands from its bar into a full page, like the speed test's. [fold] is 0 when fully open and
 * 1 when collapsed into the bar; the page's top travels down to [barRect]'s top. Follows a finger, then springs to the
 * end it was thrown to, or the nearer one.
 */
@Stable
internal class PopupFold(bar: Boolean = false, full: Boolean = false) {
    var bar by mutableStateOf(bar)
    var full by mutableStateOf(full)
    var fold by mutableFloatStateOf(if (full) 0f else 1f)
    var barRect by mutableStateOf(Rect.Zero)
    private var folding: Job? = null

    /** The page covers the modem pages, so the floating bar hides. */
    val covering: Boolean get() = full || fold < 0.9f

    /** The page is at least partly out of its bar. */
    val opening: Boolean get() = full || fold < 1f

    /** How far the page's top travels, px; [fallback] until the bar is laid out. */
    fun travel(fallback: Float): Float = if (barRect.height > 0f) barRect.top.coerceAtLeast(1f) else fallback

    private fun foldTo(scope: CoroutineScope, target: Float, velocity: Float) {
        folding?.cancel()
        folding = scope.launch {
            // A tiny threshold, as a default spring stops about 1 % short; clamped so a hard throw can't overshoot.
            animate(fold, target, velocity, spring(dampingRatio = 1f, stiffness = 320f, visibilityThreshold = THRESHOLD)) { value, _ ->
                fold = value.coerceIn(0f, 1f)
            }
            fold = target
        }
    }

    fun expand(scope: CoroutineScope, velocity: Float = 0f) {
        bar = true
        full = true
        foldTo(scope, 0f, velocity)
    }

    fun collapse(scope: CoroutineScope, velocity: Float = 0f) {
        bar = true
        full = false
        foldTo(scope, 1f, velocity)
    }

    fun drag(deltaPx: Float, travel: Float) {
        folding?.cancel()
        fold = (fold + deltaPx / travel).coerceIn(0f, 1f)
    }

    /** Switches state after a quarter of the travel or a throw. */
    fun release(scope: CoroutineScope, velocityPx: Float, travel: Float) {
        val velocity = velocityPx / travel
        val open = when {
            velocityPx < -THROW -> true
            velocityPx > THROW -> false
            full -> fold < 0.25f
            else -> fold < 0.75f
        }
        if (open) expand(scope, velocity) else collapse(scope, velocity)
    }

    fun close() {
        folding?.cancel()
        fold = 1f
        bar = false
        full = false
    }

    companion object {
        private const val THRESHOLD = 0.0002f

        /** Fling speed that decides the direction, px/s. */
        private const val THROW = 900f

        val Saver: Saver<PopupFold, List<Boolean>> = Saver(save = { listOf(it.bar, it.full) }, restore = { PopupFold(it[0], it[1]) })
    }
}
