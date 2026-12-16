package com.efira.app.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import com.efira.app.core.GlassMaterialMode
import com.efira.app.ui.theme.LocalGlassMaterial
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.modifier.modifierLocalConsumer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.efira.app.ui.components.LocalRowPress
import com.efira.app.ui.theme.appColors
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * On/off switch. The row around it toggles on a tap; with [onToggle] (the row's own toggle) the knob can also be
 * dragged: pressed it widens, it follows the finger, and letting go snaps it to the nearer end or the flung one,
 * calling [onToggle] when that end is the other value. Taps stay with the row.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun AppSwitch(checked: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier, onToggle: (() -> Unit)? = null) {
    val colors = appColors
    val trackOn = colors.primary
    val trackOff = if (colors.isDark) colors.input.copy(alpha = colors.input.alpha * 0.8f) else colors.input
    val knobOn = if (colors.isDark) colors.onPrimary else colors.background
    val knobOff = if (colors.isDark) colors.foreground else colors.background

    // 0 off … 1 on; while a finger drags it, [dragged] instead.
    val place = remember { Animatable(if (checked) 1f else 0f) }
    val press = remember { Animatable(0f) }
    // Knob colour by the side it is on; the dark theme's goes from light to dark, so it never stops halfway, grey.
    val shade = remember { Animatable(if (checked) 1f else 0f) }
    var dragged by remember { mutableStateOf<Float?>(null) }
    // The end a drag was let go at, until [checked] follows it (or [HOLD_MS] passes: the change was refused).
    var held by remember { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val toggle by rememberUpdatedState(onToggle)
    val now by rememberUpdatedState(checked)
    // The press source of the row around ([LocalRowPress]): a drag holds its tint, which the drag cancels for the row.
    val row = remember { arrayOfNulls<MutableInteractionSource>(1) }

    LaunchedEffect(checked) { held = null }
    LaunchedEffect(checked, held) {
        if (dragged == null) place.animateTo(if (held ?: checked) 1f else 0f, KNOB_SPRING)
    }
    LaunchedEffect(Unit) {
        snapshotFlow { (dragged ?: place.value) >= 0.5f }.collectLatest { shade.animateTo(if (it) 1f else 0f, SHADE_TWEEN) }
    }
    LaunchedEffect(held) {
        if (held != null) {
            delay(HOLD_MS)
            held = null
        }
    }

    Box(
        modifier
            .modifierLocalConsumer { row[0] = LocalRowPress.current }
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .size(width = TRACK_W, height = TRACK_H)
            .then(
                if (!enabled || onToggle == null) Modifier
                // Near the screen's edge, where a sideways swipe is the system's back gesture.
                else Modifier.systemGestureExclusion().pointerInput(Unit) {
                    val travel = (TRACK_W - PAD * 2 - KNOB_PRESSED).toPx()
                    val fling = FLING.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        scope.launch { press.animateTo(1f, PRESS_SPRING) }
                        val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                        var moved = Offset.Zero
                        var at: Float? = null
                        var letGo = false
                        var holding: PressInteraction.Press? = null
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    val from = at ?: break
                                    change.consume()
                                    velocity.addPosition(change.uptimeMillis, change.position)
                                    val speed = velocity.calculateVelocity().x
                                    val on = if (abs(speed) > fling) speed > 0f else from >= 0.5f
                                    letGo = true
                                    held = on
                                    if (on != now) toggle?.invoke()
                                    scope.launch {
                                        place.snapTo(from)
                                        dragged = null
                                        val to = if (on) 1f else 0f
                                        place.animateTo(to, KNOB_SPRING, carried(speed / travel, to - from))
                                    }
                                    break
                                }
                                // A scrolling parent took the finger first.
                                if (at == null && change.isConsumed) break
                                velocity.addPosition(change.uptimeMillis, change.position)
                                val before: Float
                                val dx: Float
                                if (at == null) {
                                    val slop = viewConfiguration.touchSlop
                                    moved += change.positionChange()
                                    if (abs(moved.x) <= slop || abs(moved.x) <= abs(moved.y)) {
                                        if (abs(moved.y) > slop) break else continue
                                    }
                                    before = place.value.coerceIn(0f, 1f)
                                    holding = PressInteraction.Press(down.position).also { row[0]?.tryEmit(it) }
                                    // Only the part past the slop moves the knob, so it doesn't jump when the drag starts.
                                    dx = moved.x - slop * sign(moved.x)
                                } else {
                                    before = at
                                    dx = change.positionChange().x
                                }
                                change.consume()
                                val next = (before + dx / travel).coerceIn(0f, 1f)
                                if ((before < 0.5f) != (next < 0.5f)) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                at = next
                                dragged = next
                            }
                        } finally {
                            // Cancelled mid-drag: back to the value.
                            if (at != null && !letGo) scope.launch {
                                place.snapTo(dragged ?: place.value)
                                dragged = null
                                place.animateTo(if (now) 1f else 0f, KNOB_SPRING)
                            }
                            scope.launch { press.animateTo(0f, PRESS_SPRING) }
                            holding?.let { row[0]?.tryEmit(PressInteraction.Release(it)) }
                        }
                    }
                },
            )
            .drawBehind {
                val p = (dragged ?: place.value)
                val fill = p.coerceIn(0f, 1f)
                val pad = PAD.toPx()
                val w = KNOB.toPx() + (KNOB_PRESSED - KNOB).toPx() * press.value
                val h = KNOB.toPx()
                val x = pad + (size.width - pad * 2 - w) * p
                drawRoundRect(lerp(trackOff, trackOn, fill), cornerRadius = CornerRadius(size.height / 2))
                drawRoundRect(lerp(knobOff, knobOn, shade.value), Offset(x, pad), Size(w, h), CornerRadius(h / 2))
            },
    )
}

private val TRACK_W = 38.dp
private val TRACK_H = 22.dp
private val PAD = 3.dp
private val KNOB = 16.dp

/** Knob width while pressed, widened towards the middle. */
private val KNOB_PRESSED = 21.dp

/** Subtle bouncy spring for a snappy, elastic toggle feel. */
private const val KNOB_STIFFNESS = 420f
private val KNOB_SPRING = spring<Float>(dampingRatio = 0.72f, stiffness = KNOB_STIFFNESS)
private val PRESS_SPRING = spring<Float>(dampingRatio = 1f, stiffness = 500f)
private val SHADE_TWEEN = tween<Float>(200)

/** Release speed above which the knob goes where it was flung, per second. */
private val FLING = 150.dp

/**
 * The release speed (travels per second) the knob keeps on its way over [left] of the track: only towards the end, and
 * at most ω·distance, above which a critically damped spring overshoots it.
 */
private fun carried(speed: Float, left: Float): Float {
    if (speed * left <= 0f) return 0f
    val most = sqrt(KNOB_STIFFNESS) * abs(left)
    return speed.coerceIn(-most, most)
}

/** How long a dragged knob waits at its end for the value to follow before going back, ms. */
private const val HOLD_MS = 700L
