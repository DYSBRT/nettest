package com.efira.app.modem

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import com.efira.app.BuildConfig
import com.efira.app.modem.log.LogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Records why the app died on its own, for [DebugArchive] and ui/modem/CrashNotice.
 *
 * Uncaught exceptions are written here before Android kills the process ([install]): the exit history says only
 * "crash", with no stack, and logcat loses it on reboot or buffer rollover. Native crashes, ANRs and low memory in the
 * foreground come from the exit history itself (Android 11+; [DebugArchive] takes their traces).
 */
object CrashLog {
    enum class Kind { EXCEPTION, NATIVE, NOT_RESPONDING, MEMORY }

    /** An unrequested exit. [what] is the exception class and [record] the written file, when there is one. */
    class Crash(val at: Long, val kind: Kind, val pid: Int, val what: String? = null, val record: File? = null)

    private val found = MutableStateFlow<Crash?>(null)

    /** The last exit not yet marked [seen]; null if none (or [start] has not looked yet). */
    val unseen: StateFlow<Crash?> get() = found

    /** Current modem section and page, for the record. */
    @Volatile
    var section: (() -> String)? = null

    @Volatile
    var page: String? = null

    @Volatile
    private var modem: ModemMonitor? = null

    /** Started activities; 0 means the app is in the background. */
    @Volatile
    private var shown = 0

    private val writing = AtomicBoolean(false)

    /** Call once, as early as the process has a context. Other processes of the app are not covered. */
    fun install(app: Application) {
        if (Build.VERSION.SDK_INT >= 28 && Application.getProcessName() != app.packageName) return
        // Exits from before the first install are not reported.
        val prefs = prefs(app)
        if (!prefs.contains(SEEN_AT)) prefs.edit().putLong(SEEN_AT, System.currentTimeMillis()).commit()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Remembers a Vulkan failure of the map renderer for the next start.
            runCatching { MapGpu.crashed(app, error) }
            // One record per process: later throws from other threads are consequences of the first.
            if (writing.compareAndSet(false, true)) {
                try {
                    write(app, thread, error)
                } catch (_: Throwable) {
                    // Nothing to do; Android's handler still runs.
                }
            }
            before?.uncaughtException(thread, error)
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                shown++
            }

            override fun onActivityStopped(activity: Activity) {
                shown--
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /** Call when the app is up: keeps [modem] for the record and looks for an unreported exit. */
    fun start(context: Context, modem: ModemMonitor, scope: CoroutineScope) {
        this.modem = modem
        scope.launch(Dispatchers.IO) {
            prune(context)
            val seenAt = prefs(context).getLong(SEEN_AT, Long.MAX_VALUE)
            found.value = all(context).firstOrNull { it.at > seenAt }
        }
    }

    /** Marks exits so far as reported. */
    fun seen(context: Context) {
        found.value = null
        prefs(context).edit().putLong(SEEN_AT, System.currentTimeMillis()).apply()
    }

    /** All known exits, newest first: kept records and Android's exit history. */
    fun all(context: Context): List<Crash> = merged(records(context), exits(context))

    /** Kept records, newest first. */
    fun records(context: Context): List<Crash> =
        dir(context).listFiles { file -> file.extension == "txt" }.orEmpty()
            .mapNotNull { file -> runCatching { file.useLines { parse(it, file) } }.getOrNull() }
            .sortedByDescending { it.at }

    private fun exits(context: Context): List<Crash> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val list = runCatching { context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 0) }
        // WebView processes belong to the app too; only the main process counts.
        return list.getOrNull().orEmpty().filter { it.processName == context.packageName }
            .mapNotNull { exit -> kindOf(exit.reason, exit.importance)?.let { Crash(exit.timestamp, it, exit.pid) } }
    }

    /** Classifies an exit-history entry; null when the exit was requested or routine for the system. */
    internal fun kindOf(reason: Int, importance: Int): Kind? = when (reason) {
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> Kind.EXCEPTION
        ApplicationExitInfo.REASON_CRASH_NATIVE -> Kind.NATIVE
        ApplicationExitInfo.REASON_ANR -> Kind.NOT_RESPONDING
        // Every background app ends this way.
        ApplicationExitInfo.REASON_LOW_MEMORY -> Kind.MEMORY.takeIf { importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND }
        else -> null
    }

    /** Records and exit history merged, newest first; a crash in both keeps the record. */
    internal fun merged(records: List<Crash>, exits: List<Crash>): List<Crash> =
        (records + exits.filter { exit -> records.none { it.pid == exit.pid && abs(it.at - exit.at) < SAME_MS } }).sortedByDescending { it.at }

    /** The modem log of the run that ended at [at]: the last started among those still being written then. */
    internal fun logOf(at: Long, logs: List<LogStore.Entry>): LogStore.Entry? =
        logs.filter { log -> (log.startedAt ?: return@filter false) <= at && (log.endedAt ?: return@filter false) >= at - LOG_BEFORE_MS }
            .maxByOrNull { it.startedAt ?: 0 }

    // ---- the record ----

    /** Writes and syncs the stack first: everything after it queries a process that has just failed. */
    private fun write(context: Context, thread: Thread, error: Throwable) {
        val at = System.currentTimeMillis()
        val file = File(dir(context).apply { mkdirs() }, "crash-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(at))}-${Process.myPid()}.txt")
        file.outputStream().use { stream ->
            val out = PrintWriter(stream.bufferedWriter())
            out.print(head(at, Process.myPid(), error.javaClass.name))
            out.println("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), ${BuildConfig.COMMIT}, ${BuildConfig.BUILD_TYPE}")
            out.println("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            out.println("Thread: ${thread.name}")
            out.println("Running: ${(SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 1000} s")
            out.println()
            error.printStackTrace(out)
            out.flush()
            runCatching { stream.fd.sync() }

            fun line(name: String, value: () -> Any?) {
                // Catches Throwable: memory may be what ran out.
                val text = try {
                    value()
                } catch (failure: Throwable) {
                    "(${failure.javaClass.simpleName})"
                }
                out.println("$name: ${text ?: "—"}")
            }
            out.println()
            line("On screen") { if (shown > 0) listOfNotNull(section?.invoke(), page?.let { "page $it" }).joinToString(", ").ifEmpty { "yes" } else "no, in the background" }
            line("Modem source") { modem?.state?.value?.source?.name }
            line("Modem log") { modem?.session?.value?.file?.name }
            line("Recording in background") { modem?.recording?.value }
            line("Java heap") { Runtime.getRuntime().run { "${(totalMemory() - freeMemory()) shr 20} MB of ${maxMemory() shr 20} MB" } }
            line("Native heap") { "${Debug.getNativeHeapAllocatedSize() shr 20} MB" }
            line("Phone memory") {
                val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
                "${memory.availMem shr 20} MB free of ${memory.totalMem shr 20} MB" + if (memory.lowMemory) ", LOW" else ""
            }
            line("Threads") { File("/proc/self/task").list()?.size }
            line("Open files") { File("/proc/self/fd").list()?.size }
            line("Storage") { "${context.filesDir.usableSpace shr 20} MB free" }
            out.println()
            out.println("The app's journal:")
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            for (said in ModemJournal.recent().takeLast(JOURNAL_LINES)) {
                out.println(time.format(Date(said.at)) + (if (said.slot >= 0) " [SIM ${said.slot + 1}]" else "") + "  " + said.text)
            }
            out.flush()
        }
        prune(context)
    }

    /** A record's first lines, read back by [parse]. */
    internal fun head(at: Long, pid: Int, what: String): String =
        "Crash: $at\nTime: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(at))} (${TimeZone.getDefault().id})\nProcess: $pid\nException: $what\n"

    /** A record from its first lines; null when it was cut short before them. */
    internal fun parse(lines: Sequence<String>, file: File?): Crash? {
        val fields = lines.take(HEAD_LINES).mapNotNull { line -> line.split(": ", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        val at = fields["Crash"]?.toLongOrNull() ?: return null
        return Crash(at, Kind.EXCEPTION, fields["Process"]?.toIntOrNull() ?: return null, fields["Exception"], file)
    }

    private fun prune(context: Context) = records(context).drop(KEPT).forEach { it.record?.delete() }

    private fun dir(context: Context) = File(context.filesDir, "crashes")

    private fun prefs(context: Context) = context.getSharedPreferences("crash_log", Context.MODE_PRIVATE)

    /** When exits were last marked [seen] (or the first install); later exits are new. */
    private const val SEEN_AT = "seenAt"
    private const val HEAD_LINES = 4
    private const val KEPT = 5
    private const val JOURNAL_LINES = 100

    /** Android logs the exit a while after the crash itself (its crash dialog may delay it). */
    private const val SAME_MS = 10 * 60_000L

    /** Logs are written with each reading; one stopped this long before the exit was not the run's last. */
    private const val LOG_BEFORE_MS = 5 * 60_000L
}
