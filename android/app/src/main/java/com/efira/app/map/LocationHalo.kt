package com.efira.app.map

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp

/**
 * The location dot's pulsing halo (1 s: grows from 14 to 28 dp, fading out from 40 % by three quarters of the
 * cycle), drawn over the map rather than as a map layer: any layer change makes MapLibre redraw the whole map (and the
 * glass over it) many times per frame. The dot stays on the map; the halo leaves out its 8.5 dp so the dot shows on
 * top. Positioned with the camera of the map's last drawn frame ([LaggedCamera]); runs at [HALO_FRAME_MS] only while a
 * dot is on screen and the map is in front.
 */
@Composable
fun LocationHalo(engine: MapEngine, modifier: Modifier = Modifier) {
    val shown = engine.markersVersion.intValue.let { engine.haloShown }
    if (!shown) return
    Spacer(modifier.fillMaxSize().graphicsLayer().then(HaloElement(engine)))
}

private data class HaloElement(val engine: MapEngine) : ModifierNodeElement<HaloNode>() {
    override fun create() = HaloNode(engine)

    override fun update(node: HaloNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "locationHalo"
    }
}

/**
 * Draws the halo and drives its clock. Each step is a frame callback that invalidates this drawing within the same
 * frame; a coroutine (frame wait, delay, state write) cost the main thread an extra empty frame per step plus a
 * snapshot round. Whether the dot is in view is asked of MapLibre every [OFFSCREEN_CHECK_MS], not every step; a dot
 * that left the view meanwhile is just drawn off screen.
 */
private class HaloNode(private val engine: MapEngine) : Modifier.Node(), DrawModifierNode {
    private val camera = LaggedCamera()
    private val hole = Path()
    private val choreographer = Choreographer.getInstance()
    private val handler = Handler(Looper.getMainLooper())
    private var seen = false
    private var lookedAt = 0L

    /** Redraws when the map moves, so the halo follows its dot. */
    private val moved: () -> Unit = { if (isAttached) invalidateDraw() }

    private val step = Choreographer.FrameCallback { look() }
    private val check = Runnable { look() }

    /** If a dot is on screen, steps the halo every [HALO_FRAME_MS]; otherwise checks again later. */
    private fun look() {
        if (!isAttached) return
        val now = SystemClock.uptimeMillis()
        if (!seen || now - lookedAt >= OFFSCREEN_CHECK_MS) {
            seen = engine.haloPlaces().any(engine::onScreen)
            lookedAt = now
        }
        if (seen) {
            invalidateDraw()
            choreographer.postFrameCallbackDelayed(step, HALO_FRAME_MS)
        } else {
            // Off screen: draw nothing, request no frames, and check now and then whether a dot came into view.
            handler.postDelayed(check, OFFSCREEN_CHECK_MS)
        }
    }

    override fun onAttach() {
        engine.addFrameListener(moved)
        choreographer.postFrameCallback(step)
    }

    override fun onDetach() {
        choreographer.removeFrameCallback(step)
        handler.removeCallbacks(check)
        engine.removeFrameListener(moved)
    }

    override fun ContentDrawScope.draw() {
        val view = camera.next(engine.cameraSnapshot()) ?: return
        val t = ((System.nanoTime() / 1_000_000L) % 1000L) / 1000f
        val eased = PING_EASE.transform((t / 0.75f).coerceAtMost(1f))
        val radius = HALO_RADIUS.dp.toPx() * (1f + eased)
        val color = MyPlaceColor.copy(alpha = 0.4f * (1f - eased))
        val dot = (MY_PLACE_RADIUS + MY_PLACE_RIM).dp.toPx()
        for (place in engine.haloPlaces()) {
            val at = view.toScreen(place[0], place[1])
            if (at.x < -radius || at.y < -radius || at.x > size.width + radius || at.y > size.height + radius) continue
            hole.rewind()
            hole.addOval(Rect(at, dot))
            clipPath(hole, ClipOp.Difference) {
                drawCircle(color, radius, at)
            }
        }
    }
}

/**
 * The previous frame's camera: the map renders on its own thread, so what is on screen was made for the camera one
 * frame earlier.
 */
private class LaggedCamera {
    private var previous: CameraSnapshot? = null

    fun next(current: CameraSnapshot?): CameraSnapshot? {
        val out = previous ?: current
        previous = current
        return out
    }
}

// Own dot colour and size.
/** The phone's location colour (dot, halo, button while following): the dark theme's accent, on light maps too. */
internal val MyPlaceColor = Color(0xFF5197C6)
/** Dot radius and its white ring, dp. */
internal const val MY_PLACE_RADIUS = 6f
internal const val MY_PLACE_RIM = 2.5f
/** Initial halo radius, dp; it grows to twice this. */
private const val HALO_RADIUS = 14f
private val PING_EASE = CubicBezierEasing(0f, 0f, 0.2f, 1f)
/** Halo frame interval; the first frame after it gives about 30 fps at both 60 and 120 Hz. */
private const val HALO_FRAME_MS = 26L
private const val OFFSCREEN_CHECK_MS = 250L
