package com.efira.app.modem.qc

import android.content.Context
import android.os.Build

/**
 * Caches whether the Qualcomm modem keeps separate NSA and SA band lists ([QmiNrLists]), so the modem is asked once.
 * Keyed by firmware (build fingerprint and radio version): after a phone update it is asked again.
 */
class NrListsMemory(context: Context) {
    private val prefs = context.getSharedPreferences("forcing_nr_lists", Context.MODE_PRIVATE)
    private val firmware = Build.FINGERPRINT + "|" + Build.getRadioVersion().orEmpty()

    /** The cached answer for this firmware; null if not asked yet. */
    fun get(): QmiNrLists? {
        if (prefs.getString(FIRMWARE, null) != firmware || !prefs.contains(SA) || !prefs.contains(NSA)) return null
        return QmiNrLists(prefs.getBoolean(SA, false), prefs.getBoolean(NSA, false))
    }

    fun put(lists: QmiNrLists) {
        val sa = lists.sa ?: return
        val nsa = lists.nsa ?: return
        prefs.edit().putString(FIRMWARE, firmware).putBoolean(SA, sa).putBoolean(NSA, nsa).apply()
    }

    private companion object {
        const val FIRMWARE = "firmware"
        const val SA = "sa"
        const val NSA = "nsa"
    }
}
