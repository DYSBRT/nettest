package com.efira.app.modem.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.efira.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android's band mode page (exported; com.android.phone on Android 11–13, Settings before, gone from 14). Its «Automatic»
 * sends the radio interface's set band mode with "any", which a Qualcomm modem takes as every GSM and UMTS band, 1800
 * too: without root the only way back where the radio leaves its lists as they are on "anything". It always acts on the
 * first phone (PhoneFactory's default), SIM 1.
 */
internal object PhoneBandMenu {
    private val PAGES = listOf(
        ComponentName("com.android.phone", "com.android.phone.settings.BandMode"),
        ComponentName("com.android.settings", "com.android.settings.BandMode"),
    )

    private fun page(context: Context): ComponentName? =
        PAGES.firstOrNull { runCatching { context.packageManager.getActivityInfo(it, 0).exported }.getOrDefault(false) }

    /** True when the phone has the page. */
    fun available(context: Context): Boolean = page(context) != null

    /** Opens the page: by the app itself, else as the shell through Shizuku. */
    suspend fun open(context: Context, shizuku: Boolean) = withContext(Dispatchers.IO) {
        val page = page(context) ?: throw Refusal(Remark(R.string.shizuku_band_menu_missing))
        val direct = runCatching { context.startActivity(Intent().setComponent(page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        if (direct.isSuccess) return@withContext
        (direct.exceptionOrNull() as? CancellationException)?.let { throw it }
        val shell = if (shizuku) runCatching { ShizukuShell.run("am start -n ${page.flattenToShortString()}") } else null
        if (shell?.getOrNull()?.contains("Error") == false) return@withContext
        val said = listOfNotNull(direct.exceptionOrNull()?.message, shell?.exceptionOrNull()?.message ?: shell?.getOrNull()).joinToString(" / ")
        throw Refusal(Remark(R.string.shizuku_details, Remark(R.string.shizuku_band_menu_missing), said))
    }
}
