package com.efira.app.modem

import android.content.Context
import android.content.pm.PackageManager
import com.efira.app.BuildConfig

/**
 * Whether this phone can draw the map. MapLibre needs Vulkan: without it (budget phones shipped with Android 9 or
 * older, such as a Helio A22), or when Vulkan fails to start, its render thread throws and the app crashes. Such
 * phones get [NoMapNotice] instead, and the map view is never created.
 */
object MapGpu {
    private const val PREFS = "map_gpu"
    private const val KEY_FAILED = "failed_build"
    private const val VULKAN_1_0 = 0x400000

    /** False without Vulkan, or when the map failed to start it earlier in this app version (a new one tries again). */
    fun available(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, VULKAN_1_0) &&
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_FAILED, -1L) != BuildConfig.VERSION_CODE.toLong()

    /**
     * Called from [CrashLog]: records a crash in the map renderer's Vulkan start, so the next launch skips the map.
     * Covers devices that claim Vulkan but have no working one (the Android 9 emulator).
     */
    fun crashed(context: Context, error: Throwable) {
        val renderer = generateSequence(error) { it.cause }.any { cause ->
            cause.stackTrace.any { it.className.startsWith("org.maplibre.android.maps.renderer.") && it.methodName == "nativeOnSurfaceCreated" }
        }
        if (!renderer) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_FAILED, BuildConfig.VERSION_CODE.toLong()).commit()
    }
}
