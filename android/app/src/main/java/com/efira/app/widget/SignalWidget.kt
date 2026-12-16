package com.efira.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import android.widget.RemoteViews
import com.efira.app.R
import com.efira.app.modem.Rat
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Level chart widget for the last half hour (SignalChart). The chart is a bitmap drawn for the widget size, redrawn at
 * each [ModemWidgets] chart step while the modem is read, and at once on a cell change.
 */
class SignalWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = ModemWidgets.refresh(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = ModemWidgets.refresh(context)

    internal companion object {
        /** Card padding plus the line above the chart, dp; the rest is the chart. */
        private const val SIDES_DP = 24f
        private const val ABOVE_DP = 58f

        /** Maximum chart pixels (about 1 MB): a big widget's chart is drawn coarser rather than sent larger. */
        private const val MAX_PIXELS = 250_000f

        fun push(context: Context, view: ServingView?, points: List<SignalPoint>, live: Boolean) {
            val ids = WidgetKit.ids(context, SignalWidget::class.java).takeIf { it.isNotEmpty() } ?: return
            val manager = AppWidgetManager.getInstance(context)
            for (id in ids) runCatching {
                val options = manager.getAppWidgetOptions(id)
                val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).toFloat()
                val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).toFloat()
                manager.updateAppWidget(id, draw(context, width, height, view, points, live))
            }
        }

        /**
         * The widget's views at [width] × [height] dp, optionally with [points] instead of the chart's, for debug
         * snapshots (WidgetSnapshots).
         */
        internal fun views(context: Context, width: Float, height: Float, points: List<SignalPoint>? = null): RemoteViews =
            draw(context, width, height, ModemWidgets.cellNow(context), points ?: ModemWidgets.signalNow(context), ModemWidgets.live)

        private fun draw(context: Context, width: Float, height: Float, view: ServingView?, points: List<SignalPoint>, live: Boolean): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_signal)
            WidgetKit.taps(context, views, live)
            val shown = view?.takeIf { live || it.none == null }
            val rat = shown?.rat ?: points.lastOrNull { it.rat != null }?.rat ?: Rat.LTE
            val legends = WidgetKit.legends(context, shown?.slot ?: 0)
            views.setTextViewText(R.id.signal_band, shown?.band ?: WidgetKit.levelName(rat))
            views.setTextViewText(R.id.signal_mode, when {
                shown == null -> ""
                live -> shown.mode ?: rat.label
                else -> WidgetKit.time(context, shown.at)
            })
            val level = shown?.takeIf { it.none == null }?.level
            WidgetKit.level(views, R.id.signal_level_bar, R.id.signal_level, legends, WidgetKit.levelOf(rat), rat, level, !live)
            val values = points.mapNotNull { it.level }
            views.setTextViewText(R.id.signal_range, if (values.size < 2) "" else "${WidgetKit.number(values.min())} … ${WidgetKit.number(values.max())}")

            val status = when {
                values.isNotEmpty() -> null
                shown?.none != null -> context.getString(shown.none.text)
                else -> context.getString(if (live) R.string.widget_reading else R.string.widget_not_reading)
            }
            WidgetKit.status(views, status)
            if (status != null) return views
            // Chart at the widget's size, as fine as the screen allows up to MAX_PIXELS.
            val chartW = max(width - SIDES_DP, 40f)
            val chartH = max(height - ABOVE_DP, 24f)
            val density = context.resources.displayMetrics.density
            val scale = minOf(density, sqrt(MAX_PIXELS / (chartW * chartH)))
            val end = if (live) System.currentTimeMillis() else points.last().at
            val font = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, R.font.nunito_sans_500) }.getOrNull()
            val chart = SignalChart.draw(points, end, (chartW * scale).roundToInt(), (chartH * scale).roundToInt(), scale, legends, font)
            views.setImageViewBitmap(R.id.widget_data, chart)
            return views
        }
    }
}
