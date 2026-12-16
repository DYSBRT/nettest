package com.efira.app.modem

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.telephony.CarrierConfigManager
import android.telephony.SubscriptionManager

/**
 * Android's per-subscription usage setting (voice or data centric, Android 13+), passed to the modem through the radio
 * HAL; a change makes the SIM detach and re-register. Read here; written by a privileged caller (root helper, shell).
 * This is how Shannon modems get it: on an Exynos 5400 the Attach Request follows the setting.
 *
 * Reflects what Android told the modem, not what the modem holds, so a setting made around Android does not show. A
 * reset writes voice or data explicitly: Android's default with no carrier value tells the modem nothing, and the modem
 * would keep the old setting.
 */
class AndroidUsage(context: Context) {
    private val subscriptions = context.getSystemService(SubscriptionManager::class.java)
    private val carriers = context.getSystemService(CarrierConfigManager::class.java)
    private val resources = context.resources

    /** Whether this Android supports both settings. */
    private val offered: Boolean by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            system("config_supported_cellular_usage_settings", "array")?.let { resources.getIntArray(it).toSet() }.orEmpty().containsAll(setOf(VOICE, DATA))
    }

    private val ofPhone: Int by lazy { system("config_default_cellular_usage_setting", "integer")?.let(resources::getInteger) ?: VOICE }

    /** A framework resource id; null when this Android lacks it. */
    @SuppressLint("DiscouragedApi")
    private fun system(name: String, type: String): Int? = runCatching { resources.getIdentifier(name, type, "android") }.getOrNull()?.takeIf { it != 0 }

    /** The subscription's setting; null when Android does not support both settings or does not report it. */
    @SuppressLint("MissingPermission")
    fun read(subscription: Int): UsageSetting? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !runCatching { offered }.getOrDefault(false)) return null
        val told = runCatching { subscriptions?.getActiveSubscriptionInfo(subscription)?.usageSetting }.getOrNull() ?: return null
        val carrier = runCatching { carriers?.getConfigForSubId(subscription)?.getInt(CarrierConfigManager.KEY_CELLULAR_USAGE_SETTING_INT, UNKNOWN) }.getOrNull() ?: UNKNOWN
        return resolve(told, carrier, runCatching { ofPhone }.getOrDefault(VOICE))
    }

    /** Waits until Android reports [wanted] for the subscription; false after [WAIT_MS]. Blocks. */
    fun settled(subscription: Int, wanted: UsageSetting): Boolean {
        val until = SystemClock.elapsedRealtime() + WAIT_MS
        while (read(subscription) != wanted) {
            if (SystemClock.elapsedRealtime() >= until) return false
            Thread.sleep(STEP_MS)
        }
        return true
    }

    companion object {
        // SubscriptionManager.USAGE_SETTING_* values; 0 is the default.
        private const val UNKNOWN = -1
        private const val VOICE = 1
        private const val DATA = 2

        private const val WAIT_MS = 3_000L
        private const val STEP_MS = 150L

        /** Android's number for [usage]. */
        fun number(usage: UsageSetting): Int = if (usage == UsageSetting.DATA) DATA else VOICE

        /** Effective setting: [told] if set, else the carrier config's [carrier], else the phone default [phone]. */
        fun resolve(told: Int, carrier: Int, phone: Int): UsageSetting {
            val number = listOf(told, carrier, phone).firstOrNull { it == VOICE || it == DATA }
            return if (number == DATA) UsageSetting.DATA else UsageSetting.VOICE
        }
    }
}
