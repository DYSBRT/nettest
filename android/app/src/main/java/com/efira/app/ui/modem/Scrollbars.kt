package com.efira.app.ui.modem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.efira.app.ui.components.longScreenshotTaken
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Scrollbar width; thicker while dragged, inset by [BAR_INSET], grabbable within [BAR_GRAB] of the edge. */
internal val BAR = 4.dp
internal val BAR_DRAGGED = 7.dp
internal val BAR_INSET = 3.dp
internal val BAR_GRAB = 28.dp
internal val THUMB_MIN = 32.dp

/** How long a list's scrollbar stays visible after scrolling stops. */
private const val LIST_BAR_SHOWN_MS = 1500L

/** Thumb start and length, the track's start and length, and the maximum scroll. */
internal class Thumb(val start: Float, val length: Float, val trackStart: Float, val track: Float, val max: Float)

/**
 * Scrollbar for a long lazy list, positioned in rows of the visible rows' average height. Shown while scrolling and
 * briefly after; dragging it near the thumb jumps the list. The track stays within the list's content padding.
 * Not drawn during a long screenshot, which would otherwise show it once per captured screen.
 */
@Composable
internal fun Modifier.listScrollbar(list: LazyListState): Modifier {
    val colors = appColors
    var dragging by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    val scrolling = list.isScrollInProgress
    val captured = longScreenshotTaken()
    LaunchedEffect(scrolling, dragging, captured) {
        if ((scrolling && !captured) || dragging) {
            shown = true
        } else {
            delay(LIST_BAR_SHOWN_MS)
            shown = false
        }
    }
    val alpha = animateFloatAsState(if (shown) 1f else 0f, tween(if (shown) 120 else 400), label = "list-scrollbar")
    return this
        .pointerInput(list) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (alpha.value < 0.5f) return@awaitEachGesture
                val slack = 8.dp.toPx()
                val at = down.position
                val taken = listThumb(list, size.height.toFloat(), THUMB_MIN.toPx(), BAR_INSET.toPx())
                    ?.takeIf { at.x >= size.width - BAR_GRAB.toPx() && at.y in it.start - slack..it.start + it.length + slack }
                    ?: return@awaitEachGesture
                // Row height fixed at drag start, so the thumb tracks the finger evenly.
                val row = averageRow(list) ?: return@awaitEachGesture
                val total = list.layoutInfo.totalItemsCount
                down.consume()
                dragging = true
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        event.changes.forEach { it.consume() }
                        if (!change.pressed) break
                        val fraction = ((taken.start + change.position.y - at.y - taken.trackStart) / (taken.track - taken.length).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        val target = fraction * taken.max
                        val index = (target / row).toInt().coerceIn(0, (total - 1).coerceAtLeast(0))
                        list.requestScrollToItem(index, (target - index * row).roundToInt().coerceAtLeast(0))
                    }
                } finally {
                    dragging = false
                }
            }
        }
        .drawWithContent {
            drawContent()
            val shownBy = alpha.value
            if (shownBy <= 0f || captured) return@drawWithContent
            val inset = BAR_INSET.toPx()
            listThumb(list, size.height, THUMB_MIN.toPx(), inset)?.let {
                val w = (if (dragging) BAR_DRAGGED else BAR).toPx()
                val color = colors.foreground.copy(alpha = (if (dragging) 0.55f else 0.32f) * shownBy)
                drawRoundRect(color, Offset(size.width - inset - w, it.start), Size(w, it.length), CornerRadius(w / 2))
            }
        }
}

/** Average height of the visible rows; null when none are visible. */
private fun averageRow(list: LazyListState): Float? {
    val rows = list.layoutInfo.visibleItemsInfo
    return if (rows.isEmpty()) null else rows.sumOf { it.size }.toFloat() / rows.size
}

/** The list's thumb, taking every row as [averageRow] high; null when everything fits. */
private fun listThumb(list: LazyListState, height: Float, minLength: Float, inset: Float): Thumb? {
    if (!list.canScrollForward && !list.canScrollBackward) return null
    val info = list.layoutInfo
    val row = averageRow(list) ?: return null
    val trackStart = info.beforeContentPadding + inset
    val track = height - info.afterContentPadding - inset - trackStart
    if (track <= 0f) return null
    val content = info.totalItemsCount * row + info.beforeContentPadding + info.afterContentPadding
    val max = (content - height).coerceAtLeast(1f)
    val scrolled = list.firstVisibleItemIndex * row + list.firstVisibleItemScrollOffset
    // Pin the ends exactly: row heights differ, so the estimate may not reach them.
    val fraction = when {
        !list.canScrollBackward -> 0f
        !list.canScrollForward -> 1f
        else -> (scrolled / max).coerceIn(0f, 1f)
    }
    val length = (track * height / content).coerceIn(minLength.coerceAtMost(track), track)
    return Thumb(trackStart + (track - length) * fraction, length, trackStart, track, max)
}
