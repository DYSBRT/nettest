package com.efira.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import com.efira.app.R
import com.efira.app.modem.ModemService
import com.efira.app.speedtest.Failure
import com.efira.app.speedtest.Phase
import com.efira.app.speedtest.SpeedResult
import com.efira.app.speedtest.SpeedUnit
import com.efira.app.speedtest.TestCell
import com.efira.app.ui.speedtest.speedText

/**
 * Speed test widget: the last result and its cell, a running test's progress, start and stop, and earlier tests where
 * there is room. A test started here reads the modem meanwhile, as an in-app test does, so the result carries its cell.
 */
class SpeedWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = ModemWidgets.refresh(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = ModemWidgets.refresh(context)

    /** A test result for the widget. [cell]: "Vodafone · B3+B7 · PCI 97". */
    internal class Result(val at: Long, val downBps: Double?, val upBps: Double?, val pingMs: Double?, val cell: TestCell?)

    /**
     * Widget state: the running test ([phase], [liveBps] of the current direction, [progress]) or the last one, the
     * last failure, and earlier tests.
     */
    internal class SpeedView(
        val phase: Phase,
        val progress: Float,
        val liveBps: Double?,
        val shown: Result?,
        val failure: String?,
        val before: List<Result>,
        val unit: SpeedUnit,
    ) {
        val running: Boolean get() = phase == Phase.CONNECTING || phase == Phase.PING || phase == Phase.DOWNLOAD || phase == Phase.UPLOAD

        /** What a redraw would show, except the live speed (redrawn at most every second during a test). */
        val drawn: String get() = "$phase|${shown?.at}|${shown?.downBps}|${shown?.upBps}|${shown?.pingMs}|$failure|${before.size}|$unit"
    }

    internal companion object {
        private const val REQUEST_RUN = 30

        /** Last result only; plus three earlier tests; plus five. */
        private val SIZES = listOf(SizeF(170f, 100f), SizeF(170f, 175f), SizeF(170f, 225f))

        fun now(context: Context): SpeedView {
            val tests = WidgetKit.services(context).speedTests
            val state = tests.state.value
            val history = tests.history.value.map { Result(it.at, it.downBps, it.upBps, it.pingMs, it.cell) }
            val unit = tests.options.value.unit
            val failure = when (state.failure) {
                null -> null
                Failure.STOPPED -> context.getString(R.string.speed_stopped)
                Failure.NO_CELLULAR -> context.getString(R.string.speed_no_cellular)
                Failure.NO_NETWORK -> context.getString(R.string.speed_no_network)
                Failure.VPN -> context.getString(R.string.speed_vpn)
                Failure.RATE_LIMITED -> context.getString(R.string.speed_rate_limited)
                Failure.DAILY_LIMIT -> {
                    val provider = state.server?.kind?.provider
                    val next = state.detail?.toLongOrNull()?.let { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it)) }
                    context.getString(R.string.speed_daily_limit, provider?.let { context.getString(it.label) } ?: "—", provider?.testsPerDay ?: 0, next ?: "—")
                }
                Failure.CONSENT -> context.getString(R.string.speed_consent_needed)
                Failure.SERVER -> context.getString(R.string.speed_server_failed, state.detail ?: "—")
            }.takeIf { state.phase == Phase.FAILED }
            if (state.running) {
                val now = Result(System.currentTimeMillis(), state.downBps, state.upBps, state.ping?.ms, state.cell)
                return SpeedView(state.phase, state.progress, state.liveBps.takeIf { it >= 0 }, now, null, history.take(5), unit)
            }
            return SpeedView(state.phase, 0f, null, history.firstOrNull(), failure, history.drop(1).take(5), unit)
        }

        fun push(context: Context, view: SpeedView) {
            if (WidgetKit.ids(context, SpeedWidget::class.java).isEmpty()) return
            WidgetKit.push(context, SpeedWidget::class.java, SIZES) { size -> draw(context, view, SIZES.indexOf(size)) }
        }

        /** The widget's views at [height] dp, now or for [view] (debug snapshots, WidgetSnapshots). */
        internal fun views(context: Context, height: Float, view: SpeedView? = null): RemoteViews =
            draw(context, view ?: now(context), SIZES.indexOf(SIZES.lastOrNull { it.height <= height } ?: SIZES.first()))

        private fun draw(context: Context, view: SpeedView, size: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_speed)
            views.setOnClickPendingIntent(android.R.id.background, WidgetKit.openApp(context))
            val unit = context.getString(if (view.unit == SpeedUnit.MBYTE) R.string.speed_mbyte_s else R.string.speed_mbps)
            fun speed(bps: Double?) = bps?.takeIf { it >= 0 }?.let { speedText(it, view.unit) } ?: WidgetKit.DASH

            // Start runs a test (starting the modem service); stop ends the running one.
            views.setImageViewResource(R.id.speed_run, if (view.running) R.drawable.ic_stop_circle else R.drawable.ic_play)
            views.setContentDescription(R.id.speed_run, context.getString(if (view.running) R.string.widget_speed_stop else R.string.widget_speed_run))
            views.setOnClickPendingIntent(R.id.speed_run, if (view.running) WidgetActions.stopSpeedTest(context) else run(context))

            views.setTextViewText(R.id.speed_title, when (view.phase) {
                Phase.CONNECTING -> context.getString(R.string.widget_speed_connecting)
                Phase.PING -> context.getString(R.string.widget_speed_pinging)
                Phase.DOWNLOAD -> context.getString(R.string.widget_speed_downloading)
                Phase.UPLOAD -> context.getString(R.string.widget_speed_uploading)
                else -> context.getString(R.string.widget_speed_title)
            })
            views.setViewVisibility(R.id.speed_progress, if (view.running) View.VISIBLE else View.GONE)
            if (view.running) views.setProgressBar(R.id.speed_progress, 100, (view.progress * 100).toInt().coerceIn(0, 100), view.phase == Phase.CONNECTING)
            val shown = view.shown
            views.setViewVisibility(R.id.speed_when, if (shown != null && !view.running) View.VISIBLE else View.GONE)
            if (shown != null) views.setTextViewText(R.id.speed_when, WidgetKit.moment(context, shown.at))

            views.setTextViewText(R.id.speed_down_label, context.getString(R.string.widget_speed_down))
            views.setTextViewText(R.id.speed_up_label, context.getString(R.string.widget_speed_up))
            views.setTextViewText(R.id.speed_ping_label, context.getString(R.string.widget_speed_ping))
            // The current direction shows its live speed.
            views.setTextViewText(R.id.speed_down, speed(if (view.phase == Phase.DOWNLOAD) view.liveBps ?: shown?.downBps else shown?.downBps))
            views.setTextViewText(R.id.speed_up, speed(if (view.phase == Phase.UPLOAD) view.liveBps ?: shown?.upBps else shown?.upBps))
            views.setTextViewText(R.id.speed_ping, shown?.pingMs?.let { WidgetKit.number(it) } ?: WidgetKit.DASH)
            views.setTextViewText(R.id.speed_down_unit, unit)
            views.setTextViewText(R.id.speed_up_unit, unit)
            views.setTextViewText(R.id.speed_ping_unit, "ms")
            // The smallest size has no room for both the progress and the cell line.
            views.setViewVisibility(R.id.speed_cell, if (view.running && size == 0) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.speed_cell, when {
                view.failure != null -> view.failure
                shown == null -> context.getString(R.string.widget_speed_none)
                else -> cellText(shown.cell).orEmpty()
            })

            views.removeAllViews(R.id.speed_history)
            val rows = listOf(0, 3, 5)[size]
            for (result in view.before.take(rows)) {
                val row = RemoteViews(context.packageName, R.layout.widget_speed_row)
                row.setTextViewText(R.id.row_when, WidgetKit.moment(context, result.at))
                row.setTextViewText(R.id.row_speeds, "${speed(result.downBps)} / ${speed(result.upBps)}")
                row.setTextViewText(R.id.row_cell, result.cell?.let(::bandsOf).orEmpty())
                views.addView(R.id.speed_history, row)
            }
            return views
        }

        /** The test's cell in one line: network, each carrier's band, PCI (hidden as on the modem page). */
        private fun cellText(cell: TestCell?): String? {
            cell ?: return null
            val pci = cell.pci?.toString()?.let { if (com.efira.app.ui.settings.HiddenIds.on) WidgetKit.DASH else it }
            return listOfNotNull(cell.network ?: cell.operator, bandsOf(cell), pci?.let { "PCI $it" }).joinToString(" · ").ifEmpty { null }
        }

        private fun bandsOf(cell: TestCell): String? =
            cell.bands.ifEmpty { listOfNotNull(cell.band, cell.nrBand) }.joinToString("+").ifEmpty { null }

        /** Starts the modem service (reading the modem meanwhile) and runs a test (ModemService.ACTION_SPEED_TEST). */
        private fun run(context: Context): PendingIntent = PendingIntent.getForegroundService(
            context, REQUEST_RUN, Intent(context, ModemService::class.java).setAction(ModemService.ACTION_SPEED_TEST),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
