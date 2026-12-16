package com.efira.app.core

import android.content.Context
import android.content.res.Configuration
import android.os.Build

/**
 * Keeps system locale (Chinese/English) while undoing MIUI's negative fontWeightAdjustment
 * which otherwise thins Compose font weights.
 */
object EnglishOnly {
    fun wrap(base: Context): Context {
        val system = base.resources.configuration
        val thinned = Build.VERSION.SDK_INT >= 31 && system.fontWeightAdjustment < 0
        if (!thinned) return base
        val override = Configuration().apply {
            fontScale = 0f
            fontWeightAdjustment = 0
        }
        return base.createConfigurationContext(override)
    }

    fun applyDefault() {
        // Keep system locale
    }
}
