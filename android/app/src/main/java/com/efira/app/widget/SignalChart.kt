package com.efira.app.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import androidx.compose.ui.graphics.toArgb
import com.efira.app.modem.Rat
import com.efira.app.ui.modem.LegendKey
import com.efira.app.ui.modem.Legends
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** A level chart point: the level (null: no service), and the cell ("LTE:1500:97"). */
internal class SignalPoint(val at: Long, val level: Double?, val rat: Rat?, val band: String?, val cell: String?)

/**
 * The serving cell's level over the last [WINDOW_MS] for the level chart, at most one point per second (root sources
 * may read faster); older points are dropped. Stored as JSON with the widgets' last reading.
 */
internal class SignalTrace {
    private val points = ArrayDeque<SignalPoint>()

    /** The SIM the points belong to; a different SIM restarts the half hour. */
    private var slot = -1

    /** Adds [view]; true if the phone changed cell (or regained service on one) since the last point. */
    @Synchronized
    fun add(view: ServingView): Boolean {
        if (view.none == NoCell.READING) return false
        if (view.none == null && view.slot >= 0 && view.slot != slot) {
            if (slot >= 0) points.clear()
            slot = view.slot
        }
        val point = if (view.none == null) {
            SignalPoint(view.at, view.level?.takeIf { it.isFinite() }, view.rat, view.band, listOfNotNull(view.rat?.name, view.arfcn, view.pci).joinToString(":"))
        } else {
            SignalPoint(view.at, null, null, null, null)
        }
        val last = points.lastOrNull()
        if (last != null && point.at <= last.at) return false
        val changed = last?.cell != point.cell && point.cell != null
        // One point per second: a reading in the same clock second and cell replaces the last point. (Compared with
        // the replaced point's own time instead, readings every 500 ms would replace it forever and keep nothing.)
        if (last != null && point.at / STEP_MS == last.at / STEP_MS && last.cell == point.cell) points.removeLast()
        points.addLast(point)
        while (points.first().at < point.at - WINDOW_MS) points.removeFirst()
        return changed && last != null
    }

    @Synchronized
    fun points(): List<SignalPoint> = points.toList()

    @Synchronized
    fun toJson(): String = JSONObject().put("slot", slot).put("points", JSONArray().apply {
        for (point in points) put(JSONArray().put(point.at).put(point.level ?: JSONObject.NULL).put(point.rat?.name.orNull()).put(point.band.orNull()).put(point.cell.orNull()))
    }).toString()

    companion object {
        /** How far back the chart goes. */
        const val WINDOW_MS = 30 * 60_000L

        /** Readings of one cell within the same clock step become one point, the newest. */
        private const val STEP_MS = 1_000L

        fun fromJson(json: String): SignalTrace = SignalTrace().apply {
            val kept = runCatching { JSONObject(json) }.getOrNull()
            slot = kept?.optInt("slot", -1) ?: -1
            val list = kept?.optJSONArray("points") ?: return@apply
            for (index in 0 until list.length()) {
                val item = list.optJSONArray(index) ?: continue
                fun text(at: Int) = item.opt(at)?.takeIf { it is String }?.toString()
                val rat = text(2)?.let { runCatching { Rat.valueOf(it) }.getOrNull() }
                points.addLast(SignalPoint(item.optLong(0), item.optDouble(1).takeIf { it.isFinite() }, rat, text(3), text(4)))
            }
        }

        private fun String?.orNull(): Any = this ?: JSONObject.NULL
    }
}

/** Draws the level chart bitmap, coloured by the modem legend, on a transparent background for the widget card. */
internal object SignalChart {
    /** A gap longer than this between two readings breaks the line (the modem was not read, or no service). */
    private const val GAP_MS = 20_000L

    /** Mid greys readable on both light and dark cards. */
    private const val MARK = 0xFF8A949A.toInt()
    private const val GRID = 0x40808A90

    fun draw(points: List<SignalPoint>, end: Long, width: Int, height: Int, scale: Float, legends: Legends, font: android.graphics.Typeface? = null): Bitmap {
        val bitmap = Bitmap.createBitmap(max(width, 1), max(height, 1), Bitmap.Config.ARGB_8888)
        val values = points.mapNotNull { it.level }
        if (values.isEmpty()) return bitmap
        val canvas = Canvas(bitmap)
        val start = end - SignalTrace.WINDOW_MS
        val pad = 3 * scale
        // The app's Nunito Sans medium, as in the widget text ([font]).
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MARK
            textSize = 9.5f * scale
            font?.let { typeface = it }
        }
        // Level marks in their own strip on the left; times under the chart if it is tall enough.
        val left = 24 * scale
        val times = height / scale >= 70
        val bottom = height - if (times) 12 * scale else 0f
        // Scale: the seen levels plus a margin, rounded to tens, at least 30 dB.
        var low = floor((values.min() - 3) / 10) * 10
        var high = ceil((values.max() + 3) / 10) * 10
        if (high - low < 30) {
            val middle = (high + low) / 2
            low = floor((middle - 15) / 10) * 10
            high = low + 30
        }
        fun x(at: Long) = left + (at - start).toFloat() / SignalTrace.WINDOW_MS * (width - left)
        fun y(value: Double) = (pad + (high - value) / (high - low) * (bottom - 2 * pad)).toFloat()

        // Faint bands of the legend ranges for the newest reading's technology.
        val rat = points.lastOrNull { it.level != null && it.rat != null }?.rat ?: Rat.LTE
        val level = WidgetKit.levelOf(rat)
        val legend = legends.of(LegendKey.of(level, rat))
        val fill = Paint()
        for (index in legend.colors.indices) {
            val upper = minOf(legend.bounds[index], high)
            val lower = maxOf(legend.bounds[index + 1], low)
            if (upper <= lower) continue
            fill.color = (legend.colors[index].toArgb() and 0x00FFFFFF) or 0x24000000
            canvas.drawRect(left, y(upper), width.toFloat(), y(lower), fill)
        }

        // Level marks every 10 dB, or 20 or 30 on a short chart, labelled beside their lines.
        val grid = Paint().apply { color = GRID; strokeWidth = max(1f, scale * 0.75f) }
        val step = listOf(10, 20, 30, 50).firstOrNull { it / (high - low) * (bottom - 2 * pad) >= 15 * scale } ?: 50
        val marks = Paint(text).apply { textAlign = Paint.Align.RIGHT }
        var mark = ceil((low + 1) / step) * step
        while (mark < high) {
            val at = y(mark)
            canvas.drawLine(left, at, width.toFloat(), at, grid)
            canvas.drawText(WidgetKit.number(mark).orEmpty(), left - 4 * scale, at + 3 * scale, marks)
            mark += step
        }
        if (times) {
            val under = height - 2 * scale
            canvas.drawText("−30 min", left, under, text)
            canvas.drawText("−15", x(start + SignalTrace.WINDOW_MS / 2), under, Paint(text).apply { textAlign = Paint.Align.CENTER })
            canvas.drawText("now", width.toFloat(), under, Paint(text).apply { textAlign = Paint.Align.RIGHT })
        }

        // Cell changes: a dashed line, labelled with the new band if it changed.
        val handover = Paint().apply {
            color = MARK
            alpha = 0x90
            strokeWidth = max(1f, scale)
            pathEffect = DashPathEffect(floatArrayOf(3 * scale, 3 * scale), 0f)
        }
        val band = Paint(text).apply { textAlign = Paint.Align.CENTER }
        var lastCell: SignalPoint? = null
        for (point in points) {
            if (point.cell == null || point.at < start) continue
            val before = lastCell
            if (before != null && before.cell != point.cell) {
                val at = x(point.at)
                canvas.drawLine(at, 0f, at, bottom, handover)
                if (before.band != point.band && point.band != null) {
                    canvas.drawText(point.band, at.coerceIn(left + 10 * scale, width - 10 * scale), 9 * scale, band)
                }
            }
            lastCell = point
        }

        // The level line, each step in the colour of its end value.
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * scale
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        fun colour(point: SignalPoint): Int =
            WidgetKit.color(legends, WidgetKit.levelOf(point.rat ?: rat), point.rat ?: rat, point.level) ?: MARK
        for (index in points.indices) {
            val point = points[index]
            val value = point.level ?: continue
            if (point.at < start) continue
            val before = points.getOrNull(index - 1)?.takeIf { it.level != null && point.at - it.at <= GAP_MS }
            val after = points.getOrNull(index + 1)?.takeIf { it.level != null && it.at - point.at <= GAP_MS }
            if (before != null) {
                line.color = colour(point)
                canvas.drawLine(x(before.at), y(before.level!!), x(point.at), y(value), line)
            } else if (after == null) {
                dot.color = colour(point)
                canvas.drawCircle(x(point.at), y(value), 1.5f * scale, dot)
            }
        }
        points.lastOrNull { it.level != null }?.let { newest ->
            dot.color = colour(newest)
            canvas.drawCircle(x(newest.at), y(newest.level!!), 3.5f * scale, dot)
        }
        return bitmap
    }
}
