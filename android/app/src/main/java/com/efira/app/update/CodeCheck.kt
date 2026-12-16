package com.efira.app.update

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.efira.app.BuildConfig
import com.efira.app.modem.ModemJournal
import com.efira.app.modem.qc.RootShell
import dalvik.system.DexFile
import kotlinx.coroutines.delay
import java.io.File

/**
 * Checks that the app's code is compiled ahead of time and, with root, recompiles it when the phone has dropped it.
 *
 * An update installs with its profile, so Android compiles it then ([DexMetadata]). A phone can still lose that code
 * later (seen with Android 11: status=run-from-apk after a successful compile). Android deletes an APK's
 * compiled files before writing new ones, so an unfinished background compile leaves none, and everything runs
 * interpreted until the next nightly compile.
 *
 * With root the app requests that compile itself, [DELAY_MS] after start (MIUI's own post-install compile is over by
 * then), using the install profile plus this run's. The requesting process keeps running as is; the next one runs
 * compiled. The result goes to the app journal (journal.txt in the debug archive).
 */
internal class CodeCheck(private val context: Context, private val prefs: SharedPreferences, private val root: () -> Boolean) {
    suspend fun run() {
        delay(DELAY_MS)
        // Android runs a debuggable build interpreted regardless of its files.
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return
        if (compiledHere()) return
        if (!root()) {
            ModemJournal.add("App code: not compiled (no root to compile it now)")
            return
        }
        // dex2oat is already running for this app (MIUI's own compile, or a slow phone): its files are incomplete.
        if (RootShell.run("pgrep -f '[d]ex2oat.*/${context.packageName}-'", 5_000)?.code == 0) return
        val before = status() ?: return
        if (compiled(before)) return
        val build = "${BuildConfig.VERSION_CODE}/${runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)}"
        val now = System.currentTimeMillis()
        // Compile the same install at most once per AGAIN_MS.
        if (prefs.getString(KEY_FOR, null) == build && now - prefs.getLong(KEY_AT, 0L) in 0 until AGAIN_MS) return
        prefs.edit().putString(KEY_FOR, build).putLong(KEY_AT, now).apply()
        var after = compile(before, "cmd package compile -m speed-profile -f ${context.packageName}", "compile")
        // MIUI answers "Success" but skips it ("Skipped dexOpt … by shell"); its background job for this one package
        // does compile. Android 14+ takes no package name for that job and would compile all apps.
        if (after?.let(::compiled) != true && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            after = compile(after ?: before, "cmd package bg-dexopt-job ${context.packageName}", "background job")
        }
    }

    /** Runs one compile request as root, journals it, and returns the status afterwards. */
    private fun compile(before: String, command: String, how: String): String? {
        val from = SystemClock.elapsedRealtime()
        val answer = RootShell.run(command, COMPILE_TIMEOUT_MS)
        val took = SystemClock.elapsedRealtime() - from
        val after = status()
        val said = answer?.out?.lineSequence()?.map { it.trim() }?.lastOrNull { it.isNotEmpty() } ?: "no su"
        Log.i(TAG, "code $before -> $after by $how in $took ms: $said")
        ModemJournal.add("App code: $before → ${after ?: "?"} (root, $how, $took ms: $said)")
        return after
    }

    /** True if compiled code exists and matches the APK, as seen without root: an odex beside it, no dexopt needed. */
    private fun compiledHere(): Boolean = runCatching {
        val apk = File(context.applicationInfo.sourceDir)
        val odex = File(apk.parentFile, "oat/${if (Process.is64Bit()) "arm64" else "arm"}/${apk.nameWithoutExtension}.odex")
        @Suppress("DEPRECATION")
        odex.exists() && !DexFile.isDexOptNeeded(apk.path)
    }.getOrDefault(true)

    /** The app's dexopt status, read as root: speed-profile, verify, run-from-apk, … */
    private fun status(): String? = RootShell.run("dumpsys package ${context.packageName}", 20_000)?.takeIf { it.code == 0 }?.out?.let(::dexoptStatus)

    companion object {
        private const val TAG = "EfiraUpdate"
        const val DELAY_MS = 90_000L
        private const val AGAIN_MS = 6 * 3600_000L
        private const val COMPILE_TIMEOUT_MS = 120_000L
        private const val KEY_FOR = "codeCompiledFor"
        private const val KEY_AT = "codeCompiledAt"

        /** The first status in the "Dexopt state" section of `dumpsys package <pkg>` (base.apk, first ISA). */
        internal fun dexoptStatus(dump: String): String? {
            val at = dump.indexOf("Dexopt state:").takeIf { it >= 0 } ?: return null
            return Regex("""\[status=([^\]\s]+)]""").find(dump, at)?.groupValues?.get(1)
        }

        /**
         * True if Android runs the code compiled: not from the APK (no files, or stale ones) and not an error. "verify"
         * is as far as a build without a profile gets; compiling again would not change it.
         */
        internal fun compiled(status: String): Boolean = !status.startsWith("run-from") && status != "error"
    }
}
