package com.efira.app.widget

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.thread

/**
 * Handles widget actions (save the log, apply a forcing template, stop a speed test) in a non-exported receiver: the
 * widget providers must be exported for the launcher and would accept the same from any app. Work runs off the main
 * thread with the broadcast held until done; then the widgets are redrawn.
 */
class WidgetActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pending = goAsync()
        thread(name = "efira-widget-action") {
            try {
                when (action) {
                    SAVE_LOG -> LogWidget.save(context)
                    STOP_SPEED_TEST -> WidgetKit.services(context).speedTests.stop()
                    APPLY_PRESET -> {
                        // A template applies one change at a time, each confirmed by the modem: it runs in the app's
                        // scope however long it takes, with the broadcast held up to [HOLD_MS].
                        val id = intent.data?.lastPathSegment ?: return@thread
                        val slot = intent.getIntExtra(EXTRA_SLOT, 0)
                        val scope = (context.applicationContext as com.efira.app.EfiraApp).scope
                        val job = scope.launch(Dispatchers.Default) { ForcingWidget.apply(context.applicationContext, id, slot) }
                        runBlocking { withTimeoutOrNull(HOLD_MS) { job.join() } }
                    }
                }
                ModemWidgets.refresh(context)
            } finally {
                pending.finish()
            }
        }
    }

    internal companion object {
        private const val SAVE_LOG = "com.efira.app.widget.SAVE_LOG"
        private const val APPLY_PRESET = "com.efira.app.widget.APPLY_PRESET"
        private const val STOP_SPEED_TEST = "com.efira.app.widget.STOP_SPEED_TEST"
        private const val EXTRA_SLOT = "slot"
        private const val REQUEST_SAVE_LOG = 20
        private const val REQUEST_PRESET = 21
        private const val REQUEST_STOP_SPEED_TEST = 22

        /** How long the broadcast is held while a template is applied (Android's limit is a minute). */
        private const val HOLD_MS = 50_000L

        fun saveLog(context: Context): PendingIntent = broadcast(context, REQUEST_SAVE_LOG, SAVE_LOG)

        /** Stops the running speed test, as the page's stop does. */
        fun stopSpeedTest(context: Context): PendingIntent = broadcast(context, REQUEST_STOP_SPEED_TEST, STOP_SPEED_TEST)

        /** Applies template [id] to the SIM in [slot] ([ForcingWidget.AUTO] clears all forcing). */
        fun applyPreset(context: Context, id: String, slot: Int): PendingIntent = broadcast(context, REQUEST_PRESET, APPLY_PRESET) {
            // The template goes in the URI so each button's PendingIntent is distinct (an extra alone would not be).
            data = android.net.Uri.Builder().scheme("efira-widget").authority("forcing").appendPath(id).build()
            putExtra(EXTRA_SLOT, slot)
        }

        private fun broadcast(context: Context, request: Int, action: String, change: Intent.() -> Unit = {}): PendingIntent =
            PendingIntent.getBroadcast(
                context, request, Intent(context, WidgetActions::class.java).setAction(action).apply(change),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }
}
