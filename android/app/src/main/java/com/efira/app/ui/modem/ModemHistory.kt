package com.efira.app.ui.modem

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.zIndex
import com.efira.app.ui.glass.GlassState
import com.efira.app.ui.glass.LocalGlass
import kotlin.math.ceil
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.efira.app.R
import com.efira.app.core.Stored
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.efira.app.modem.AHEAD_MS
import com.efira.app.modem.HISTORY_MS
import com.efira.app.modem.Sample
import com.efira.app.ui.settings.Card
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

/**
 * A chart line drawn in [low]..[high]. A [fillable] line tints the area below it when [ChartLook.fill] is on. [digits]
 * are the legend's decimals.
 */
internal class Series(val name: String, val color: Color, val low: Double, val high: Double, val fillable: Boolean = false, val digits: Int = 0, val value: (Sample) -> Double?)

/** Legend value with [digits] decimals and a true minus sign; never "−0". */
internal fun chartValue(value: Double, digits: Int): String {
    val text = String.format(java.util.Locale.US, "%.${digits}f", value)
    return if (text.trimStart('-').all { it == '0' || it == '.' }) text.trimStart('-') else text.replace('-', '−')
}

/** Time grid step for [span]: the first of 5 s … 5 min that gives at most five cells. */
internal fun timeStep(span: Long): Long = TIME_STEPS.firstOrNull { span <= it * 5 } ?: TIME_STEPS.last()

private val TIME_STEPS = listOf(5, 10, 15, 30, 60, 120, 300).map { it * 1_000L }

/** The reading in [from]..[to] nearest to [at], or null. */
internal fun readingAt(shown: List<Sample>, from: Long, to: Long, at: Long): Sample? {
    var best: Sample? = null
    for (sample in shown) {
        if (sample.at < from || sample.at > to) continue
        if (best == null || abs(sample.at - at) < abs(best.at - at)) best = sample
    }
    return best
}

/** Shares averaged over the chart's span ([averageShares]); [parts] are (name, value getter) in display order. */
internal class ShareSummary(val title: String?, val parts: List<Pair<String, (Sample) -> Double?>>)

/**
 * Time-weighted average of each of [parts] from [from] to the last reading; each reading weighs the time since the
 * previous one (cut at [from]). Readings with no value or after a gap over [GAP_MS] weigh nothing. Null if none weighs.
 */
internal fun averageShares(history: List<Sample>, from: Long, parts: List<(Sample) -> Double?>): List<Double>? {
    val sums = DoubleArray(parts.size)
    var time = 0L
    for (index in 1 until history.size) {
        val sample = history[index]
        val before = history[index - 1].at
        if (sample.at <= from || sample.at - before > GAP_MS) continue
        val values = parts.map { it(sample) }
        if (values.all { it == null }) continue
        val weight = sample.at - maxOf(before, from)
        values.forEachIndexed { part, value -> if (value != null) sums[part] += value * weight }
        time += weight
    }
    if (time <= 0L) return null
    return sums.map { it / time }
}

/**
 * Modem chart style: [steps] on every chart instead of straight lines (each value held since the previous reading, as
 * the shares and rates are counted over that interval), [fill] under the [Series.fillable] lines.
 */
internal data class ChartLook(val steps: Boolean = false, val fill: Boolean = false)

internal val LocalChartLook = staticCompositionLocalOf { ChartLook() }

/**
 * A chart's span when not pinched: [stepSpan] with steps on, else [HISTORY_MS]. Eases to the new one when the line
 * changes or the reading rate settles, so the time scale does not jump.
 */
@Composable
internal fun ownSpan(history: List<Sample>): Long {
    val target = if (LocalChartLook.current.steps) stepSpan(history) else HISTORY_MS
    val eased by animateFloatAsState(target.toFloat(), tween(LOOK_MS, easing = FastOutSlowInEasing), label = "own span")
    return eased.toLong()
}

/**
 * Time span shared by all charts, set by pinching and persisted in [stored]; 0 means each chart's own. A pinch follows
 * freely and settles on the nearest of [SPANS] (log scale); a double tap resets.
 */
@Stable
internal class ChartSpan(private val stored: Stored<Long>?) {
    var picked by mutableLongStateOf(stored?.value ?: 0L)
        private set

    fun span(auto: Long): Long = if (picked > 0) picked else auto

    fun move(ms: Long) {
        picked = ms.coerceIn(SPANS.first(), SPANS.last())
    }

    fun settle() {
        if (picked <= 0) return
        picked = SPANS.minBy { abs(ln(it.toDouble() / picked)) }
        stored?.set(picked)
    }

    fun reset() {
        picked = 0
        stored?.set(0)
    }

    companion object {
        /** Spans a pinch settles on, 10 s to [CHART_KEEP_MS]. */
        val SPANS = listOf(10, 15, 20, 30, 45, 60, 90, 120, 180, 240, 300, 420, 600).map { it * 1_000L }
    }
}

/** Provided with the page size (ModemSized), so all modem charts share one span. */
internal val LocalChartSpan = staticCompositionLocalOf { ChartSpan(null) }

/**
 * Pinch to change the span; single-finger events stay with the pager and scrolling. A double tap resets, a single tap
 * goes to [onTap]. [current] is the span when the pinch starts.
 *
 * Once a second finger lands, every change is consumed until the last finger lifts. Foundation's drag node (1.12)
 * resumes a gesture at its first unconsumed change and counts the slop from the first down, so a finger left after a
 * pinch made the pager jump by the distance the fingers had moved, then spring back.
 */
private fun Modifier.chartZoom(chart: ChartSpan, onTap: () -> Unit, current: () -> Long): Modifier = this
    .pointerInput(chart) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var span = current().toDouble()
            var pinched = false
            while (true) {
                val event = awaitPointerEvent()
                if (event.changes.count { it.pressed } >= 2) {
                    val zoom = event.calculateZoom()
                    if (zoom != 1f) {
                        span = (span / zoom).coerceIn(ChartSpan.SPANS.first().toDouble(), ChartSpan.SPANS.last().toDouble())
                        chart.move(span.toLong())
                    }
                    pinched = true
                }
                if (pinched) event.changes.forEach { it.consume() }
                if (event.changes.none { it.pressed }) break
            }
            if (pinched) chart.settle()
        }
    }
    .pointerInput(chart, onTap) { detectTapGestures(onDoubleTap = { chart.reset() }, onTap = { onTap() }) }

/** Seconds under 100 s, else minutes with one decimal. */
@Composable
private fun spanText(ms: Long): String {
    val seconds = (ms / 1000.0).roundToInt()
    if (seconds < 100) return stringResource(R.string.modem_chart_span_s, seconds)
    val minutes = String.format(java.util.Locale.getDefault(), "%.1f", seconds / 60.0).removeSuffix("0").removeSuffix(".").removeSuffix(",")
    return stringResource(R.string.modem_chart_span_min, minutes)
}

/**
 * Span for a step chart: about 120 readings at the median rate (30 s at 4/s, 1 min at 2/s, 2 min at 1/s or less), so
 * each step stays wide enough to see.
 */
internal fun stepSpan(history: List<Sample>): Long {
    val gaps = history.takeLast(41).zipWithNext { a, b -> b.at - a.at }.filter { it in 1..GAP_MS }.sorted()
    val gap = gaps.getOrNull(gaps.size / 2) ?: return HISTORY_MS
    return when {
        gap <= 300 -> 30_000L
        gap <= 600 -> 60_000L
        else -> HISTORY_MS
    }
}

/**
 * Multi-line time chart; each line has its own range over the same height, [left] and [right] label top, middle and
 * bottom. Readings are placed by time, so the span ([spanMs], or [ChartSpan]) holds at any rate; gaps over [GAP_MS]
 * break the lines, and lines with no values are omitted. The cursor marks the current moment short of the right
 * edge; in a log, [ahead] readings continue past it. A long press (so a plain drag still pages) inspects a reading.
 * [summaries] are averaged over the visible span.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SeriesChart(
    history: List<Sample>,
    series: List<Series>,
    left: List<String>,
    right: List<String>? = null,
    height: Dp = 190.dp,
    ahead: List<Sample> = emptyList(),
    spanMs: Long = ownSpan(history),
    summaries: List<ShareSummary> = emptyList(),
    summaryTitle: String? = null,
) {
    val colors = appColors
    val grid = partLineColor()
    val cells = grid.copy(alpha = grid.alpha * 0.5f)
    val change = colors.foreground.copy(alpha = 0.3f)
    val cursor = colors.foreground.copy(alpha = 0.65f)
    val zoom = LocalChartSpan.current
    val span = zoom.span(spanMs)
    // Read at draw time: a change of line or fill redraws without recomposing.
    val look = LocalChartLook.current
    val stepped = animateFloatAsState(if (look.steps) 1f else 0f, tween(LOOK_MS, easing = FastOutSlowInEasing), label = "steps")
    val filled = animateFloatAsState(if (look.fill) 1f else 0f, tween(LOOK_MS, easing = FastOutSlowInEasing), label = "fill")
    val spanNow by rememberUpdatedState(span)
    // Visible readings plus the one before, so lines enter from the left edge.
    val moment = history.lastOrNull()?.at
    val first = if (moment == null) 0 else history.binarySearchBy(moment - span) { it.at }.let { if (it >= 0) it else -it - 1 }
    val past = if (first <= 1) history else history.subList(first - 1, history.size)
    val shown = if (ahead.isEmpty()) past else past + ahead
    val drawn = series.filter { line -> shown.any { line.value(it) != null } }
    // Room after the moment: empty live, filled by [ahead] in a log.
    val room = AHEAD_MS * span / HISTORY_MS
    // The held finger's x on the canvas, px; the legend shows that reading while held.
    var held by remember { mutableStateOf<Float?>(null) }
    // Last finger x, where the marker fades out after release.
    var lastHeld by remember { mutableStateOf<Float?>(null) }
    // Marker visibility, read at draw time so animation frames do not recompose.
    val holding = animateFloatAsState(
        if (held != null) 1f else 0f,
        tween(if (held != null) HOLD_IN_MS else HOLD_OUT_MS, easing = FastOutSlowInEasing),
        label = "hold",
    )
    var width by remember { mutableIntStateOf(0) }
    fun readingUnder(x: Float): Sample? =
        if (moment == null || width <= 0) null
        else readingAt(shown, moment - span, moment + room, moment + room - ((1f - x / width) * (span + room)).toLong())
    val under = held?.let { readingUnder(it) }
    // The finger's reading, or the last one while the marker fades out.
    val pointed = under ?: lastHeld?.let { readingUnder(it) }
    val read = under ?: history.lastOrNull()
    // With glass on (and blur supported), the lines continue under the label columns to the card's edge, blurred;
    // otherwise they end beside the labels. [labelsWide] and [rightWide] are the label columns with their gap, px.
    val frosted = LocalGlass.current.enabled && GlassState.supported
    var labelsWide by remember { mutableIntStateOf(0) }
    var rightWide by remember { mutableIntStateOf(0) }
    val sharp = rememberGraphicsLayer()
    val frost = rememberGraphicsLayer()
    val frostRight = rememberGraphicsLayer()
    val haptics = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    val tick = AppType.px10.copy(color = colors.mutedForeground, fontFeatureSettings = "tnum")
    val nowTick = tick.copy(color = colors.foreground, fontWeight = FontWeight(700))
    val pill = tick.copy(color = colors.background, fontWeight = FontWeight(700))
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val secondsWord = stringResource(R.string.modem_chart_span_s)
    val minutesWord = stringResource(R.string.modem_chart_span_min)
    fun before(ms: Long): String {
        val seconds = (ms / 1000).toInt()
        return "−" + when {
            seconds < 60 -> secondsWord.format(seconds)
            seconds % 60 == 0 -> minutesWord.format((seconds / 60).toString())
            else -> String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
        }
    }
    Card {
        Row(Modifier.fillMaxWidth().padding(start = CHART_SIDE, end = CHART_SIDE, top = 12.dp).height(height + TIME_STRIP)) {
            // Above the chart (zIndex), which draws its glass under the labels.
            Column(
                Modifier.zIndex(1f).onSizeChanged { labelsWide = it.width }.fillMaxHeight().padding(end = 8.dp, bottom = TIME_STRIP),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                for (label in left) Text(label, style = AppType.px10, color = colors.mutedForeground, maxLines = 1)
            }
            Canvas(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .onSizeChanged { width = it.width }
                    .chartZoom(zoom, LocalPageTap.current) { spanNow }
                    // Inside the tap and pinch handlers, so a consumed drag or lift is not read again as a tap.
                    .pointerInput(Unit) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                held = it.x
                                lastHeld = it.x
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDragEnd = { held = null },
                            onDragCancel = { held = null },
                            onDrag = { change, _ ->
                                change.consume()
                                held = change.position.x
                                lastHeld = change.position.x
                            },
                        )
                    },
            ) {
                val hair = 1.dp.toPx()
                val wide = size.width
                val high = size.height
                if (wide <= 0f) return@Canvas
                val plot = high - TIME_STRIP.toPx()
                // How far lines extend under the label columns to the card's edge; 0 without glass.
                val reach = if (frosted && labelsWide > 0) labelsWide + CHART_SIDE.toPx() else 0f
                val reachRight = if (reach > 0f && right != null && rightWide > 0) rightWide + CHART_SIDE.toPx() else 0f
                val moment = history.lastOrNull()?.at ?: 0L
                fun x(at: Long) = wide * (1f - (moment + room - at).toFloat() / (span + room))
                fun x(sample: Sample) = x(sample.at)
                fun y(line: Series, number: Double) = plot * (1f - ((number - line.low) / (line.high - line.low)).toFloat().coerceIn(0f, 1f))
                // Everything that scrolls with time, from [reach] left of the chart to [reachRight] right of it.
                val edge = wide + reachRight
                fun DrawScope.moving() {
                    for (step in listOf(1, 3)) drawLine(cells, Offset(-reach, plot * step / 4f), Offset(edge, plot * step / 4f), hair)
                    for (step in 0..2) drawLine(grid, Offset(-reach, plot * step / 2f), Offset(edge, plot * step / 2f), hair)
                    if (history.isEmpty()) return
                    // With glass on, also the readings under the labels.
                    val sight = if (reach <= 0f) shown else {
                        val from = moment + room - ((span + room) * (1f + reach / wide)).toLong()
                        val start = history.binarySearchBy(from) { it.at }.let { if (it >= 0) it else -it - 1 }
                        val older = if (start <= 1) history else history.subList(start - 1, history.size)
                        if (ahead.isEmpty()) older else older + ahead
                    }
                    // Vertical grid lines at round steps back from the moment, each labelled with its offset unless
                    // the label would cross the left edge (the card's edge with glass on).
                    val step = timeStep(span)
                    val tickTop = plot + TIME_GAP.toPx()
                    var back = step
                    while (x(moment - back) > -reach) {
                        val at = x(moment - back)
                        drawLine(cells, Offset(at, 0f), Offset(at, plot), hair)
                        val label = measurer.measure(before(back), tick)
                        if (at - label.size.width / 2f >= -reach) drawText(label, topLeft = Offset(at - label.size.width / 2f, tickTop))
                        back += step
                    }
                    // The last [ahead] reading lies past the edge so lines reach it; clipped there.
                    clipRect(-reach, 0f, edge, plot) {
                        sight.forEachIndexed { index, sample ->
                            if (index > 0 && sample.cellId != sight[index - 1].cellId) {
                                drawLine(change, Offset(x(sample), 0f), Offset(x(sample), plot), hair)
                            }
                        }
                        // A missing value or a gap over GAP_MS starts a new run.
                        val runs = drawn.map { line ->
                            val parts = mutableListOf<MutableList<Offset>>()
                            var open: MutableList<Offset>? = null
                            var previousAt = 0L
                            for (sample in sight) {
                                val number = line.value(sample)
                                if (number == null || sample.at - previousAt > GAP_MS) open = null
                                if (number == null) continue
                                val run = open ?: mutableListOf<Offset>().also { parts.add(it) }
                                run.add(Offset(x(sample), y(line, number)))
                                open = run
                                previousAt = sample.at
                            }
                            line to parts
                        }
                        // [morph] 0 straight … 1 steps: each corner slides from its reading back to the previous
                        // reading's x, so a slanted segment turns into a riser and a level.
                        fun shape(points: List<Offset>, morph: Float, area: Boolean) = Path().apply {
                            val first = points.first()
                            if (area) {
                                moveTo(first.x, plot)
                                lineTo(first.x, first.y)
                            } else {
                                moveTo(first.x, first.y)
                            }
                            for (index in 1 until points.size) {
                                val to = points[index]
                                if (morph > 0f) lineTo(to.x + (points[index - 1].x - to.x) * morph, to.y)
                                lineTo(to.x, to.y)
                            }
                            if (area) {
                                lineTo(points.last().x, plot)
                                close()
                            }
                        }
                        val morph = stepped.value
                        val tint = filled.value
                        // Areas first, so no line ends up under another line's tint.
                        if (tint > 0f) for ((line, parts) in runs) {
                            if (!line.fillable) continue
                            for (points in parts) if (points.size > 1) drawPath(shape(points, morph, area = true), line.color.copy(alpha = FILL_ALPHA * tint))
                        }
                        val stroke = Stroke((LINE_WIDTH + (STEP_WIDTH - LINE_WIDTH) * morph).toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        for ((line, parts) in runs) {
                            for (points in parts) if (points.size > 1) drawPath(shape(points, morph, area = false), line.color, style = stroke)
                        }
                    }
                }
                if (reach <= 0f) {
                    moving()
                } else {
                    // Recorded once into a layer from the card's edge: drawn sharp over the chart, blurred under the
                    // labels (sampled a bit wider so the edge blends). The glass covers the plot height only.
                    // Own Density: DrawScope.record passes this scope as the layer's density, and reading it while
                    // recording (dp to px, text) recurses without end.
                    val own = Density(density, fontScale)
                    val whole = IntSize(ceil(reach + wide + reachRight).toInt(), ceil(high).toInt())
                    sharp.record(own, layoutDirection, whole) { translate(reach, 0f) { moving() } }
                    clipRect(0f, 0f, wide, high) { translate(-reach, 0f) { drawLayer(sharp) } }
                    // Time strip under the labels, starting below the bottom grid line so no sharp half-line shows.
                    clipRect(-reach, plot + hair, 0f, high) { translate(-reach, 0f) { drawLayer(sharp) } }
                    val blur = FROST_BLUR.toPx()
                    frost.renderEffect = GlassState.effect(blur, FROST_SATURATION)
                    frost.alpha = FROST_ALPHA
                    frost.clip = true
                    frost.record(own, layoutDirection, IntSize(ceil(reach + 2 * blur).toInt(), ceil(plot).toInt())) { drawLayer(sharp) }
                    val corner = CornerRadius(FROST_CORNER.toPx())
                    val pane = Path().apply {
                        addRoundRect(RoundRect(-reach, 0f, 0f, plot, topLeftCornerRadius = corner, bottomLeftCornerRadius = corner))
                    }
                    clipPath(pane) {
                        translate(-reach, 0f) { drawLayer(frost) }
                        drawRect(colors.background, Offset(-reach, 0f), Size(reach, plot), alpha = FROST_TINT)
                    }
                    // The same glass under the right labels, where [ahead] readings run in a log.
                    if (reachRight > 0f) {
                        val from = wide - 2 * blur
                        frostRight.renderEffect = frost.renderEffect
                        frostRight.alpha = FROST_ALPHA
                        frostRight.clip = true
                        frostRight.record(own, layoutDirection, IntSize(ceil(reachRight + 2 * blur).toInt(), ceil(plot).toInt())) {
                            translate(-(reach + from), 0f) { drawLayer(sharp) }
                        }
                        val paneRight = Path().apply {
                            addRoundRect(RoundRect(wide, 0f, edge, plot, topRightCornerRadius = corner, bottomRightCornerRadius = corner))
                        }
                        clipPath(paneRight) {
                            translate(from, 0f) { drawLayer(frostRight) }
                            drawRect(colors.background, Offset(wide, 0f), Size(reachRight, plot), alpha = FROST_TINT)
                        }
                    }
                }
                if (history.isEmpty()) return@Canvas
                // In a log, the moment's clock time goes under the cursor.
                if (ahead.isNotEmpty()) {
                    val label = measurer.measure(clock.format(Date(moment)), nowTick)
                    val at = (x(moment) - label.size.width / 2f).coerceIn(0f, maxOf(0f, wide - label.size.width))
                    drawText(label, topLeft = Offset(at, plot + TIME_GAP.toPx()))
                }
                val now = x(history.last())
                drawLine(cursor, Offset(now, 0f), Offset(now, plot), hair)
                // Held-reading marker; its time pill sits in the margin above the chart, clear of the finger.
                val shownHold = holding.value
                if (pointed != null && shownHold > 0f) {
                    val at = x(pointed)
                    drawLine(colors.foreground, Offset(at, 0f), Offset(at, plot), HELD_WIDTH.toPx(), alpha = 0.9f * shownHold)
                    val grow = 0.6f + 0.4f * shownHold
                    for (line in drawn) {
                        val number = line.value(pointed) ?: continue
                        val center = Offset(at, y(line, number))
                        drawCircle(colors.background, DOT_RING.toPx() * grow, center, alpha = shownHold)
                        drawCircle(line.color, DOT_RADIUS.toPx() * grow, center, alpha = shownHold)
                    }
                    val label = measurer.measure(clock.format(Date(pointed.at)), pill)
                    val pad = 6.dp.toPx()
                    val box = Size(label.size.width + 2 * pad, label.size.height + 2.dp.toPx())
                    val left = (at - box.width / 2f).coerceIn(0f, maxOf(0f, wide - box.width))
                    val top = -PILL_RISE.toPx() + (1f - shownHold) * PILL_SLIDE.toPx()
                    drawRoundRect(colors.foreground, Offset(left, top), box, CornerRadius(box.height / 2f), alpha = shownHold)
                    drawText(label, topLeft = Offset(left + pad, top + 1.dp.toPx()), alpha = shownHold)
                }
            }
            if (right != null) {
                Column(
                    Modifier.onSizeChanged { rightWide = it.width }.fillMaxHeight().padding(start = 6.dp, bottom = TIME_STRIP),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    for (label in right) Text(label, style = AppType.px10, color = colors.mutedForeground, maxLines = 1)
                }
            }
        }
        // Whole percents; shares that round to 0 are omitted.
        val averages = if (moment == null) emptyList() else summaries.mapNotNull { whole ->
            val values = averageShares(past, moment - span, whole.parts.map { it.second }) ?: return@mapNotNull null
            val said = whole.parts.zip(values) { (name, _), value -> name to value.roundToInt() }.filter { it.second > 0 }
            if (said.isEmpty()) null else whole.title to said
        }
        val valueStyle = AppType.px11.copy(fontWeight = FontWeight(700), fontFeatureSettings = "tnum")
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = if (averages.isEmpty()) 10.dp else 6.dp), verticalAlignment = Alignment.Top) {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (line in drawn) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(8.dp).background(line.color, CircleShape))
                        Text(line.name, style = AppType.px11, color = colors.foreground.copy(alpha = 0.85f))
                        // Minimum width keeps the legend from shifting as numbers change.
                        val number = read?.let(line.value)
                        Text(
                            number?.let { chartValue(it, line.digits) } ?: "—",
                            style = valueStyle,
                            color = if (number == null) colors.foreground.copy(alpha = 0.35f) else colors.foreground,
                            maxLines = 1,
                            modifier = Modifier.widthIn(min = VALUE_WIDTHS.getOrElse(line.digits) { VALUE_WIDTHS.last() }),
                        )
                    }
                }
            }
            if (zoom.picked > 0) Text(spanText(span), style = AppType.px11, color = colors.mutedForeground, modifier = Modifier.padding(start = 8.dp))
        }
        if (averages.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (summaryTitle != null) Text(summaryTitle, style = AppType.px11, color = colors.mutedForeground, maxLines = 1)
                // Faint name, bold percent, so the two figures do not run together.
                for ((title, said) in averages) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (title != null) Text(title, style = AppType.px11.copy(fontWeight = FontWeight(600)), color = colors.foreground, maxLines = 1)
                        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            for ((name, percent) in said) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(name, style = AppType.px11, color = colors.mutedForeground, maxLines = 1)
                                    Text("$percent %", style = AppType.px11.copy(fontWeight = FontWeight(700)), color = colors.foreground, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Height of the time strip under the plot, and the gap above its labels. */
private val TIME_STRIP = 16.dp
private val TIME_GAP = 2.dp

/** Held-reading marker: line width, dot radius and ring, and how far the time pill sits above the chart. */
private val HELD_WIDTH = 1.2.dp
private val DOT_RADIUS = 3.5.dp
private val DOT_RING = 5.dp
private val PILL_RISE = 10.dp

/** Marker fade in and out, ms, and the pill's slide distance. */
private const val HOLD_IN_MS = 160
private const val HOLD_OUT_MS = 220
private val PILL_SLIDE = 4.dp

/** Card padding beside the chart; with glass on the lines extend through it to the card's edge. */
private val CHART_SIDE = 10.dp

/** Glass under the labels: blur, saturation, opacity, page-colour tint (keeps labels readable) and corner radius. */
private val FROST_BLUR = 5.dp
private const val FROST_SATURATION = 1.5f
private const val FROST_ALPHA = 0.85f
private const val FROST_TINT = 0.3f
private val FROST_CORNER = 6.dp

/** Minimum legend value width by decimals: fits "−120", "−20.5", "149.10". */
private val VALUE_WIDTHS = listOf(26.dp, 30.dp, 38.dp)

/** Readings further apart than this are not joined by a line. */
private const val GAP_MS = 6_000L

/** Line widths; steps are thinner so a short step still shows its level. */
private val LINE_WIDTH = 1.6.dp
private val STEP_WIDTH = 1.2.dp

private const val FILL_ALPHA = 0.22f

/** Switching between straight lines and steps, fill on and off, and the span that follows them, ms. */
private const val LOOK_MS = 260

/** Chart colours, distinguishable on light and dark themes. */
internal object ChartColors {
    val blue = Color(0xFF2B8CD6)
    val cyan = Color(0xFF12B5CB)
    val red = Color(0xFFE5484D)
    val rose = Color(0xFFF0578F)
    val amber = Color(0xFFF59E0B)
    val orange = Color(0xFFF97316)
    val violet = Color(0xFF8B5CF6)
    val green = Color(0xFF22A06B)
}
