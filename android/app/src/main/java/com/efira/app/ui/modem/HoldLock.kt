package com.efira.app.ui.modem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.ui.components.pressable
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * The shackle overshoots into the body and back while the lock tips with it. Animates on every change of [held], not
 * only on taps, and starts at rest when first composed.
 */
@Composable
internal fun HoldLockButton(held: Boolean, onClick: () -> Unit, size: Dp = 40.dp) {
    val colors = appColors
    val motion = remember { HoldLockMotion(held) }
    LaunchedEffect(held) { motion.turn(held) }
    Box(
        // When filled, the button and its touch target shrink by the inset.
        Modifier.size(size).padding(if (held) FILL_INSET else 0.dp).pressable(onClick, shape = CircleShape, pressedScale = 0.9f)
            .drawBehind { if (motion.fill.value > 0f) drawCircle(colors.primary, (size / 2 - FILL_INSET).toPx(), alpha = motion.fill.value) },
        contentAlignment = Alignment.Center,
    ) {
        val glyph = remember { HoldLockGlyph() }
        Canvas(Modifier.size(20.dp), stringResource(if (held) R.string.modem_live else R.string.modem_hold)) {
            glyph.draw(this, motion.shut.value, motion.tilt.value, lerp(colors.foreground, colors.onPrimary, motion.fill.value))
        }
    }
}

/**
 * Lock motion. The shackle tips as it shuts and opens; a thin glyph like this one tips further than a heavy one
 * (5.7° shutting and 3.5° opening would hardly show) and swings slightly past upright.
 */
@Stable
private class HoldLockMotion(private var held: Boolean) {
    /** Shackle: 0 open, 1 shut; overshoots both on the way. */
    val shut = Animatable(if (held) 1f else 0f)

    /** Lock tilt, degrees clockwise. */
    val tilt = Animatable(0f)

    /** Button fill, which also drives the icon's colour over it. */
    val fill = Animatable(if (held) 1f else 0f)

    suspend fun turn(to: Boolean) {
        if (to == held) return
        held = to
        val end = if (to) 1f else 0f
        coroutineScope {
            // Starts with velocity, not from rest: home in 0.11 s, ~30 % past by 0.2 s, back by 0.4 s.
            launch { shut.animateTo(end, spring(SHUT_DAMPING, SHUT_STIFFNESS), initialVelocity = (end - shut.value) * SHUT_PUSH) }
            launch {
                tilt.animateTo(if (to) SHUT_TILT else -OPEN_TILT, tween(TILT_MS, easing = TILT_EASING))
                tilt.animateTo(0f, spring(TILT_BACK_DAMPING, TILT_BACK_STIFFNESS))
            }
            launch { fill.animateTo(end, tween(FILL_MS, easing = LinearOutSlowInEasing)) }
        }
    }
}

/**
 * The lock glyph in the icons' 24 units: `ic_lock`'s body and shackle (Hugeicons SquareLock02, MIT), drawn separately.
 * Open, the shackle sits out of the body with its right end short of it, the two parted evenly around the middle.
 */
private class HoldLockGlyph {
    private val body = PathParser().parsePathString(BODY).toPath()
    private val shackle = Path()
    private val line = Stroke(1.5f)
    private val round = Stroke(1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)

    fun draw(scope: DrawScope, shut: Float, tilt: Float, color: Color) = with(scope) {
        val open = 1f - shut
        val lift = SHACKLE_LIFT * open
        // The legs end at the body's top edge: pushed in too far, they get shorter instead of reaching inside.
        val arch = SHACKLE_ARCH - lift
        val tip = (BODY_TOP - SHACKLE_GAP * open).coerceIn(arch, BODY_TOP)
        shackle.rewind()
        shackle.moveTo(7.5f, BODY_TOP)
        shackle.lineTo(7.5f, arch)
        shackle.cubicTo(7.5f, arch - 2.48528f, 9.51472f, arch - 4.5f, 12f, arch - 4.5f)
        shackle.cubicTo(14.4853f, arch - 4.5f, 16.5f, arch - 2.48528f, 16.5f, arch)
        shackle.lineTo(16.5f, tip)
        withTransform({
            scale(size.width / 24f, size.height / 24f, Offset.Zero)
            rotate(tilt, PIVOT)
            translate(0f, lift * BODY_SHARE)
        }) {
            drawPath(body, color, style = line)
            drawPath(shackle, color, style = round)
            drawLine(color, Offset(12f, 14.5f), Offset(12f, 16.5f), 1.5f, StrokeCap.Round)
        }
    }
}

private const val BODY =
    "M4.2678 18.8447C4.49268 20.515 5.87612 21.8235 7.55965 21.9009C8.97627 21.966 10.4153 22 12 22C13.5847 22 15.0237 21.966 " +
        "16.4403 21.9009C18.1239 21.8235 19.5073 20.515 19.7322 18.8447C19.8789 17.7547 20 16.6376 20 15.5C20 14.3624 19.8789 " +
        "13.2453 19.7322 12.1553C19.5073 10.485 18.1239 9.17649 16.4403 9.09909C15.0237 9.03397 13.5847 9 12 9C10.4153 9 8.97627 " +
        "9.03397 7.55965 9.09909C5.87612 9.17649 4.49268 10.485 4.2678 12.1553C4.12104 13.2453 3.99999 14.3624 3.99999 15.5C3.99999 " +
        "16.6376 4.12104 17.7547 4.2678 18.8447Z"

/** The body's top edge, and the y where the shut shackle's arch begins. */
private const val BODY_TOP = 9f
private const val SHACKLE_ARCH = 6.5f

/** How far the open shackle sits out of the body (0.11 of its width), and its right end's gap. */
private const val SHACKLE_LIFT = 1.95f
private const val SHACKLE_GAP = 3.95f

/** The body's share of that offset (it moves down); the shackle moves up by the rest. */
private const val BODY_SHARE = 0.42f

/** Tilt pivot: slightly above the middle. */
private val PIVOT = Offset(12f, 10.7f)

private val FILL_INSET = 2.dp
private const val FILL_MS = 160

private const val SHUT_DAMPING = 0.454f
private const val SHUT_STIFFNESS = 146f

/** Shackle initial velocity, in full travels per second. */
private const val SHUT_PUSH = 10.1f

private const val SHUT_TILT = 10f
private const val OPEN_TILT = 6f
private const val TILT_MS = 158
private val TILT_EASING = CubicBezierEasing(0f, 0f, 0.58f, 1f)
private const val TILT_BACK_DAMPING = 0.6f
private const val TILT_BACK_STIFFNESS = 161f
