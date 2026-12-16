package com.efira.app.ui.modem

import android.graphics.BlurMaskFilter
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.efira.app.ui.theme.AppColors
import com.efira.app.ui.theme.appColors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

/*
 * Lens motion, constants fitted frame by frame to recorded motion. The target moves to its destination on a soft spring
 * (a tap's flight takes 210 ms), then follows the finger. The lens trails the target on a stiff spring; its lift and
 * the bar's growth overshoot slightly; its stretch is a slower spring following its speed, so it peaks just after top
 * speed and is still long on landing. The stretch keeps the lens's area: the longer, the lower. The overshoot is deeper
 * than in those recordings, where the longer pill also flattens briefly on release.
 */
private const val FOLLOW_STIFFNESS = 2500f
private const val APPROACH_STIFFNESS = 550f
private const val LIFT_STIFFNESS = 400f
private const val LIFT_DAMPING = 0.55f
private const val STRETCH_STIFFNESS = 172f
private const val STRETCH_DAMPING = 0.85f

/** Stretch per dp/s of speed, and its maximum. */
private const val STRETCH_PER_DP_S = 0.0004f
private const val STRETCH_MOST = 0.5f

/** Growth of the lifted lens, of its magnified content, and of the bar under it. */
private const val LIFT_GROWTH = 0.28f
private const val LIFT_ZOOM = 0.13f
private const val LIFT_BAR = 0.025f

/** Maximum pull past the first and last stop, and the share of it the bar follows. */
private val PULL = 10.dp
private const val PULL_BAR = 0.15f

/** Maximum finger speed a released lens keeps, dp/s: thrown, it overshoots its stop slightly. */
private const val THROWN = 300f

/** A finger held in place this long pulls the lens to it; lifted sooner, it was a tap. */
private const val PRESS_MS = 140L

/** Long-press time: shorter than the system's (400 ms), as the lens lifts at once and the wait would show. */
private const val LONG_PRESS_MS = 260L

/**
 * After release the lens stays lifted until this close to its stop, or at most [LANDING_S]. Opening a stop's content
 * blocks the screen for a few frames, which would freeze a lens in flight: after a tap it opens at once, before the
 * lens leaves; after a swipe, once the lens arrives.
 */
private val LANDING = 6.dp
private const val LANDING_S = 0.4f

/** Longest motion step, s: after a long frame the motion continues from where it was instead of skipping ahead. */
private const val STEP_S = 0.02f

/** The lifted lens's shadow: blur, downward offset and opacity. */
private val SHADOW_BLUR = 12.dp
private val SHADOW_DOWN = 4.dp
private const val SHADOW_DARK = 0.26f

/** Shadow bitmap margin around the lens for the blur, and the bitmap's resolution scale (it is all blur). */
private val SHADOW_ROOM = 24.dp
private const val SHADOW_PICTURE = 0.5f

/** Ink on the lens, which is solid primary. */
internal val AppColors.lensInk: Color get() = onPrimary

/**
 * The primary-coloured pill under the selected stop of a row of [stops]. A finger on the row lifts it: it moves to the
 * finger, larger than the row and magnifying what is under it, and follows from stop to stop; released, it settles on
 * the stop under the finger, which becomes selected. Selected otherwise, it slides there itself. It is as wide as its
 * stop. [vertical]: the row stands upright (Car mode's bar in landscape) and positions run down the row.
 */
@Stable
internal class GlassLens(private val density: Float, val vertical: Boolean = false) {
    private data class Place(val middle: Float, val width: Float)

    /** The row's stops, by key. */
    var stops by mutableStateOf(emptyList<Any>())

    /** The stop the lens rests on, and the action for when it arrives (the release target, not opened yet). */
    private var rest by mutableStateOf<Any?>(null)
    private var landing by mutableStateOf<(() -> Unit)?>(null)

    /** Stop positions within the row, px (without the row's growth). */
    private val places = mutableStateMapOf<Any, Place>()
    private var row: LayoutCoordinates? = null

    /** The lens's centre (NaN before layout), its lift and its stretch. */
    var x by mutableFloatStateOf(Float.NaN)
        private set
    var lift by mutableFloatStateOf(0f)
        private set
    var stretch by mutableFloatStateOf(0f)
        private set

    /** The finger's position along the row, px; NaN with no finger down. */
    private var finger by mutableFloatStateOf(Float.NaN)
    private val held get() = !finger.isNaN()

    /** A finger is down but hasn't pulled the lens yet; or it lifted and the lens is on its way. */
    private var pressed by mutableStateOf(false)
    private var flying by mutableStateOf(false)
    private val up get() = if (held || pressed || flying || landing != null) 1f else 0f

    private val following = FrameSpring(FOLLOW_STIFFNESS, 1f)
    private val approach = FrameSpring(APPROACH_STIFFNESS, 1f)

    /** The point the lens trails, px, and its speed; and that point's destination (the finger or a stop). */
    private var aim = 0f
    private var aimSpeed = 0f
    private var goal: Any? = null
    private val lifting = FrameSpring(LIFT_STIFFNESS, LIFT_DAMPING)
    private val stretching = FrameSpring(STRETCH_STIFFNESS, STRETCH_DAMPING)

    fun placed(coordinates: LayoutCoordinates) {
        row = coordinates
    }

    fun placed(key: Any, coordinates: LayoutCoordinates) {
        val row = row?.takeIf { it.isAttached } ?: return
        val width = (if (vertical) coordinates.size.height else coordinates.size.width).toFloat()
        val place = Place(along(row.localPositionOf(coordinates, if (vertical) Offset(0f, width / 2) else Offset(width / 2, 0f))), width)
        val before = places[key]
        if (before == place) return
        places[key] = place
        // The resting stop moves within its row (one expanding beside it): carry the lens along.
        if (before != null && key == rest && !held) {
            x += place.middle - before.middle
            aim += place.middle - before.middle
        }
    }

    fun middle(key: Any): Float? = places[key]?.middle

    /** [at]'s coordinate along the row. */
    fun along(at: Offset): Float = if (vertical) at.y else at.x

    private val first get() = stops.mapNotNull(::middle).minOrNull() ?: 0f
    private val last get() = stops.mapNotNull(::middle).maxOrNull() ?: 0f

    /** The lens's resting width at its position; between two stops, interpolated between theirs. */
    val width: Float
        get() {
            val known = stops.mapNotNull { places[it] }
            val before = known.filter { it.middle <= x }.maxByOrNull { it.middle }
            val after = known.filter { it.middle >= x }.minByOrNull { it.middle }
            if (before == null || after == null) return (before ?: after)?.width ?: 0f
            if (after.middle - before.middle < 1f) return before.width
            return before.width + (after.width - before.width) * (x - before.middle) / (after.middle - before.middle)
        }

    /** The lens's destination: under the finger (resisting past the ends), or on the selected stop. */
    private fun target(): Float? = if (held) {
        val end = finger.coerceIn(first, last)
        end + heldBack(finger - end)
    } else rest?.let(::middle)

    /** Rubber band past the ends: the farther, the stiffer. */
    private fun heldBack(over: Float): Float {
        val most = PULL.value * density
        return if (over == 0f) 0f else (1f - 1f / (abs(over) * 0.55f / most + 1f)) * most * if (over < 0f) -1f else 1f
    }

    /** How far past the ends the lens is, px. */
    val over: Float get() = if (x.isNaN() || stops.isEmpty()) 0f else x - x.coerceIn(min(first, last), max(first, last))

    /** Selects [key], unless the lens is landing on another stop, which takes precedence. */
    fun take(key: Any) {
        if (landing == null) rest = key
    }

    fun on(key: Any?) = key == rest

    /** A finger touched the row: the lens lifts in place. */
    fun press() {
        land()
        flying = false
        pressed = true
    }

    /** The finger holds the lens, at [at]. */
    fun hold(at: Float) {
        pressed = false
        finger = at
    }

    fun letGo() {
        pressed = false
        finger = Float.NaN
    }

    /** A tap on [key], which is already open: the lens moves there. */
    fun fly(key: Any) {
        rest = key
        flying = true
        letGo()
    }

    /** Released on [key]: the lens moves there, then [done] runs. */
    fun drop(key: Any, done: () -> Unit) {
        rest = key
        landing = done
        letGo()
    }

    private fun land() {
        val done = landing ?: return
        landing = null
        done()
    }

    /** The stop [at] is nearest to. */
    fun nearest(at: Float): Any? = stops.filter { middle(it) != null }.minByOrNull { abs(middle(it)!! - at) }

    private val still: Boolean
        get() {
            val to = target() ?: return lift == 0f && stretch == 0f
            return x == to && lift == up && stretch == 0f && landing == null && !flying
        }

    /** Moves the lens frame by frame while it has somewhere to go. */
    suspend fun run() {
        x = snapshotFlow { target() }.first { it != null }!!
        aim = x
        goal = rest
        while (true) {
            snapshotFlow { still }.first { !it }
            var last = System.nanoTime()
            var speed = 0f
            var way = 0f
            while (!still) withFrameNanos { now ->
                val dt = min(FrameSpring.seconds(last, now), STEP_S)
                last = max(last, now)
                val to = target() ?: x
                way = if (landing == null && !flying) 0f else way + dt
                if (abs(x - to) < LANDING.value * density || way > LANDING_S) {
                    flying = false
                    land()
                }
                val up = up
                // New destination: the path to it starts from the current position and speed.
                val next: Any? = if (held) HELD else rest
                if (next != goal) {
                    goal = next
                    approach.value = to - aim
                    approach.speed = -aimSpeed.coerceIn(-THROWN * density, THROWN * density)
                }
                approach.step(0f, dt)
                val before = aim
                aim = to - approach.value
                if (dt > 0f) aimSpeed = (aim - before) / dt
                following.value = x
                following.speed = speed
                following.step(aim, dt)
                speed = following.speed
                lifting.step(up, dt)
                stretching.step(min(abs(speed) / density * STRETCH_PER_DP_S, STRETCH_MOST), dt)
                val there = following.there(to, 0.1f, 2f * density) && approach.there(0f, 0.1f, 2f * density)
                if (there && lifting.there(up, 0.002f, 0.02f) && stretching.there(0f, 0.002f, 0.02f)) {
                    lifting.value = up
                    lifting.speed = 0f
                    stretching.value = 0f
                    stretching.speed = 0f
                }
                if (there) {
                    approach.value = 0f
                    approach.speed = 0f
                    aim = to
                    aimSpeed = 0f
                    speed = 0f
                }
                x = if (there) to else following.value
                lift = lifting.value
                stretch = stretching.value
            }
        }
    }

    private companion object {
        /** The lens's destination while a finger holds it. */
        val HELD = Any()
    }
}

@Composable
internal fun rememberGlassLens(vertical: Boolean = false): GlassLens {
    val density = LocalDensity.current.density
    val lens = remember(density, vertical) { GlassLens(density, vertical) }
    LaunchedEffect(lens) { lens.run() }
    return lens
}

/** The row of stops that lens positions are measured from. */
internal fun Modifier.lensRow(lens: GlassLens): Modifier = onPlaced(lens::placed)

/** Reports a stop's position to the lens. */
internal fun Modifier.lensStop(lens: GlassLens, key: Any): Modifier = onGloballyPositioned { lens.placed(key, it) }

/** A bar carrying a lens: grows slightly as it lifts, and gives slightly to a lens pulled past the ends. */
internal fun Modifier.lensBar(lens: GlassLens): Modifier = graphicsLayer {
    val scale = 1f + LIFT_BAR * lens.lift
    scaleX = scale
    scaleY = scale
    if (lens.vertical) translationY = lens.over * PULL_BAR else translationX = lens.over * PULL_BAR
}

/**
 * Touch handling for a lens row: the lens follows the finger from touch to release, each stop it crosses ticks, and the
 * release stop goes to [onPick] with whether it was a tap (down on it and never off). A touch the system takes over
 * (its edge swipe) picks nothing. A stop the lens doesn't move to ([goesTo]) is picked at once. [onLong]: the stop was
 * held still. [yields]: vertical drags are left to the surroundings. The buttons under the lens stay reachable by
 * keyboard and screen reader.
 */
@Composable
internal fun Modifier.lensDrag(
    lens: GlassLens,
    yields: Boolean = false,
    goesTo: (key: Any) -> Boolean = { true },
    onLong: ((key: Any) -> Unit)? = null,
    onPick: (key: Any, tap: Boolean) -> Unit,
): Modifier {
    val haptics = LocalHapticFeedback.current
    val pick by rememberUpdatedState(onPick)
    val long by rememberUpdatedState(onLong)
    val goes by rememberUpdatedState(goesTo)
    return pointerInput(lens, haptics, yields) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            down.consume()
            var over = lens.nearest(lens.along(down.position))
            var ticked = !lens.on(over)
            if (ticked) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            var left = false
            var moved = false
            var taken = false
            var picked = false
            var now = down.uptimeMillis
            var last = lens.along(down.position)
            lens.press()
            try {
                while (true) {
                    // Until the finger takes the lens, or stays still (a long press).
                    val due = down.uptimeMillis + when {
                        !taken -> PRESS_MS
                        !moved && long != null -> min(LONG_PRESS_MS, viewConfiguration.longPressTimeoutMillis)
                        else -> Long.MAX_VALUE / 2
                    }
                    val event = withTimeoutOrNull((due - now).coerceAtLeast(1L)) { awaitPointerEvent(PointerEventPass.Initial) }
                    if (event == null && !taken) {
                        taken = true
                        now = due
                        lens.hold(last)
                        continue
                    }
                    if (event == null) {
                        lens.letGo()
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        over?.let { long?.invoke(it) }
                        do {
                            val rest = awaitPointerEvent(PointerEventPass.Initial).changes
                            rest.forEach { it.consume() }
                        } while (rest.any { it.pressed })
                        break
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    now = change.uptimeMillis
                    if (change.changedToUpIgnoreConsumed()) {
                        picked = !change.isConsumed
                        event.changes.forEach { it.consume() }
                        break
                    }
                    val gone = change.position - down.position
                    if (!moved && gone.getDistance() > viewConfiguration.touchSlop) {
                        if (yields && abs(if (lens.vertical) gone.x else gone.y) > abs(lens.along(gone))) break
                        moved = true
                        taken = true
                    }
                    if (moved || !yields) event.changes.forEach { it.consume() }
                    last = lens.along(change.position)
                    val at = lens.nearest(last)
                    if (at != over) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        ticked = true
                        left = true
                        over = at
                    }
                    if (taken) lens.hold(last)
                }
            } finally {
                lens.letGo()
            }
            // The stops may have been recreated meanwhile.
            val stop = over?.takeIf { picked && it in lens.stops } ?: return@awaitEachGesture
            if (!ticked) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            when {
                !goes(stop) -> pick(stop, !left)
                taken -> lens.drop(stop) { pick(stop, !left) }
                else -> {
                    pick(stop, !left)
                    lens.fly(stop)
                }
            }
        }
    }
}

/**
 * The lens shadow: one bitmap of the lifted lens, stretched to its current size. A shadow drawn at each size would cost
 * a new renderer buffer for its blur every frame, never freed.
 */
private class LensShadow {
    private var picture: ImageBitmap? = null

    /** The lens size the bitmap was drawn for, px: lifted, at full height. */
    private var tall = 0f
    private var wide = 0f

    /** Draws under a lens of the scope's size, lifted by [shown]; [lifted] is the fully lifted height. */
    fun draw(scope: DrawScope, lifted: Float, shown: Float) = with(scope) {
        val picture = picture?.takeIf { tall == lifted } ?: picture(this, lifted)
        val down = SHADOW_DOWN.toPx() * shown
        withTransform({
            translate(center.x, center.y + down)
            scale(size.width / wide / SHADOW_PICTURE, size.height / tall / SHADOW_PICTURE, Offset.Zero)
            translate(-picture.width / 2f, -picture.height / 2f)
        }) { drawImage(picture, alpha = SHADOW_DARK * shown) }
    }

    private fun picture(scope: DrawScope, lifted: Float): ImageBitmap = with(scope) {
        tall = lifted
        wide = size.width / size.height * lifted
        val room = SHADOW_ROOM.toPx()
        val image = ImageBitmap(ceil((wide + room * 2) * SHADOW_PICTURE).toInt(), ceil((tall + room * 2) * SHADOW_PICTURE).toInt())
        val paint = Paint().apply { asFrameworkPaint().maskFilter = BlurMaskFilter(SHADOW_BLUR.toPx() * SHADOW_PICTURE, BlurMaskFilter.Blur.NORMAL) }
        val x = wide * SHADOW_PICTURE / 2
        val y = tall * SHADOW_PICTURE / 2
        val radius = min(x, y)
        Canvas(image).drawRoundRect(image.width / 2f - x, image.height / 2f - y, image.width / 2f + x, image.height / 2f + y, radius, radius, paint)
        picture = image
        image
    }
}

/**
 * The lens over its row: solid primary (hiding the stops below), with what is under it magnified as it lifts.
 * [height]: its thickness across the row. [draw] draws a stop around [at] at [zoom] times its size, within [reach] of
 * its centre.
 */
@Composable
internal fun GlassLensLayer(
    lens: GlassLens,
    height: Dp,
    reach: Dp,
    modifier: Modifier,
    draw: DrawScope.(key: Any, at: Offset, zoom: Float) -> Unit,
) {
    val colors = appColors
    val shadow = remember { LensShadow() }
    val path = remember { Path() }
    Spacer(
        modifier
            .layout { measurable, constraints ->
                val x = lens.x
                val grown = if (x.isNaN()) 0f else 1f + LIFT_GROWTH * lens.lift
                // Along and across the row; swapped when vertical.
                val long = if (x.isNaN()) 0 else (lens.width * grown * (1f + lens.stretch)).roundToInt()
                val thick = (height.toPx() * grown / (1f + lens.stretch)).roundToInt()
                val wide = if (lens.vertical) thick else long
                val tall = if (lens.vertical) long else thick
                val placeable = measurable.measure(Constraints.fixed(wide, tall))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    if (!x.isNaN()) {
                        val left = if (lens.vertical) (constraints.maxWidth - wide) / 2f else x - wide / 2f
                        val top = if (lens.vertical) x - tall / 2f else (constraints.maxHeight - tall) / 2f
                        placeable.placeWithLayer(left.toInt(), top.toInt()) {
                            translationX = left - left.toInt()
                            translationY = top - top.toInt()
                        }
                    }
                }
            }
            .drawBehind {
                val shown = lens.lift.coerceIn(0f, 1f)
                if (shown > 0.01f) shadow.draw(this, height.toPx() * (1f + LIFT_GROWTH), shown)
            }
            .drawBehind {
                val x = lens.x
                if (x.isNaN()) return@drawBehind
                path.rewind()
                path.addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(size.minDimension / 2)))
                drawPath(path, colors.primary)
                // The content under it stays in place and scales towards the lens centre: at the edge both line up,
                // in two colours.
                clipPath(path) {
                    val half = (if (lens.vertical) size.height else size.width) / 2
                    for (key in lens.stops) {
                        val away = (lens.middle(key) ?: continue) - x
                        if (abs(away) > half + reach.toPx()) continue
                        val near = (1f - (away / half).let { it * it }).coerceAtLeast(0f)
                        val at = if (lens.vertical) Offset(center.x, center.y + away) else Offset(center.x + away, center.y)
                        draw(key, at, 1f + LIFT_ZOOM * lens.lift * near)
                    }
                }
            },
    )
}
