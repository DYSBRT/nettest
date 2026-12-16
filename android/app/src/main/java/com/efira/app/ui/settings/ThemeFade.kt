package com.efira.app.ui.settings

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Cross-fades a theme change: a PixelCopy of the window (glass and the map's TextureView included) is laid over the
 * app while the new theme applies underneath, then fades out. Without a copy the theme just changes.
 *
 * The new theme may apply later than the pick: while the app forces light or dark, Android reports it as the phone's
 * too ([com.efira.app.core.Settings.applyNightMode]), so the system theme is known only once Android reverts that. The
 * shot is therefore laid over when the screen actually turns, and dropped if it never does (same mode as before).
 */
@Stable
class ThemeFade(private val scope: CoroutineScope) {
    /** The screen when a theme was picked, and whether it was dark. */
    internal class Shot(val image: ImageBitmap, val dark: Boolean)

    /** Set while waiting for the screen to turn and while fading over it. */
    internal var shot by mutableStateOf<Shot?>(null)
        private set
    /** True once the shot is over the screen: it has turned (or an earlier shot was still fading). */
    internal var begun by mutableStateOf(false)
        private set
    /** Whether the screen is dark now (set by [ThemeFadeLayer]). */
    internal var dark by mutableStateOf(false)
    internal val alpha = Animatable(0f)
    private var fading: Job? = null

    /** True while the old screen still dominates what is visible. */
    val oldSeen: Boolean get() = shot?.let { (begun || it.dark != dark) && alpha.value >= 0.5f } == true

    /** Captures the screen, then [apply]s the new theme; the old screen fades out over it. */
    fun change(window: Window?, apply: () -> Unit) {
        val view = window?.decorView
        if (view == null || view.width <= 0 || view.height <= 0) {
            apply()
            return
        }
        val bitmap = runCatching { Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888) }.getOrNull()
        if (bitmap == null) {
            apply()
            return
        }
        runCatching {
            PixelCopy.request(window, bitmap, { result ->
                if (result != PixelCopy.SUCCESS) {
                    apply()
                    return@request
                }
                fading?.cancel()
                // Undispatched, so the shot is up in this frame, before the theme changes under it.
                fading = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    alpha.snapTo(1f)
                    // Replaces an earlier shot still fading at once, or the screen would jump.
                    shot = Shot(bitmap.asImageBitmap(), dark)
                    apply()
                    if (!begun) begun = withTimeoutOrNull(TURN_WAIT_MS) { snapshotFlow { shot?.dark != dark }.first { it } } == true
                    if (begun) {
                        // One frame for the new theme to draw under the shot (the map restyles meanwhile).
                        withFrameNanos {}
                        alpha.animateTo(0f, tween(FADE_MS, easing = FastOutSlowInEasing))
                    }
                    begun = false
                    shot = null
                }
            }, Handler(Looper.getMainLooper()))
        }.onFailure { apply() }
    }

    private companion object {
        const val FADE_MS = 380
        /** Android restores the phone's light or dark within a few frames; past this the screen won't turn. */
        const val TURN_WAIT_MS = 700L
    }
}

/** The app's [ThemeFade]; null outside the app root (previews), where the theme changes at once. */
val LocalThemeFade = staticCompositionLocalOf<ThemeFade?> { null }

/**
 * Draws the shot over everything at the window's origin while it fades. [dark]: the theme being composed, so the shot
 * is up in the very frame the screen turns.
 */
@Composable
fun ThemeFadeLayer(fade: ThemeFade, dark: Boolean) {
    SideEffect { fade.dark = dark }
    val shot = fade.shot ?: return
    if (!fade.begun && shot.dark == dark) return
    val origin = remember { arrayOf(Offset.Zero) }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin[0] = it.positionInWindow() }
            .drawBehind { drawImage(shot.image, topLeft = -origin[0], alpha = fade.alpha.value) },
    )
}
