package com.efira.app.modem.qc

import android.content.Context
import com.efira.app.modem.UsageSetting

/**
 * A SIM's usage setting before the app first changed it, however it is set. Only the current value is readable, and a
 * data-centric tablet or modem is that by default, so the setting counts as forced only when the app set it, and
 * clearing all forcing restores the original. Forgotten once the SIM holds it again; kept across reboots, like the
 * setting.
 */
class UsageMemory(context: Context) {
    private val prefs = context.getSharedPreferences("forcing_usage", Context.MODE_PRIVATE)

    /** The SIM's (slot from 0) value before the app's change; null if the app hasn't changed it. */
    fun before(slot: Int): UsageSetting? = prefs.getString(key(slot), null)?.let { name -> UsageSetting.entries.firstOrNull { it.name == name } }

    /** The app sets [usage] while the SIM holds [now] (null if unknown; then nothing is saved to restore). */
    fun asked(slot: Int, usage: UsageSetting, now: UsageSetting?) {
        if (now != null && now != usage && before(slot) == null) prefs.edit().putString(key(slot), now.name).apply()
    }

    /** The SIM's current value; null if not reported. */
    fun reported(slot: Int, usage: UsageSetting?) {
        if (usage != null && usage == before(slot)) prefs.edit().remove(key(slot)).apply()
    }

    private fun key(slot: Int) = "slot$slot"
}
