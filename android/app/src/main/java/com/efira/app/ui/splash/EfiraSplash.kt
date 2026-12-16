package com.efira.app.ui.splash

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Build
import android.provider.Settings as SystemSettings
import android.util.Log
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efira.app.BuildConfig
import com.efira.app.R
import com.efira.app.ui.theme.NunitoSans
import kotlin.math.min
import kotlin.math.roundToInt

/** Exit progress of the launch animation, 0 → 1 (eased), which [pageScale] follows. */
@Stable
class SplashMotion {
    var exit by mutableFloatStateOf(0f)
        internal set

    /** Scale of the app under the animation: PAGE_SCALE while covered, 1 once the exit is done. */
    val pageScale: Float get() = PAGE_SCALE - (PAGE_SCALE - 1f) * exit
}

/**
 * The launch animation, drawn over the app from its first frame; the app underneath follows [motion]. Android's own
 * launch screen shows only the background, so the tilde is never seen whole before it is drawn.
 *
 * Without [animated] the tilde stands still and only the exit plays. Nothing moves until [running] (Android's launch
 * screen is still on top); [hold] keeps it up; [onDone] runs once it has faded out. [caption] is drawn under the logo.
 * Consumes all taps.
 */
@Composable
fun EfiraSplash(motion: SplashMotion, running: Boolean, caption: String?, hold: Boolean, animated: Boolean = true, onDone: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val background = colorResource(R.color.app_background)
    val tildeColour = colorResource(R.color.app_primary)
    val ink = colorResource(R.color.app_foreground)
    val tilde = remember { PathParser().parsePathString(EfiraLogo.TILDE).toPath() }
    val brush = remember { PathParser().parsePathString(EfiraLogo.BRUSH).toPath() }
    val measure = remember { PathMeasure().apply { setPath(brush, false) } }
    val drawn = remember { Path() }
    val letters = remember { EfiraLogo.LETTERS.map { PathParser().parsePathString(it).toPath() } }
    val letterBoxes = remember { letters.map { it.getBounds() } }
    val measurer = rememberTextMeasurer()
    val layerPaint = remember { Paint() }
    val inPaint = remember { Paint().apply { blendMode = BlendMode.SrcIn } }
    // Animator duration scale: 0 (animations off in developer or accessibility settings) skips the animation.
    val pace = remember {
        runCatching { SystemSettings.Global.getFloat(context.contentResolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
    }
    val holding by rememberUpdatedState(hold)
    val done by rememberUpdatedState(onDone)
    val runs by rememberUpdatedState(running)

    // Animation time in ms; the exit starts once the intro is over and nothing holds it.
    var now by remember { mutableLongStateOf(0L) }
    var exitAt by remember { mutableLongStateOf(-1L) }
    LaunchedEffect(Unit) {
        if (pace <= 0f && !holding) {
            motion.exit = 1f
            done()
            return@LaunchedEffect
        }
        val scale = if (pace > 0f) pace else 1f
        // Per-frame time capped at MAX_STEP_MS: start-up stalls the main thread right after the first frame, and
        // wall-clock time would skip the motion. A long frame just pauses it.
        var last = withFrameNanos { it }
        var t = 0f
        while (true) {
            val frame = withFrameNanos { it }
            val step = (frame - last) / 1_000_000f
            last = frame
            if (!runs) continue
            if (BuildConfig.DEBUG && step > 100f) Log.d("EfiraSplash", "frame of ${step.toInt()} ms at ${t.toInt()} ms")
            t += step.coerceAtMost(MAX_STEP_MS) / scale
            now = t.toLong()
            if (exitAt < 0 && (now >= INTRO_MS || !animated) && !holding) exitAt = now
            if (exitAt >= 0) motion.exit = ExitEasing.transform(((now - exitAt) / EXIT_MS.toFloat()).coerceIn(0f, 1f))
            if (exitAt >= 0 && now - exitAt >= EXIT_MS) break
        }
        done()
    }

    fun fadeOut(): Float = if (exitAt < 0) 0f else FadeEasing.transform(((now - exitAt) / EXIT_MS.toFloat()).coerceIn(0f, 1f))

    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }) {
        val screenW = with(density) { maxWidth.toPx() }
        val screenH = with(density) { maxHeight.toPx() }
        val width = min(screenW * 0.56f, with(density) { 236.dp.toPx() })
        val unit = width / (EfiraLogo.RIGHT - EfiraLogo.LEFT)
        val height = (EfiraLogo.BOTTOM - EfiraLogo.TOP) * unit
        val originX = (screenW - width) / 2f - EfiraLogo.LEFT * unit
        val originY = (screenH - height) / 2f - EfiraLogo.TOP * unit
        val blurMax = with(density) { LETTER_BLUR.toPx() }
        val rise = 0.12f * height

        // Separate layers: the background only fades, the logo also scales.
        Box(Modifier.fillMaxSize().drawBehind { drawRect(background.copy(alpha = background.alpha * (1f - fadeOut()))) })
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val grow = 1f + LOGO_GROW * motion.exit
                scaleX = grow
                scaleY = grow
                alpha = 1f - fadeOut()
            },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val t = now
                val endScale = EfiraLogo.TILDE_SCALE * unit
                val endMid = Offset(originX + (EfiraLogo.TILDE_X + MID * EfiraLogo.TILDE_SCALE) * unit, originY + (EfiraLogo.TILDE_Y + MID * EfiraLogo.TILDE_SCALE) * unit)
                val startScale = endScale * DRAW_SIZE
                val startMid = Offset(size.width / 2f, size.height / 2f)
                val move = if (!animated) 0f else MoveEasing.transform(((t - MOVE_AT_MS) / MOVE_MS.toFloat()).coerceIn(0f, 1f))
                val s = startScale + (endScale - startScale) * move
                val mid = Offset(startMid.x + (endMid.x - startMid.x) * move, startMid.y + (endMid.y - startMid.y) * move)
                val stroke = if (!animated) 1f else DrawEasing.transform((t / DRAW_MS.toFloat()).coerceIn(0f, 1f))
                if (stroke > 0f) {
                    if (stroke < 1f) {
                        // The tilde's outline masked by its centerline cut flat at the brush (a round cap pokes ahead:
                        // a knob, a hook at the right end), so it keeps its 8 → 14 → 8 width and round ends. One SrcIn
                        // layer for the whole tilde: a path drawn with SrcIn alone would leave the mask around it
                        // showing (a dark rim on light).
                        drawn.reset()
                        measure.getSegment(0f, measure.length * stroke, drawn, true)
                        val box = Rect(mid.x - MID * s, mid.y - MID * s, mid.x + MID * s, mid.y + MID * s)
                        drawIntoCanvas { it.saveLayer(box, layerPaint) }
                        withTransform({
                            translate(mid.x - MID * s, mid.y - MID * s)
                            scale(s, s, Offset.Zero)
                        }) {
                            drawPath(drawn, Color.White, style = Stroke(width = TIP_WIDTH, cap = StrokeCap.Butt))
                            drawIntoCanvas { it.saveLayer(Rect(0f, 0f, 2 * MID, 2 * MID), inPaint) }
                            drawPath(tilde, tildeColour)
                            drawIntoCanvas { it.restore() }
                        }
                        drawIntoCanvas { it.restore() }
                    } else {
                        withTransform({
                            translate(mid.x - MID * s, mid.y - MID * s)
                            scale(s, s, Offset.Zero)
                        }) { drawPath(tilde, tildeColour) }
                    }
                }

                if (caption != null) {
                    val shown = ((t - (if (animated) LETTERS_AT_MS else 0L)) / 255f).coerceIn(0f, 1f)
                    if (shown > 0f) {
                        val layout = measurer.measure(caption, TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight(500), fontSize = 14.sp, color = ink.copy(alpha = 0.62f)))
                        translate((size.width - layout.size.width) / 2f, originY + EfiraLogo.BOTTOM * unit + 30.dp.toPx()) {
                            drawText(layout, alpha = shown)
                        }
                    }
                }
            }

            // One graphics layer per letter, so each gets its own blur, alpha and offset.
            if (animated) letters.forEachIndexed { i, letter ->
                val box = letterBoxes[i]
                val left = originX + box.left * unit - blurMax
                val top = originY + box.top * unit - blurMax
                val w = box.width * unit + 2 * blurMax
                val h = box.height * unit + 2 * blurMax
                Canvas(
                    Modifier
                        .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                        .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                        .graphicsLayer {
                            val p = LetterEasing.transform(((now - LETTERS_AT_MS - i * LETTER_STEP_MS) / LETTER_MS.toFloat()).coerceIn(0f, 1f))
                            alpha = FadeInEasing.transform(p)
                            translationY = rise * (1f - p)
                            val blur = blurMax * (1f - p)
                            renderEffect = if (blur > 0.5f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) BlurEffect(blur, blur, TileMode.Decal) else null
                        },
                ) {
                    withTransform({
                        translate(originX - left.roundToInt(), originY - top.roundToInt())
                        scale(unit, unit, Offset.Zero)
                    }) { drawPath(letter, ink) }
                }
            }
        }
    }
}

// efira.app plays the same intro: its page is generated from the timings, sizes and curves below, read by their
// names, so changing them needs the page regenerated.

/**
 * Android 13+ with the launch animation off: the system launch screen, which shows the tilde
 * (Theme.Efira.Starting.Tilde), leaves the way the animation does: [icon] grows slightly, [view] fades, the app
 * settles. Then [onEnd].
 */
fun SplashMotion.leave(view: View, icon: View?, onEnd: () -> Unit) {
    val animator = ValueAnimator.ofFloat(0f, 1f).setDuration(EXIT_MS)
    animator.interpolator = LinearInterpolator()
    animator.addUpdateListener {
        val p = it.animatedFraction
        exit = ExitEasing.transform(p)
        val grow = 1f + LOGO_GROW * exit
        icon?.scaleX = grow
        icon?.scaleY = grow
        view.alpha = 1f - FadeEasing.transform(p)
    }
    animator.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            exit = 1f
            onEnd()
        }
    })
    animator.start()
}

/** The tilde's centre in its 0..100 units: the pivot for moving and scaling it. */
private const val MID = 50f
/** Width of the drawing cut in tilde units: a little wider than the stroke at its widest (14). */
private const val TIP_WIDTH = 17f
/** The tilde is drawn this much larger than its size in the logo. */
private const val DRAW_SIZE = 1.6f

/** Longest time step per frame (two frames at 60 Hz). */
private const val MAX_STEP_MS = 34f
// Times in ms; the whole animation, exit included, takes about 1.9 s.
private const val DRAW_MS = 530L
private const val MOVE_AT_MS = 510L
private const val MOVE_MS = 440L
/** The first letter starts once the moving tilde has cleared the E's spot (the E sits mid-screen). */
private const val LETTERS_AT_MS = 730L
private const val LETTER_STEP_MS = 51L
private const val LETTER_MS = 440L
/** End of the intro: the last letter is in and the logo has held for a moment. */
private const val INTRO_MS = 1530L
private const val EXIT_MS = 390L
private val LETTER_BLUR = 9.dp
/** How much the logo grows on its way out; the app meanwhile scales from [PAGE_SCALE] to 1. */
private const val LOGO_GROW = 0.08f
private const val PAGE_SCALE = 1.06f

/** Like a hand's stroke: slow start, quick middle, easing into the end. */
private val DrawEasing = CubicBezierEasing(0.45f, 0f, 0.25f, 1f)
private val MoveEasing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
private val LetterEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val FadeInEasing = CubicBezierEasing(0.3f, 0f, 0.4f, 1f)
private val ExitEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val FadeEasing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
