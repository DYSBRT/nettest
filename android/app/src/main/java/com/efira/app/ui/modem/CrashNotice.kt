package com.efira.app.ui.modem

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.efira.app.EfiraApp
import com.efira.app.R
import com.efira.app.modem.CrashLog
import com.efira.app.ui.settings.SetDialog

/** Shown on the next start after a crash recorded by [CrashLog], once per crash. */
@Composable
fun CrashNotice(services: EfiraApp.Services) {
    val unseen by CrashLog.unseen.collectAsStateWithLifecycle()
    val crash = unseen ?: return
    val context = LocalContext.current
    val at = remember(crash) { DateUtils.formatDateTime(context, crash.at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH) }
    val why = when (crash.kind) {
        // Class name only: an exception's message may contain anything.
        CrashLog.Kind.EXCEPTION -> crash.what?.let { stringResource(R.string.crash_notice_exception, at, it.substringAfterLast('.').substringAfterLast('$')) }
            ?: stringResource(R.string.crash_notice_crash, at)
        CrashLog.Kind.NATIVE -> stringResource(R.string.crash_notice_native, at)
        CrashLog.Kind.NOT_RESPONDING -> stringResource(R.string.crash_notice_anr, at)
        CrashLog.Kind.MEMORY -> stringResource(R.string.crash_notice_memory, at)
    }
    SetDialog(
        stringResource(R.string.crash_notice),
        description = why + "\n\n" + stringResource(R.string.crash_notice_archive),
        onDismiss = { CrashLog.seen(context) },
        footer = { Column { DebugArchiveButton(services) } },
    ) {}
}
