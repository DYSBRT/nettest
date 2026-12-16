package com.efira.app.ui.modem

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlin.math.roundToInt

/** Text zoom range: from a whole structure on screen to a few fields per line. */
internal const val MESSAGE_ZOOM_MIN = 0.5f
internal const val MESSAGE_ZOOM_MAX = 3f

/** Matches beyond this aren't highlighted: searching "0" in UE capabilities would find tens of thousands. */
private const val MATCHES_MAX = 5000

/**
 * A line of message text: fields or bytes in monospace, or a section heading (the bytes). [flat]: a line without
 * nesting (SIP: one header per line), which wraps whenever it is wider than the window.
 */
internal class DocLine(val text: String, val heading: Boolean = false, val flat: Boolean = false)

/** A match of the query: the line and the character range within it. */
internal class TextMatch(val line: Int, val start: Int, val end: Int)

/** Case-insensitive matches of [query] in the lines (not headings), up to [MATCHES_MAX]. */
internal fun findMatches(lines: List<DocLine>, query: String): List<TextMatch> {
    if (query.isEmpty()) return emptyList()
    val found = ArrayList<TextMatch>()
    lines.forEachIndexed { index, line ->
        if (line.heading) return@forEachIndexed
        var from = line.text.indexOf(query, ignoreCase = true)
        while (from >= 0) {
            found += TextMatch(index, from, from + query.length)
            if (found.size >= MATCHES_MAX) return found
            from = line.text.indexOf(query, from + query.length, ignoreCase = true)
        }
    }
    return found
}

private val PAD = 10.dp
private val BASE_SIZE = 12.sp
private val BASE_LINE = 16.sp

/**
 * Row height at [zoom] in whole pixels. Every line is one row (a wrapped one several), so a text position is a row plus
 * a fraction.
 */
private fun Density.lineHeight(zoom: Float): Int = (BASE_LINE * zoom).roundToPx().coerceAtLeast(1)

/** The monospace style for fields and bytes at [zoom]. */
private fun monoAt(zoom: Float): TextStyle = AppType.monoSm.copy(fontWeight = FontWeight(400), fontSize = BASE_SIZE * zoom, lineHeight = BASE_LINE * zoom)

/**
 * Values longer than this wrap (over two windows at default zoom: the hex of a NAS message or a warning's segment).
 * Lines long only through indentation (UE capabilities nest 60 spaces deep) keep scrolling sideways.
 */
private const val WRAP_FROM = 100

/**
 * Whether [line] wraps: a [DocLine.flat] one always (a fitting one stays one row; SIP text never scrolls sideways, so
 * its lines stay aligned with the wrapped long headers), others when the value (after " : ", or the whole line without
 * one) is longer than [WRAP_FROM].
 */
private fun wraps(line: DocLine): Boolean {
    if (line.heading) return false
    if (line.flat) return true
    if (line.text.length <= WRAP_FROM) return false
    val split = line.text.indexOf(" : ")
    val value = if (split < 0) line.text.trimStart().length else line.text.length - split - 3
    return value > WRAP_FROM
}

/**
 * Style for wrapped lines: [style] with each row exactly [lineHeight] px and glyphs centred as in a one-row line;
 * greedy breaks, so the key stays on its row and the value continues on the next.
 */
private fun Density.wrapStyle(style: TextStyle, lineHeight: Int): TextStyle = style.copy(
    // Just under the whole pixel: the platform rounds row height up.
    lineHeight = (lineHeight - 0.05f).toSp(),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    lineBreak = LineBreak.Simple,
)

/** Each line's first row from the top: one row per line, more for wrapped ones ([before] null: nothing wraps). */
private class Rows(private val before: IntArray?, private val count: Int) {
    fun start(index: Int): Int = before?.get(index.coerceIn(0, count)) ?: index.coerceIn(0, count)
    fun rows(index: Int): Int = start(index + 1) - start(index)
    val total: Int get() = start(count)

    /** The line containing [row]. */
    fun lineAt(row: Int): Int {
        if (count == 0) return 0
        val before = before ?: return row.coerceIn(0, count - 1)
        var low = 0
        var high = count - 1
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (before[middle] <= row) low = middle else high = middle - 1
        }
        return low
    }
}

/**
 * Row counts of [lines] per zoom, wrapped lines measured at the window [width]. The last few zooms are cached, so a
 * pinch measures each step once (gesture and drawing ask for the same).
 */
private class RowCounter(private val lines: List<DocLine>, private val width: Int, private val measurer: TextMeasurer, private val density: Density) {
    private val wrapped = lines.indices.filter { wraps(lines[it]) }
    private val known = LinkedHashMap<Float, Rows>()

    fun wraps(index: Int): Boolean = wrapped.isNotEmpty() && wrapped.binarySearch(index) >= 0

    fun at(zoom: Float): Rows {
        if (wrapped.isEmpty()) return Rows(null, lines.size)
        known[zoom]?.let { return it }
        val wrapStyle = density.wrapStyle(monoAt(zoom), density.lineHeight(zoom))
        val counts = HashMap<Int, Int>()
        for (index in wrapped) counts[index] = measure(lines[index].text, wrapStyle).lineCount
        val before = IntArray(lines.size + 1)
        for (index in lines.indices) before[index + 1] = before[index] + (counts[index] ?: 1)
        return Rows(before, lines.size).also {
            if (known.size >= 4) known.remove(known.keys.first())
            known[zoom] = it
        }
    }

    fun measure(text: String, wrapStyle: TextStyle) =
        measurer.measure(text, wrapStyle, softWrap = true, constraints = Constraints(maxWidth = width.coerceAtLeast(1)))
}

/** The line and pixel offset into it at [target] px from the text top, for scrolling the list there. */
private fun Rows.place(target: Float, lineHeight: Int): Pair<Int, Int> {
    val index = lineAt((target / lineHeight).toInt().coerceAtLeast(0))
    return index to (target - start(index) * lineHeight).roundToInt().coerceAtLeast(0)
}

/**
 * A message's text, laid out lazily line by line (UE capabilities run to thousands), scrollable both ways with
 * draggable scrollbars, pinch-zoomed about the centroid, with matches highlighted ([current] brighter, scrolled into
 * view when it or [reveal] changes) and multi-line selection on long press.
 *
 * Lines with long values ([wraps]) wrap at the window width, the value continuing from the left edge, and stay put on
 * sideways scroll; copied, they come out without the breaks. SIP lines ([DocLine.flat]) all wrap where they don't fit,
 * so SIP text never scrolls sideways (its bytes may).
 */
@Composable
internal fun MessageText(
    lines: List<DocLine>,
    zoom: Float,
    onZoom: (Float) -> Unit,
    matches: List<TextMatch>,
    current: Int,
    reveal: Int,
    modifier: Modifier = Modifier,
) {
    val colors = appColors
    val density = LocalDensity.current
    val keep by rememberUpdatedState(onZoom)
    val measurer = rememberTextMeasurer()
    val list = rememberLazyListState()
    // Zoom while the fingers are down; [onZoom] persists it when they lift.
    var live by remember { mutableFloatStateOf(zoom) }
    var scrollX by remember { mutableFloatStateOf(0f) }
    // The scrollbar being dragged, if any.
    var dragging by remember { mutableStateOf<Orientation?>(null) }
    val style = monoAt(live)
    val headingStyle = AppType.xs.copy(fontSize = BASE_SIZE * live, lineHeight = BASE_LINE * live)
    val lineHeight = density.lineHeight(live)
    val wrapStyle = density.wrapStyle(style, lineHeight)
    val pad = with(density) { PAD.roundToPx() }
    // Text width from the longest lines, measured (monospace, but non-Latin glyphs may differ); wrapped lines take the
    // window width.
    val longest = remember(lines) { lines.filter { !it.heading && !wraps(it) }.sortedByDescending { it.text.length }.take(3).map { it.text } }
    val textWidth = remember(longest, style) { longest.maxOfOrNull { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width } ?: 0 }
    val byLine = remember(matches) { matches.indices.groupBy { matches[it].line } }
    val other = SpanStyle(background = colors.amber.copy(alpha = if (colors.isDark) 0.38f else 0.32f))
    val chosen = SpanStyle(background = colors.amber, color = Color.Black)

    BoxWithConstraints(modifier.fillMaxWidth().clipToBounds().background(colors.foreground.copy(alpha = 0.05f), RoundedCornerShape(10.dp))) {
        val viewport = constraints.maxWidth
        val wrapWidth = (viewport - 2 * pad).coerceAtLeast(1)
        // Lines change once the fields are decoded (bytes come first), so gestures and drawing read them fresh.
        val rowCounter by rememberUpdatedState(remember(lines, wrapWidth, measurer, density) { RowCounter(lines, wrapWidth, measurer, density) })
        val rows = rowCounter.at(live)
        val maxScrollX = (textWidth + 2 * pad - viewport).coerceAtLeast(0).toFloat()
        val maxX by rememberUpdatedState(maxScrollX)
        val widthAtOne by rememberUpdatedState(if (live > 0f) textWidth / live else 0f)
        LaunchedEffect(maxScrollX) { if (scrollX > maxScrollX) scrollX = maxScrollX }
        val horizontal = rememberScrollableState { delta ->
            val before = scrollX
            scrollX = (before - delta).coerceIn(0f, maxX)
            before - scrollX
        }

        // Pinch: the text scales about the centroid. Vertically by the whole-pixel row height (in a wrapped line, the
        // same share of it, as its row count changes); horizontally by the zoom (widths scale with font size).
        fun zoomBy(factor: Float, centroid: Offset) {
            val old = live
            val new = (old * factor).coerceIn(MESSAGE_ZOOM_MIN, MESSAGE_ZOOM_MAX)
            if (new == old) return
            val oldLine = density.lineHeight(old)
            val newLine = density.lineHeight(new)
            val oldRows = rowCounter.at(old)
            val newRows = rowCounter.at(new)
            val scrolled = oldRows.start(list.firstVisibleItemIndex) * oldLine + list.firstVisibleItemScrollOffset
            val at = (scrolled + centroid.y - pad) / oldLine
            val inside = at.coerceIn(0f, oldRows.total.toFloat())
            val line = oldRows.lineAt(inside.toInt())
            val into = ((inside - oldRows.start(line)) / oldRows.rows(line).coerceAtLeast(1)).coerceIn(0f, 1f)
            val newAt = newRows.start(line) + into * newRows.rows(line) + (at - inside)
            val target = (pad + newAt * newLine - centroid.y).coerceAtLeast(0f)
            val (index, offset) = newRows.place(target, newLine)
            list.requestScrollToItem(index, offset)
            val column = (scrollX + centroid.x - pad) / old
            val newMax = (widthAtOne * new + 2 * pad - viewport).coerceAtLeast(0f)
            scrollX = (pad + column * new - centroid.x).coerceIn(0f, newMax)
            live = new
        }

        // Scrollbars, read where drawn and dragged so scrolling doesn't recompose. Vertical: the window over all lines,
        // positioned by the first visible line; horizontal: over the longest line.
        val bar = with(density) { BAR.toPx() }
        val inset = with(density) { BAR_INSET.toPx() }
        val thumbMin = with(density) { THUMB_MIN.toPx() }
        val corner = inset + with(density) { BAR_DRAGGED.toPx() }
        fun thumb(view: Float, content: Float, scrolled: Float, trackEnd: Float): Thumb? {
            val max = content - view
            val track = trackEnd - inset
            if (max <= 0f || track <= 0f) return null
            val length = (track * view / content).coerceIn(thumbMin.coerceAtMost(track), track)
            return Thumb(inset + (track - length) * (scrolled / max).coerceIn(0f, 1f), length, inset, track, max)
        }
        fun downThumb(height: Float): Thumb? {
            val line = density.lineHeight(live)
            val across = maxX > 0f
            val now = rowCounter.at(live)
            return thumb(height, now.total * line + 2f * pad, (now.start(list.firstVisibleItemIndex) * line + list.firstVisibleItemScrollOffset).toFloat(), height - inset - if (across) corner else 0f)
        }
        fun acrossThumb(width: Float, height: Float): Thumb? {
            val down = rowCounter.at(live).total * density.lineHeight(live) + 2f * pad > height
            return thumb(width, maxX + width, scrollX, width - inset - if (down) corner else 0f)
        }

        val gestures = Modifier
            // Grabbing a thumb (near it, not only on it) scrolls the text to the drag position.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val width = size.width.toFloat()
                    val height = size.height.toFloat()
                    val grab = BAR_GRAB.toPx()
                    val slack = 8.dp.toPx()
                    val at = down.position
                    val vertical = downThumb(height)?.takeIf { at.x >= width - grab && at.y in it.start - slack..it.start + it.length + slack }
                    val horizontal = if (vertical != null) null else acrossThumb(width, height)?.takeIf { at.y >= height - grab && at.x in it.start - slack..it.start + it.length + slack }
                    val taken = vertical ?: horizontal ?: return@awaitEachGesture
                    val axis = if (vertical != null) Orientation.Vertical else Orientation.Horizontal
                    down.consume()
                    dragging = axis
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            event.changes.forEach { it.consume() }
                            if (!change.pressed) break
                            val now = (if (axis == Orientation.Vertical) downThumb(height) else acrossThumb(width, height)) ?: break
                            val moved = if (axis == Orientation.Vertical) change.position.y - at.y else change.position.x - at.x
                            val fraction = ((taken.start + moved - now.trackStart) / (now.track - now.length).coerceAtLeast(1f)).coerceIn(0f, 1f)
                            val target = fraction * now.max
                            if (axis == Orientation.Vertical) {
                                val (index, offset) = rowCounter.at(live).place(target, density.lineHeight(live))
                                list.requestScrollToItem(index, offset)
                            } else {
                                scrollX = target
                            }
                        }
                    } finally {
                        dragging = null
                    }
                }
            }
            .pointerInput(viewport) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var pinched = false
                    do {
                        // Observed before the lists scroll (Initial pass): with two fingers down they don't.
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            val factor = event.calculateZoom()
                            if (factor != 1f) zoomBy(factor, event.calculateCentroid(useCurrent = true))
                            pinched = true
                        }
                        // Up to the last lift: a drag node picks up the finger left after a pinch and jumps by the
                        // distance moved since the first down (as in chartZoom).
                        if (pinched) event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    if (pinched) keep(live)
                }
            }
            .scrollable(horizontal, Orientation.Horizontal)
            .drawWithContent {
                drawContent()
                val held = dragging
                fun color(axis: Orientation) = colors.foreground.copy(alpha = if (held == axis) 0.55f else 0.28f)
                downThumb(size.height)?.let {
                    val w = if (held == Orientation.Vertical) BAR_DRAGGED.toPx() else bar
                    drawRoundRect(color(Orientation.Vertical), Offset(size.width - inset - w, it.start), Size(w, it.length), CornerRadius(w / 2))
                }
                acrossThumb(size.width, size.height)?.let {
                    val h = if (held == Orientation.Horizontal) BAR_DRAGGED.toPx() else bar
                    drawRoundRect(color(Orientation.Horizontal), Offset(it.start, size.height - inset - h), Size(it.length, h), CornerRadius(h / 2))
                }
            }

        // Long press selects (handles extend it across lines). Copied lines keep their breaks; a wrapped line is one
        // text, so it comes out without its visual breaks.
        SelectionContainer {
            LazyColumn(gestures.fillMaxWidth(), state = list, contentPadding = PaddingValues(vertical = PAD)) {
                items(lines.size) { index ->
                    val line = lines[index]
                    val wrapped = rowCounter.wraps(index)
                    val marks = byLine[index]
                    val text = if (marks == null) AnnotatedString(line.text) else buildAnnotatedString {
                        append(line.text)
                        for (k in marks) addStyle(if (k == current) chosen else other, matches[k].start, matches[k].end)
                    }
                    Text(
                        text,
                        style = when {
                            line.heading -> headingStyle
                            wrapped -> wrapStyle
                            else -> style
                        },
                        color = if (line.heading) colors.mutedForeground else colors.foreground,
                        softWrap = wrapped,
                        maxLines = if (wrapped) Int.MAX_VALUE else 1,
                        modifier = Modifier.layout { measurable, constraints ->
                            if (wrapped) {
                                // Window-wide, one line height per row; doesn't move sideways.
                                val placeable = measurable.measure(Constraints(maxWidth = wrapWidth, maxHeight = constraints.maxHeight))
                                val height = rows.rows(index) * lineHeight
                                layout(constraints.maxWidth, height) { placeable.place(pad, (height - placeable.height) / 2) }
                            } else {
                                // Line-wide; drawn shifted by the horizontal scroll (read here: no recomposition).
                                val placeable = measurable.measure(Constraints(maxHeight = constraints.maxHeight))
                                layout(constraints.maxWidth, lineHeight) {
                                    val shift = if (line.heading) 0 else scrollX.coerceIn(0f, maxX).roundToInt()
                                    placeable.place(pad - shift, (lineHeight - placeable.height) / 2)
                                }
                            }
                        },
                    )
                }
            }
        }

        // Bring the current match into view: its row near the middle if not fully visible, and sideways if off screen
        // (a wrapped line always fits across).
        val currentStyle by rememberUpdatedState(style)
        val currentWrap by rememberUpdatedState(wrapStyle)
        val currentLine by rememberUpdatedState(lineHeight)
        LaunchedEffect(matches, current, reveal) {
            val match = matches.getOrNull(current) ?: return@LaunchedEffect
            val text = lines.getOrNull(match.line)?.text ?: return@LaunchedEffect
            val counter = rowCounter
            val wrapped = counter.wraps(match.line)
            val row = if (wrapped) counter.measure(text, currentWrap).getLineForOffset(match.start) else 0
            val info = list.layoutInfo
            val height = info.viewportSize.height
            val top = info.visibleItemsInfo.firstOrNull { it.index == match.line }?.let { it.offset + row * currentLine }
            if (top == null || top < 0 || top + currentLine > height) {
                val goal = (counter.at(live).start(match.line) + row) * currentLine - (height / 2 - currentLine / 2)
                val (index, offset) = counter.at(live).place(goal.coerceAtLeast(0).toFloat(), currentLine)
                list.animateScrollToItem(index, offset)
            }
            if (wrapped) return@LaunchedEffect
            val from = measurer.measure(text.substring(0, match.start), currentStyle, softWrap = false, maxLines = 1).size.width.toFloat()
            val to = measurer.measure(text.substring(0, match.end), currentStyle, softWrap = false, maxLines = 1).size.width.toFloat()
            if (from < scrollX || to > scrollX + viewport - 2 * pad) {
                val goal = (from - viewport / 4f).coerceIn(0f, maxX)
                animate(scrollX, goal) { value, _ -> scrollX = value }
            }
        }
    }
}
