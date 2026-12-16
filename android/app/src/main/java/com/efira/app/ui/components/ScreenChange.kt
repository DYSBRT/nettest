package com.efira.app.ui.components

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset

/**
 * Android's own screen transition (AOSP activity_open_enter/exit): the new screen
 * starts a quarter width to the right and decelerates into place (450 ms, fast_out_extra_slow_in), fading in over
 * 83 ms after 50 ms; the old one moves the other way and fades. Back ([forward] false) is mirrored. For AnimatedContent
 * of page or sheet screens; a sheet's height follows the new screen over [SIZE_MS].
 */
fun screenChange(forward: Boolean): ContentTransform {
    val move = tween<IntOffset>(SCREEN_MOVE_MS, easing = ExtraSlowIn)
    val enter = slideInHorizontally(move) { width -> if (forward) width / 4 else -width / 4 } +
        fadeIn(tween(SCREEN_FADE_MS, delayMillis = SCREEN_FADE_DELAY_MS, easing = LinearEasing))
    val exit = slideOutHorizontally(move) { width -> if (forward) -width / 4 else width / 4 } +
        fadeOut(tween(SCREEN_FADE_MS, delayMillis = SCREEN_FADE_DELAY_MS, easing = LinearEasing))
    // Forward, the incoming screen is on top; back, the outgoing one stays on top while it fades.
    return ContentTransform(
        enter, exit,
        targetContentZIndex = if (forward) 1f else -1f,
        sizeTransform = SizeTransform(clip = true) { _, _ -> tween(SIZE_MS, easing = FastOutSlowInEasing) },
    )
}

/** fast_out_extra_slow_in: a fast start, then a long gentle finish. */
val ExtraSlowIn: Easing = run {
    val path = android.graphics.Path().apply {
        moveTo(0f, 0f)
        cubicTo(0.05f, 0f, 0.133333f, 0.06f, 0.166666f, 0.4f)
        cubicTo(0.208333f, 0.82f, 0.25f, 1f, 1f, 1f)
    }
    val curve = android.view.animation.PathInterpolator(path)
    Easing { curve.getInterpolation(it) }
}

private const val SCREEN_MOVE_MS = 450
private const val SCREEN_FADE_MS = 83
private const val SCREEN_FADE_DELAY_MS = 50
private const val SIZE_MS = 300
