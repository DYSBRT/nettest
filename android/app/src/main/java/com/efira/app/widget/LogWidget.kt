package com.efira.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import com.efira.app.R
import com.efira.app.modem.ModemService
import com.efira.app.modem.log.LogStore

/**
 * Modem log widget: while the modem is read, the recording time (counted by the launcher), save state, save and stop
 * (as in the notification); otherwise a start button that begins a new log.
 */
class LogWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = ModemWidgets.refresh(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = ModemWidgets.refresh(context)

    /** Log state: [recording] since [startedAt] (null before the first reading), saved as [savedAs]. */
    internal class LogView(val recording: Boolean, val startedAt: Long?, val savedAs: String?) {
        val drawn: String get() = "$recording|$startedAt|$savedAs"
    }

    internal companion object {
        private const val REQUEST_STOP = 11
        private val SIZES = listOf(SizeF(40f, 40f))

        private const val RED = 0xFFE5484D.toInt()
        private const val GREY = 0xFF808A90.toInt()

        /** Current log state; it records while the modem service reads. */
        fun now(context: Context): LogView {
            if (!ModemWidgets.live) return LogView(false, null, null)
            val modem = WidgetKit.services(context).modem
            val session = modem.session.value ?: return LogView(true, null, null)
            return LogView(true, session.firstAt.takeIf { it > 0 }, session.file.takeIf(modem.logs::isSaved)?.nameWithoutExtension)
        }

        fun push(context: Context, log: LogView) {
            if (WidgetKit.ids(context, LogWidget::class.java).isEmpty()) return
            WidgetKit.push(context, LogWidget::class.java, SIZES) { draw(context, log) }
        }

        /** The widget's views now, for debug snapshots (WidgetSnapshots). */
        internal fun views(context: Context): RemoteViews = draw(context, now(context))

        private fun draw(context: Context, log: LogView): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_log)
            WidgetKit.taps(context, views, log.recording)
            views.setInt(R.id.log_dot, "setColorFilter", if (log.recording) RED else GREY)
            views.setTextViewText(R.id.log_title, context.getString(if (log.recording) R.string.widget_log_recording else R.string.widget_log_not_recording))
            val started = log.startedAt
            views.setViewVisibility(R.id.log_time, if (started != null) View.VISIBLE else View.GONE)
            if (started != null) {
                // The launcher's chronometer counts from the log start without the app redrawing.
                views.setChronometer(R.id.log_time, SystemClock.elapsedRealtime() - (System.currentTimeMillis() - started), null, true)
            }
            views.setTextViewText(R.id.log_note, when {
                !log.recording -> context.getString(R.string.widget_log_starts)
                log.savedAs != null -> context.getString(R.string.widget_log_saved, log.savedAs)
                started != null -> context.getString(R.string.widget_log_not_saved)
                else -> context.getString(R.string.widget_reading)
            })
            views.setViewVisibility(R.id.log_buttons, if (log.recording) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.log_save, if (started != null && log.savedAs == null) View.VISIBLE else View.GONE)
            views.setOnClickPendingIntent(R.id.log_save, WidgetActions.saveLog(context))
            views.setOnClickPendingIntent(R.id.log_stop, PendingIntent.getService(
                context, REQUEST_STOP, Intent(context, ModemService::class.java).setAction(ModemService.ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            return views
        }

        /**
         * Saves the current log under the default log name (its start time), via WidgetActions off the main
         * thread.
         */
        fun save(context: Context) {
            val modem = WidgetKit.services(context).modem
            val session = modem.session.value ?: return
            if (session.firstAt > 0 && !modem.logs.isSaved(session.file)) modem.saveSession(session, LogStore.stamp(session.firstAt))
        }
    }
}
