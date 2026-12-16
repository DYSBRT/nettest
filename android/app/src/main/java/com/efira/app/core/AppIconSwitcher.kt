package com.efira.app.core

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Switches the launcher icon between pure black and theme accent colors
 * by toggling the `<activity-alias>` components declared in AndroidManifest.xml.
 */
object AppIconSwitcher {
    fun apply(context: Context, style: AppIconStyle) {
        val pm = context.packageManager
        val pkg = context.packageName
        // Enable target alias first so launcher always has a valid MAIN/LAUNCHER entry.
        runCatching {
            pm.setComponentEnabledSetting(
                ComponentName(pkg, style.aliasName),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
        for (other in AppIconStyle.entries) {
            if (other == style) continue
            runCatching {
                pm.setComponentEnabledSetting(
                    ComponentName(pkg, other.aliasName),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
    }
}
