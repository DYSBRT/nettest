package com.efira.app.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import kotlin.math.floor

/**
 * Pull to refresh with the brand tilde on Material's indicator. The pull draws the tilde along its brush, complete at
 * the threshold and slightly larger beyond; while refreshing it is wiped and redrawn left to right in cycles.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TildeRefreshIndicator(state: PullToRefreshState, refreshing: Boolean, modifier: Modifier = Modifier, containerColor: Color, color: Color) {
    val tilde = remember { PathParser().parsePathString(EfiraLogo.TILDE).toPath() }
    val measure = remember { PathMeasure().apply { setPath(PathParser().parsePathString(EfiraLogo.BRUSH).toPath(), false) } }
    val cycled = remember { Path() }
    val written = remember { Path() }
    val layerPaint = remember { Paint() }
    val inPaint = remember { Paint().apply { blendMode = BlendMode.SrcIn } }
    // Refresh cycles: each wipes the tilde and draws the next; x.0 is the complete tilde, as at the threshold.
    val phase = remember { Animatable(0f) }
    LaunchedEffect(refreshing) {
        if (!refreshing) return@LaunchedEffect
        phase.snapTo(0f)
        while (true) phase.animateTo(phase.value + 1f, tween(CYCLE_MS, easing = LinearEasing))
    }
    // 1: drawn by the pull, 0: by the cycles. Driven only by [refreshing], so every pull starts from an empty tilde; a
    // refresh ending mid-cycle crossfades into the pull's drawing instead of jumping.
    val byPull by animateFloatAsState(if (refreshing) 0f else 1f, tween(SWITCH_MS), label = "tilde-refresh")

    /** Draws the tilde outline masked by [ink] (a stretch of the brush line with flat ends), faded by [alpha]. */
    fun DrawScope.drawTilde(ink: Path, grow: Float, alpha: Float) {
        val s = TILDE_WIDTH.toPx() / BRUSH_SPAN * grow
        val origin = Offset(center.x - MID * s, center.y - MID * s)
        // Drawn like the launch animation, keeping its 8 → 14 → 8 width and round ends.
        drawIntoCanvas { it.saveLayer(Rect(origin, Offset(origin.x + 2 * MID * s, origin.y + 2 * MID * s)), layerPaint) }
        withTransform({
            translate(origin.x, origin.y)
            scale(s, s, Offset.Zero)
        }) {
            drawPath(ink, Color.White, style = Stroke(width = TIP_WIDTH, cap = StrokeCap.Butt))
            drawIntoCanvas { it.saveLayer(Rect(0f, 0f, 2 * MID, 2 * MID), inPaint) }
            drawPath(tilde, color.copy(alpha = color.alpha * alpha))
            drawIntoCanvas { it.restore() }
        }
        drawIntoCanvas { it.restore() }
    }

    PullToRefreshDefaults.IndicatorBox(state, refreshing, modifier, containerColor = containerColor) {
        Canvas(Modifier.fillMaxSize()) {
            val pulled = state.distanceFraction
            val pull = byPull
            if (pull < 1f) {
                // The old tilde is wiped toward the right end while the next is drawn from the left, overlapping so the
                // indicator is never empty. The wipe accelerates and the draw starts fast: at the handover each covers
                // about a third of the line.
                val at = phase.value - floor(phase.value)
                val wiped = FastOutLinearInEasing.transform((at / STROKE_SHARE).coerceIn(0f, 1f))
                val writing = LinearOutSlowInEasing.transform(((at - (1f - STROKE_SHARE)) / STROKE_SHARE).coerceIn(0f, 1f))
                cycled.reset()
                if (wiped < 1f) measure.getSegment(measure.length * wiped, measure.length, cycled, true)
                if (writing > 0f) measure.getSegment(0f, measure.length * writing, cycled, true)
                if (!cycled.isEmpty) drawTilde(cycled, 1f, 1f - pull)
            }
            if (pull > 0f && pulled > 0.001f) {
                written.reset()
                measure.getSegment(0f, measure.length * pulled.coerceAtMost(1f), written, true)
                drawTilde(written, 1f + OVERPULL_GROW * (pulled - 1f).coerceIn(0f, 1f), pull)
            }
        }
    }
}

/** One wipe plus one draw. */
private const val CYCLE_MS = 1400

/** Share of a cycle taken by the wipe and by the draw each; they overlap by 2 × share − 1. */
private const val STROKE_SHARE = 0.6f

/** Crossfade between the cycle and pull drawing. */
private const val SWITCH_MS = 180

/** Tilde width on the 40 dp indicator. */
private val TILDE_WIDTH = 24.dp

/** The tilde's ink from end to end in its 0..100 units (x 11 → 89). */
private const val BRUSH_SPAN = 78f

/** The middle of the tilde's 100-unit tile. */
private const val MID = 50f

/** Wider than the brush's widest (14 units), as in the launch animation. */
private const val TIP_WIDTH = 17f

/** Extra scale when pulled a full threshold beyond the threshold. */
private const val OVERPULL_GROW = 0.12f
