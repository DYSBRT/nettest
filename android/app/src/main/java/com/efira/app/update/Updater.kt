package com.efira.app.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.efira.app.BuildConfig
import com.efira.app.modem.qc.RootAccess
import com.efira.app.modem.qc.RootShell
import dalvik.system.DexFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** A build as described by the channel's version.json. */
data class Release(val code: Long, val name: String, val file: String, val size: Long, val sha256: String, val minSdk: Int) {
    /** "v0.1-alpha", or "v0.1-alpha (24)" when the installed build has the same name. */
    val label: String get() = if (name == BuildConfig.VERSION_NAME && code != BuildConfig.VERSION_CODE.toLong()) "v$name ($code)" else "v$name"
}

/** One build in the channel's changelog (version.json "changes"). */
data class Change(val code: Long, val name: String, val date: String, val notes: List<String>) {
    val label: String get() = "v$name ($code)"
}

/** Parses version.json "changes": [{code, name, date, notes: [...]}, …]. Skips entries without notes; newest first. */
private fun parseChanges(element: JsonElement): List<Change> = element.jsonArray.mapNotNull { item ->
    val o = item.jsonObject
    val notes = o["notes"]?.jsonArray?.map { it.jsonPrimitive.content.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    if (notes.isEmpty()) return@mapNotNull null
    Change(
        code = o.getValue("code").jsonPrimitive.long,
        name = o["name"]?.jsonPrimitive?.content ?: "",
        date = o["date"]?.jsonPrimitive?.content ?: "",
        notes = notes,
    )
}.sortedByDescending { it.code }.take(MAX_CHANGES)

/** Changelog entries kept; the publishing script keeps no more either. */
private const val MAX_CHANGES = 30

sealed interface UpdateStatus {
    /** Not checked yet in this run. */
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    /** A newer build is known but not downloaded: automatic downloads are off or the phone is roaming. */
    data class Available(val release: Release) : UpdateStatus
    data class Downloading(val release: Release, val fraction: Float) : UpdateStatus
    /** Downloaded and verified. [silent]: Android 12+ lets the app install it without a prompt. */
    data class Ready(val release: Release, val silent: Boolean) : UpdateStatus
    data class Installing(val release: Release) : UpdateStatus
    data class Failed(val what: Failure) : UpdateStatus
}

enum class Failure { CHECK, DOWNLOAD, DAMAGED, INSTALL }

/**
 * Self-update from the channel's folder on efira.app. Checks version.json at start and every few hours, downloads a
 * newer build in the background (unless automatic downloads are off or the phone is roaming on mobile data), verifies
 * its size, SHA-256 and signature, and installs it only when the app is not in use: after it is closed or swiped away,
 * at the next start, or on [restartNow]. Never on its own while the app is visible or recording in the background.
 * Android 12+ installs silently once the app may install packages; otherwise Android asks at the next start, once per
 * build.
 *
 * Release builds update from efira.app/android/<channel>/, and only when built with a channel. Debug builds (a separate
 * `.debug` app) update only when built for the debug channel, from efira.app/android/debug/<channel>/, never from the
 * release folder (BuildConfig.UPDATE_CHANNEL, UPDATE_BASE).
 */
class Updater(
    private val context: Context,
    private val scope: CoroutineScope,
    private val autoDownload: () -> Boolean,
    /**
     * Stops the modem and closes its log cleanly, with the reason, before a restart install. The job completes when the
     * log is closed; null if nothing was being read. The next log continues from it.
     */
    private val handOver: (Release) -> Job? = { null },
    /** The build did not install after [handOver]: resume reading the modem. */
    private val resume: () -> Unit = {},
    private val busy: () -> Boolean,
) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val dir = File(context.noBackupFilesDir, "update")
    private val lock = Mutex()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status: StateFlow<UpdateStatus> = _status

    /** Changelog from the last version.json that had one, newest first; persisted for offline use and fast start. */
    private val _changes = MutableStateFlow(prefs.getString(KEY_CHANGES, null)?.let { stored -> runCatching { parseChanges(Json.parseToJsonElement(stored)) }.getOrNull() }.orEmpty())
    val changes: StateFlow<List<Change>> = _changes

    /** True for release builds and for debug builds made for the debug channel (build.gradle.kts, debugChannel). */
    val enabled: Boolean = BuildConfig.UPDATE_CHANNEL.isNotEmpty()
    private var known: Release? = null
    private var downloading: Job? = null
    private var closing: Job? = null

    /** Process start: clean up after earlier runs, then poll the server. */
    fun start() {
        if (!enabled) return
        // Track the modem's root result: updates install through root only while it is granted.
        scope.launch {
            RootShell.access.collect { access ->
                when (access) {
                    RootAccess.GRANTED -> prefs.edit().putBoolean(KEY_ROOT, true).apply()
                    RootAccess.DENIED, RootAccess.NO_SU -> prefs.edit().putBoolean(KEY_ROOT, false).apply()
                    RootAccess.UNKNOWN -> Unit
                }
            }
        }
        // Shortly after start, check that the app's code is compiled; with root, recompile it if the phone dropped it.
        scope.launch(Dispatchers.IO) {
            runCatching { CodeCheck(context, prefs) { rootSeen() || RootShell.access.value == RootAccess.GRANTED }.run() }
                .onFailure { Log.w(TAG, "code check", it) }
        }
        scope.launch(Dispatchers.IO) {
            sweep()
            // An install started at launch may already be running: keep its status and session.
            val waiting = ready()
            if (waiting != null && _status.compareAndSet(UpdateStatus.Idle, UpdateStatus.Ready(waiting, silentAllowed()))) {
                runCatching { prepare(waiting) }.onFailure { Log.w(TAG, "prepare ${waiting.name}", it) }
            }
            delay(FIRST_CHECK_DELAY_MS)
            while (true) {
                runCatching { tick() }.onFailure { Log.w(TAG, "update tick", it) }
                // A newer build is known but not downloaded yet (no network, or busy): retry sooner.
                delay(if (known != null && ready() == null && auto()) RETRY_MS else TICK_MS)
            }
        }
    }

    /** One pass: check the server every few hours, download when allowed, install once the app is closed and idle. */
    private suspend fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (ready() == null && now >= nextCheck) {
            check(userAsked = false)
            nextCheck = now + CHECK_EVERY_MS
        }
        if (closedAt > 0 && ready() != null) installWhenIdle()
        val release = known ?: return
        if (ready() != null || downloading?.isActive == true) return
        // No automatic download (switched off, or roaming): expose it as waiting for a manual download.
        if (!auto() || roaming()) _waiting.value = Waiting(release, roaming = auto())
        if (!auto()) return
        val network = networkFits()
        val idle = !busy()
        if (network && idle) download(release) else Log.i(TAG, "download of ${release.name} waits: network ${if (network) "fits" else "does not fit"}, ${if (idle) "idle" else "busy"}")
    }

    private fun auto(): Boolean = autoDownload()

    /** Automatic downloads were switched: on downloads a known build now, off leaves it waiting for a request. */
    fun autoChanged() {
        if (!enabled) return
        if (!auto()) {
            known?.takeIf { ready() == null }?.let { _waiting.value = Waiting(it, roaming = false) }
            return
        }
        scope.launch(Dispatchers.IO) {
            val release = known ?: return@launch
            if (ready() == null && downloading?.isActive != true && networkFits() && !busy()) download(release)
        }
    }

    private var nextCheck = 0L

    /** Advances the update by one manual step, depending on [status]. */
    fun act() {
        if (!enabled) return
        when (val s = _status.value) {
            is UpdateStatus.Available -> download(s.release)
            is UpdateStatus.Ready -> restartNow()
            is UpdateStatus.Downloading, is UpdateStatus.Installing, UpdateStatus.Checking -> Unit
            else -> scope.launch(Dispatchers.IO) {
                check(userAsked = true)
                known?.let { if (ready() == null) download(it) }
            }
        }
    }

    private suspend fun check(userAsked: Boolean) = lock.withLock {
        if (_status.value is UpdateStatus.Installing) return@withLock
        if (_status.value !is UpdateStatus.Downloading) _status.value = UpdateStatus.Checking
        val release = runCatching { fetchManifest() }.getOrElse {
            Log.w(TAG, "version.json", it)
            _status.value = if (userAsked) UpdateStatus.Failed(Failure.CHECK) else UpdateStatus.Idle
            return@withLock
        }
        if (release.code <= BuildConfig.VERSION_CODE || release.minSdk > Build.VERSION.SDK_INT) {
            known = null
            _waiting.value = null
            _status.value = UpdateStatus.UpToDate
            return@withLock
        }
        known = release
        ready()?.takeIf { it.code == release.code }?.let {
            _status.value = UpdateStatus.Ready(it, silentAllowed())
            return@withLock
        }
        if (_status.value !is UpdateStatus.Downloading) _status.value = UpdateStatus.Available(release)
    }

    private fun fetchManifest(): Release {
        val request = Request.Builder().url(MANIFEST_URL).header("User-Agent", AGENT).header("Cache-Control", "no-cache").build()
        val text = http.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            response.body.string()
        }
        val o = Json.parseToJsonElement(text).jsonObject
        // A changelog that fails to parse keeps the previous one.
        o["changes"]?.let { element ->
            runCatching { parseChanges(element) }
                .onSuccess { list ->
                    _changes.value = list
                    prefs.edit().putString(KEY_CHANGES, element.toString()).apply()
                }
                .onFailure { Log.w(TAG, "changes", it) }
        }
        val file = o.getValue("file").jsonPrimitive.content
        // Only a plain file name in the download folder, never another location from the manifest.
        require(FILE_NAME.matches(file)) { "file $file" }
        return Release(
            code = o.getValue("versionCode").jsonPrimitive.long,
            name = o.getValue("versionName").jsonPrimitive.content,
            file = file,
            size = o.getValue("size").jsonPrimitive.long,
            sha256 = o.getValue("sha256").jsonPrimitive.content.lowercase(),
            minSdk = o["minSdk"]?.jsonPrimitive?.int ?: 1,
        )
    }

    /** Downloads the build, resuming a partial file, and verifies size, SHA-256 and signature before offering it. */
    private fun download(release: Release) {
        if (downloading?.isActive == true) return
        downloading = scope.launch(Dispatchers.IO) {
            dir.mkdirs()
            val part = File(dir, "efira-${release.code}.apk.part")
            val done = File(dir, "efira-${release.code}.apk")
            val result = runCatching {
                var have = part.length().takeIf { part.exists() && it < release.size } ?: 0L
                if (have == 0L) part.delete()
                val request = Request.Builder().url(DOWNLOAD_BASE + release.file).header("User-Agent", AGENT)
                    .apply { if (have > 0) header("Range", "bytes=$have-") }.build()
                http.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "HTTP ${response.code}" }
                    // The server ignored the range: start over.
                    if (response.code != 206) have = 0L
                    FileOutputStream(part, have > 0).use { out ->
                        val input = response.body.byteStream()
                        val buffer = ByteArray(64 * 1024)
                        var got = have
                        var shownAt = 0L
                        while (true) {
                            // Pause while a speed test or script runs; the partial file is kept.
                            check(!busy()) { "busy" }
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            got += n
                            check(got <= release.size) { "too long" }
                            val at = SystemClock.elapsedRealtime()
                            if (at - shownAt > 250) {
                                shownAt = at
                                _status.value = UpdateStatus.Downloading(release, got.toFloat() / release.size)
                            }
                        }
                    }
                }
                check(part.length() == release.size) { "size ${part.length()} of ${release.size}" }
                if (sha256(part) != release.sha256) {
                    part.delete()
                    error("damaged")
                }
                check(signedLikeThisApp(part)) { "foreign" }
                done.delete()
                check(part.renameTo(done)) { "rename" }
                // Drop older downloads that never installed.
                dir.listFiles()?.filter { it != done }?.forEach { it.delete() }
            }
            result.onSuccess {
                prefs.edit().putLong(KEY_READY_CODE, release.code).putString(KEY_READY_NAME, release.name).remove(KEY_FAILS).apply()
                _status.value = UpdateStatus.Ready(release, silentAllowed())
                // A fresh download after a failed install clears the failure.
                if (_restart.value?.failed == true) _restart.value = null
                _waiting.value = null
                Log.i(TAG, "update ${release.name} (${release.code}) downloaded")
                runCatching { prepare(release) }.onFailure { Log.w(TAG, "prepare ${release.name}", it) }
                // The app was closed during the download: install now.
                if (closedAt > 0) installWhenIdle()
            }.onFailure {
                Log.w(TAG, "download ${release.name}", it)
                val damaged = it.message == "damaged" || it.message == "foreign" || it.message == "too long"
                if (damaged) part.delete()
                _status.value = when {
                    it.message == "busy" -> UpdateStatus.Available(release)
                    damaged -> UpdateStatus.Failed(Failure.DAMAGED)
                    else -> UpdateStatus.Failed(Failure.DOWNLOAD)
                }
            }
        }
    }

    /** The downloaded build, if it is still newer than this one and its file exists. */
    private fun ready(): Release? {
        val code = prefs.getLong(KEY_READY_CODE, 0L)
        if (code <= BuildConfig.VERSION_CODE) return null
        val file = File(dir, "efira-$code.apk")
        if (!file.isFile) return null
        return Release(code, prefs.getString(KEY_READY_NAME, null) ?: "$code", file.name, file.length(), "", 0)
    }

    /** Removes leftovers of builds no newer than this one: files, prefs and uncommitted installer sessions. */
    private fun sweep() {
        val readyCode = prefs.getLong(KEY_READY_CODE, 0L)
        if (readyCode <= BuildConfig.VERSION_CODE) {
            prefs.edit().remove(KEY_READY_CODE).remove(KEY_READY_NAME).remove(KEY_ASKED).remove(KEY_REFUSED).remove(KEY_FAILS)
                .remove(KEY_NO_PROFILE).remove(KEY_SESSION).remove(KEY_SESSION_CODE).apply()
            val installer = context.packageManager.packageInstaller
            installer.mySessions.filter { !it.committed }.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        }
        dir.listFiles()?.forEach { file ->
            val code = APK_CODE.find(file.name)?.groupValues?.get(1)?.toLongOrNull()
            if (code == null || code <= BuildConfig.VERSION_CODE) file.delete()
        }
    }

    /**
     * True when Android 12+ can install the app's own update without a prompt: the app may install packages, and
     * Android did not already ask for this build (some vendors do; then it is not retried silently).
     */
    fun silentAllowed(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.packageManager.canRequestPackageInstalls() &&
            prefs.getLong(KEY_REFUSED, 0L) != prefs.getLong(KEY_READY_CODE, -1L)

    /**
     * Installs a downloaded build at app start, before anything else runs. True if silent (keep the launch screen until
     * Android restarts the app); false if Android asks (at most once per build) and the app opens as usual.
     */
    fun installAtLaunch(): Boolean {
        if (!enabled) return false
        val release = ready() ?: return false
        if (rootSeen() || silentAllowed()) {
            install(release, mayAsk = false, relaunch = true)
            return true
        }
        if (prefs.getLong(KEY_ASKED, 0L) != release.code) {
            prefs.edit().putLong(KEY_ASKED, release.code).apply()
            install(release, mayAsk = true)
        }
        return false
    }

    /**
     * True at a build's first start while Android is still compiling it; the launch screen then waits and the app
     * restarts on the compiled code. MIUI (Android 12) compiles for about ten seconds after the install, and a process
     * started meanwhile runs uncompiled to its end; elsewhere compiling is part of the install. Waits at most
     * [COMPILE_WAIT_MS], since MIUI starts over nine seconds after first launch. A phone that timed out does not
     * wait on later updates.
     */
    fun compilingAtLaunch(): Boolean {
        val code = BuildConfig.VERSION_CODE.toLong()
        if (!enabled || prefs.getLong(KEY_OPENED, 0L) == code) return false
        prefs.edit().putLong(KEY_OPENED, code).commit()
        val updatedAt = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        if (System.currentTimeMillis() - updatedAt !in 0..COMPILE_RECENT_MS || slowToCompile() || !beingCompiled()) return false
        _status.value = UpdateStatus.Installing(Release(code, BuildConfig.VERSION_NAME, "", 0L, "", 0))
        scope.launch(Dispatchers.IO) {
            val from = SystemClock.elapsedRealtime()
            var done = 0
            while (done < COMPILED_LOOKS && SystemClock.elapsedRealtime() - from < COMPILE_WAIT_MS) {
                delay(COMPILE_LOOK_MS)
                done = if (beingCompiled()) 0 else done + 1
            }
            val compiled = done == COMPILED_LOOKS
            Log.i(TAG, "the new code ${if (compiled) "is compiled" else "is still not compiled"} after ${SystemClock.elapsedRealtime() - from} ms")
            if (!compiled) prefs.edit().putLong(KEY_SLOW_AT, System.currentTimeMillis()).apply()
            if (!compiled || !openAnew()) _status.value = UpdateStatus.Idle
        }
        return true
    }

    /** True if waiting for an update's compilation timed out on this phone within [SLOW_FOR_MS]. */
    private fun slowToCompile(): Boolean = System.currentTimeMillis() - prefs.getLong(KEY_SLOW_AT, 0L) < SLOW_FOR_MS

    /** True while Android's compiler has started this build's output files but not finished them. */
    private fun beingCompiled(): Boolean = runCatching {
        val apk = File(context.applicationInfo.sourceDir)
        val made = File(apk.parentFile, "oat/${if (Process.is64Bit()) "arm64" else "arm"}/${apk.nameWithoutExtension}")
        val image = File(made.path + ".art")
        // The .art image is written last.
        @Suppress("DEPRECATION")
        File(made.path + ".odex").exists() && (DexFile.isDexOptNeeded(apk.path) || (image.exists() && image.length() == 0L))
    }.getOrDefault(false)

    /** Restarts the app in a new process (a running process keeps its old code); when not visible, just exits. */
    private fun openAnew(): Boolean {
        if (visible) {
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component ?: return false
            if (runCatching { context.startActivity(Intent.makeRestartActivityTask(launch)) }.isFailure) return false
        }
        Runtime.getRuntime().exit(0)
        return true
    }

    /** The user left the app (exited or swiped it away): install once the modem log is closed. */
    fun appClosed() {
        if (!enabled) return
        closedAt = SystemClock.elapsedRealtime()
        installWhenIdle()
    }

    /** The app is visible again: cancels a pending install. */
    fun appOpened() {
        visible = true
        closedAt = 0L
        closing?.cancel()
        closing = null
    }

    @Volatile private var closedAt = 0L

    /** True while the activity is started (see [openAnew]). */
    @Volatile private var visible = false

    fun appHidden() {
        visible = false
    }

    /** A restart into [release] in progress, or one that [failed]. */
    data class Restart(val release: Release, val failed: Boolean = false)

    private val _restart = MutableStateFlow<Restart?>(null)
    val restart: StateFlow<Restart?> = _restart

    /** True when the build installs with no system prompt (root, or Android 12+); only then is the log closed first. */
    val goesInQuietly: Boolean get() = rootSeen() || silentAllowed()

    /** The modem was stopped by [handOver]; resume it if the build does not install. */
    @Volatile private var handedOver = false

    /** A newer build that downloads only on request (auto-download off, or [roaming]); cleared once downloaded. */
    data class Waiting(val release: Release, val roaming: Boolean)

    private val _waiting = MutableStateFlow<Waiting?>(null)
    val waiting: StateFlow<Waiting?> = _waiting

    /** Downloads the waiting build now, on any network. */
    fun downloadNow() {
        if (!enabled) return
        val release = _waiting.value?.release ?: known ?: return
        if (ready() == null) download(release)
    }

    /** Code of the dismissed build: not offered again in this run, but it still installs on close or next start. */
    private val _dismissed = MutableStateFlow(0L)
    val dismissed: StateFlow<Long> = _dismissed

    fun dismiss(release: Release) {
        _dismissed.value = release.code
    }

    /**
     * Installs the downloaded build now and reopens the app in it. On a silent install (root, or Android 12+) the modem
     * stops first and its log closes cleanly; the next log continues from it. When Android asks, the log keeps running
     * until the user agrees (Android then ends the app as on any exit), so declining never leaves the modem stopped.
     */
    fun restartNow() {
        if (!enabled) return
        val release = ready() ?: return
        if (_status.value is UpdateStatus.Installing) return
        _restart.value = Restart(release)
        _status.value = UpdateStatus.Installing(release)
        scope.launch(Dispatchers.IO) {
            if (goesInQuietly) {
                handedOver = true
                runCatching { withTimeoutOrNull(HANDOVER_MS) { handOver(release)?.join() } }
                    .onFailure { Log.w(TAG, "log hand-over before ${release.name}", it) }
            }
            Log.i(TAG, "restart into ${release.name} (${release.code})")
            install(release, mayAsk = true, relaunch = true)
        }
    }

    /** The restart did not reach the new build: mark it [failed] or clear it; resume the modem if it was stopped. */
    private fun restartOver(failed: Boolean) {
        val going = _restart.value?.takeIf { !it.failed } ?: return
        _restart.value = if (failed) going.copy(failed = true) else null
        if (handedOver) {
            handedOver = false
            runCatching { resume() }
        }
    }

    private fun installWhenIdle() {
        if (closing?.isActive == true) return
        closing = scope.launch(Dispatchers.IO) {
            delay(CLOSE_GRACE_MS)
            // Retry later while the modem is read in the background or a speed test or script runs.
            repeat(IDLE_TRIES) {
                val release = ready() ?: return@launch
                if (closedAt == 0L || !(rootSeen() || silentAllowed()) || _status.value is UpdateStatus.Installing) return@launch
                if (!busy() && !modemServiceRunning()) {
                    install(release, mayAsk = false)
                    return@launch
                }
                delay(CLOSE_GRACE_MS)
            }
        }
    }

    /** True while the modem's foreground service runs: the app is in use even when not visible. */
    private fun modemServiceRunning(): Boolean = runCatching {
        @Suppress("DEPRECATION")
        context.getSystemService(android.app.ActivityManager::class.java)?.getRunningServices(64)
            ?.any { it.service.packageName == context.packageName && it.service.className == com.efira.app.modem.ModemService::class.java.name && it.started } == true
    }.getOrDefault(false)

    /** Hands the APK to Android's installer. [mayAsk]: a system prompt is acceptable (the user is looking). */
    private fun install(release: Release, mayAsk: Boolean, relaunch: Boolean = false) {
        if (!File(dir, "efira-${release.code}.apk").isFile) {
            if (_restart.value?.failed == false) installFailed()
            return
        }
        if (committed == release.code && !mayAsk) return
        _status.value = UpdateStatus.Installing(release)
        scope.launch(Dispatchers.IO) {
            // With root, install via pm without any prompt; if that fails, fall back to the package installer.
            if (rootSeen() && rootInstall(release, relaunch)) return@launch
            runCatching {
                val id = prepare(release) ?: error("no session")
                commit(id, mayAsk, relaunch)
                Log.i(TAG, "install ${release.name} committed (ask $mayAsk, relaunch $relaunch)")
            }.onFailure {
                Log.w(TAG, "install ${release.name}", it)
                installFailed()
            }
        }
    }

    /**
     * Writes the downloaded build into an installer session ahead of time. The session lives in the system, so on close
     * only the commit is left: launchers (Pixel, MIUI) kill a swiped-away app at once, with no time to copy 16 MB.
     * Reuses a session already written.
     */
    @Synchronized
    private fun prepare(release: Release): Int? {
        val installer = context.packageManager.packageInstaller
        val known = prefs.getInt(KEY_SESSION, -1)
        if (known >= 0 && prefs.getLong(KEY_SESSION_CODE, 0L) == release.code) {
            val info = installer.getSessionInfo(known)
            // Android reports a fully staged session as progress 0.8.
            if (info != null && !info.committed && info.progress >= 0.79f) return known
        }
        // Abandon sessions an earlier run never committed (another build, or killed while writing).
        installer.mySessions.filter { !it.committed }.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val file = File(dir, "efira-${release.code}.apk")
        if (!file.isFile) return null
        val profile = profileOf(release.code)
        val id = runCatching { writeSession(file, profile) }.getOrElse { e ->
            if (profile == null) throw e
            Log.w(TAG, "session with the profile", e)
            withoutProfile(release.code)
            writeSession(file, null)
        }
        prefs.edit().putInt(KEY_SESSION, id).putLong(KEY_SESSION_CODE, release.code).commit()
        return id
    }

    /** Creates a session with the APK and, if given, its profile (base.dm, see [DexMetadata]). */
    private fun writeSession(file: File, profile: File?): Int {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length() + (profile?.length() ?: 0L))
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
        }
        val id = installer.createSession(params)
        runCatching {
            installer.openSession(id).use { session ->
                for ((name, from) in listOfNotNull("base.apk" to file, profile?.let { "base.dm" to it })) {
                    session.openWrite(name, 0, from.length()).use { out ->
                        from.inputStream().use { it.copyTo(out, 256 * 1024) }
                        session.fsync(out)
                    }
                }
                session.setStagingProgress(1f)
            }
        }.onFailure { runCatching { installer.abandonSession(id) } }.getOrThrow()
        return id
    }

    /**
     * The build's profile (base.dm) so its first run is compiled ([DexMetadata]); created if [make] and missing. Null
     * if there is none or this build failed to install with it.
     */
    private fun profileOf(code: Long, make: Boolean = true): File? {
        if (prefs.getLong(KEY_NO_PROFILE, 0L) == code) return null
        val dm = File(dir, "efira-$code.dm")
        if (dm.isFile || !make) return dm.takeIf { it.isFile }
        synchronized(profileLock) { return dm.takeIf { it.isFile || DexMetadata.write(context, File(dir, "efira-$code.apk"), it) } }
    }

    /** This build failed to install with its profile: install it without one. */
    private fun withoutProfile(code: Long) {
        prefs.edit().putLong(KEY_NO_PROFILE, code).apply()
        File(dir, "efira-$code.dm").delete()
    }

    private val profileLock = Any()

    /**
     * True if root was granted for the modem in an earlier run. Updates then install via `pm install` as root: no
     * installer prompt and no Play Protect check, on any Android. The updater never triggers a root prompt itself.
     */
    private fun rootSeen(): Boolean = prefs.getBoolean(KEY_ROOT, false)

    /**
     * A detached root shell command (`setsid`, a child of the root manager, not of this app) that outlives this
     * process, logs `pm`'s answer, and on success reopens the app when [relaunch]. The shell reopens it, not
     * [UpdatedReceiver], because MIUI blocks MY_PACKAGE_REPLACED starts without its "Autostart" permission. Body:
     * [RootInstall.script].
     */
    private fun rootInstallScript(file: File, profile: File?, relaunch: Boolean, pauseSec: Int = 0): String {
        // Start twice, 2 s apart: MIUI stops the app again while handling the replaced package and shows its installer
        // page. A second start of an app already on top does nothing.
        val start = "am start -n ${context.packageName}/${com.efira.app.MainActivity::class.java.name} >/dev/null 2>&1"
        val open = if (relaunch) "$start; sleep 2; $start" else ":"
        val pause = if (pauseSec > 0) "sleep $pauseSec; " else ""
        val script = pause + RootInstall.script(context.packageName, file.absolutePath, file.length(), profile?.absolutePath, profile?.length() ?: 0L, TAG, open, waitForCode = relaunch)
        return "setsid sh -c '$script' </dev/null >/dev/null 2>&1 &"
    }

    /**
     * Installs as root. Success replaces the app and ends this process, so still running after [ROOT_INSTALL_WAIT_MS]
     * means it failed (see the log): returns false and the package installer is tried.
     */
    private fun rootInstall(release: Release, relaunch: Boolean): Boolean {
        val file = File(dir, "efira-${release.code}.apk")
        if (!file.isFile) return false
        prefs.edit().putBoolean(KEY_RELAUNCH, false).commit()
        Log.i(TAG, "install ${release.name} as root (relaunch $relaunch)")
        // Relaunching on a phone too slow to compile in time: without the profile, the code is compiled only once.
        val profile = profileOf(release.code).takeUnless { relaunch && slowToCompile() }
        val started = RootShell.run(rootInstallScript(file, profile, relaunch), timeoutMs = 5_000)?.code == 0
        if (!started) {
            Log.w(TAG, "root shell for ${release.name} did not start")
            return false
        }
        committed = release.code
        Thread.sleep(ROOT_INSTALL_WAIT_MS)
        committed = 0L
        Log.w(TAG, "root install of ${release.name} did not replace the app")
        return false
    }

    /** Code of the build already handed to Android in this run; close and swipe both arrive, so install only once. */
    @Volatile private var committed = 0L

    /** Commits the written session; a single quick call. */
    private fun commit(id: Int, mayAsk: Boolean, relaunch: Boolean) {
        committed = prefs.getLong(KEY_SESSION_CODE, 0L)
        // Read by UpdatedReceiver on MY_PACKAGE_REPLACED.
        prefs.edit().putBoolean(KEY_RELAUNCH, relaunch).remove(KEY_SESSION).commit()
        context.packageManager.packageInstaller.openSession(id).use { it.commit(statusReceiver(mayAsk)) }
    }

    /**
     * The app was swiped away from recents (the modem service hears it first) and the launcher is about to kill the
     * process, so a written session is committed now, on this thread. The modem log ends as it would anyway.
     */
    fun taskRemoved() {
        if (!enabled) return
        val release = ready() ?: return
        if (busy()) return
        if (rootSeen()) {
            // A detached root shell (setsid) outlives the launcher killing this process.
            val file = File(dir, "efira-${release.code}.apk")
            val started = file.isFile && runCatching {
                RootShell.run(rootInstallScript(file, profileOf(release.code, make = false), relaunch = false, pauseSec = 1), timeoutMs = 3_000)?.code == 0
            }.getOrDefault(false)
            if (started) {
                committed = release.code
                _status.value = UpdateStatus.Installing(release)
                Log.i(TAG, "install ${release.name} handed to root on swipe")
                return
            }
        }
        if (!silentAllowed()) return
        val id = prefs.getInt(KEY_SESSION, -1)
        if (id < 0 || prefs.getLong(KEY_SESSION_CODE, 0L) != release.code) return
        runCatching { commit(id, mayAsk = false, relaunch = false) }
            .onSuccess {
                _status.value = UpdateStatus.Installing(release)
                Log.i(TAG, "install ${release.name} committed on swipe")
            }
            .onFailure { Log.w(TAG, "commit on swipe", it) }
    }

    private fun statusReceiver(mayAsk: Boolean): android.content.IntentSender {
        val intent = Intent(context, UpdateStatusReceiver::class.java).putExtra(UpdateStatusReceiver.EXTRA_MAY_ASK, mayAsk)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, if (mayAsk) 1 else 0, intent, flags).intentSender
    }

    /**
     * Android rejected the build: if it was sent with its profile, retries without it (true). A profile must never
     * block an update.
     */
    internal fun retryWithoutProfile(mayAsk: Boolean): Boolean {
        val release = ready() ?: return false
        if (profileOf(release.code, make = false) == null) return false
        Log.w(TAG, "install ${release.name} again without the profile")
        withoutProfile(release.code)
        committed = 0L
        install(release, mayAsk, prefs.getBoolean(KEY_RELAUNCH, false))
        return true
    }

    /** A commit did not install (success ends this process and never reaches here). */
    internal fun installFailed(askedUser: Boolean = false) {
        committed = 0L
        prefs.edit().putBoolean(KEY_RELAUNCH, false).apply()
        // After MAX_FAILS refusals not caused by the user, delete the file; the next check downloads it again.
        if (!askedUser) {
            val fails = prefs.getInt(KEY_FAILS, 0) + 1
            prefs.edit().putInt(KEY_FAILS, fails).apply()
            if (fails >= MAX_FAILS) {
                ready()?.let { File(dir, it.file).delete() }
                prefs.edit().remove(KEY_READY_CODE).remove(KEY_READY_NAME).remove(KEY_FAILS).apply()
                nextCheck = 0L
            }
        }
        val release = ready()
        _status.value = when {
            release == null -> UpdateStatus.Failed(Failure.INSTALL)
            askedUser -> UpdateStatus.Ready(release, silentAllowed())
            else -> UpdateStatus.Failed(Failure.INSTALL)
        }
        restartOver(failed = !askedUser)
    }

    /** Android needs the user's confirmation and nobody is looking: wait for the next start or a manual install. */
    internal fun installNeedsUser() {
        committed = 0L
        prefs.edit().putBoolean(KEY_RELAUNCH, false).putLong(KEY_REFUSED, prefs.getLong(KEY_READY_CODE, 0L)).apply()
        ready()?.let { _status.value = UpdateStatus.Ready(it, false) }
        restartOver(failed = false)
    }

    /** True on a validated, metered, roaming network: no automatic download there. */
    private fun roaming(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
    }

    /**
     * A network the update may download on by itself: any validated one except roaming mobile. Data Saver and
     * background data limits are left to Android, which applies them only in the background. Not using
     * `restrictBackgroundStatus`: it reports restricted even while the app is open.
     */
    private fun networkFits(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
    }

    /** True if the APK is this package, signed with this app's key (Android would refuse anything else anyway). */
    private fun signedLikeThisApp(apk: File): Boolean {
        val pm = context.packageManager
        // Android 9 leaves signingInfo empty for getPackageArchiveInfo, so use the old signatures there.
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val theirs = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        if (theirs.packageName != context.packageName) return false
        val mine = pm.getPackageInfo(context.packageName, flags)
        fun signers(info: android.content.pm.PackageInfo): Set<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet()
            } else {
                @Suppress("DEPRECATION") info.signatures.orEmpty().map { it.toCharsString() }.toSet()
            }
        val a = signers(theirs)
        return a.isNotEmpty() && a == signers(mine)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "EfiraUpdate"
        /**
         * The channel's folder: the release one, or the debug channel's under a hard-to-guess name (from
         * local.properties at build time, see app/build.gradle.kts), which release builds never read.
         */
        val DOWNLOAD_BASE: String = BuildConfig.UPDATE_BASE
        private val MANIFEST_URL = DOWNLOAD_BASE + "version.json"
        private val AGENT = "Efira/${BuildConfig.VERSION_NAME} (Android)"
        private val FILE_NAME = Regex("efira-[0-9A-Za-z.\\-]+\\.apk")
        private val APK_CODE = Regex("^efira-(\\d+)\\.(apk(\\.part)?|dm)$")

        private const val FIRST_CHECK_DELAY_MS = 8_000L
        private const val TICK_MS = 15 * 60_000L
        private const val RETRY_MS = 60_000L
        private const val CHECK_EVERY_MS = 6 * 3600_000L
        /** Time for the modem log to take its last sample and close after exit or swipe, before installing. */
        private const val CLOSE_GRACE_MS = 5_000L
        private const val IDLE_TRIES = 12
        /** An update installed this recently may still be compiling; wait at most COMPILE_WAIT_MS, polling. */
        private const val COMPILE_RECENT_MS = 60_000L
        private const val COMPILE_WAIT_MS = 9_000L
        private const val SLOW_FOR_MS = 90 * 24 * 3600_000L
        private const val COMPILE_LOOK_MS = 250L
        /** Polls in a row that must see compilation done; the odex is whole about a second before the compiler ends. */
        private const val COMPILED_LOOKS = 4
        /** A root install that has not ended this process by then has failed. */
        private const val ROOT_INSTALL_WAIT_MS = 90_000L
        /** Longest wait for the modem log to close before a restart install (last raw-log sample, then the file). */
        private const val HANDOVER_MS = 5_000L

        /** The last version.json "changes" array, as received. */
        private const val KEY_CHANGES = "changes"
        private const val KEY_READY_CODE = "readyCode"
        private const val KEY_READY_NAME = "readyName"
        private const val KEY_ASKED = "askedCode"
        /** The installer session the ready build is written into, and that build's code. */
        private const val KEY_SESSION = "session"
        private const val KEY_SESSION_CODE = "sessionCode"
        /** The build Android would not install silently (it asked the user). */
        private const val KEY_REFUSED = "refusedCode"
        private const val KEY_FAILS = "fails"
        /** The build that failed to install with its profile. */
        private const val KEY_NO_PROFILE = "noProfileCode"
        private const val KEY_OPENED = "openedCode"
        /** When waiting for an update's compilation last timed out. */
        private const val KEY_SLOW_AT = "slowAt"
        private const val MAX_FAILS = 2
        internal const val KEY_RELAUNCH = "relaunch"
        internal const val KEY_ROOT = "root"

        internal fun prefs(context: Context) = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    }
}

/** Receives Android's result for a committed install. */
class UpdateStatusReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? com.efira.app.EfiraApp ?: return
        val updater = app.services.updater
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (intent.getBooleanExtra(EXTRA_MAY_ASK, false) && confirm != null) {
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { updater.installNeedsUser() }
                    updater.installFailed(askedUser = true)
                } else {
                    // Nobody is looking: abandon the session; the update waits for the next start or a manual install.
                    val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                    if (session >= 0) runCatching { context.packageManager.packageInstaller.abandonSession(session) }
                    updater.installNeedsUser()
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                Log.w("EfiraUpdate", "install status $status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                // Android rejected the files; an unreadable profile gives STATUS_FAILURE_INVALID.
                val unfit = status == PackageInstaller.STATUS_FAILURE || status == PackageInstaller.STATUS_FAILURE_INVALID
                if (unfit && updater.retryWithoutProfile(intent.getBooleanExtra(EXTRA_MAY_ASK, false))) return
                updater.installFailed(askedUser = status == PackageInstaller.STATUS_FAILURE_ABORTED)
            }
        }
    }

    companion object {
        const val EXTRA_MAY_ASK = "com.efira.app.update.MAY_ASK"
    }
}

/**
 * Runs after the app was replaced by its update. If the update was installed at start (the user had just opened the
 * app), reopens the app where Android allows.
 */
class UpdatedReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = Updater.prefs(context)
        val relaunch = prefs.getBoolean(Updater.KEY_RELAUNCH, false)
        prefs.edit().putBoolean(Updater.KEY_RELAUNCH, false).apply()
        Log.i("EfiraUpdate", "updated to ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), relaunch $relaunch")
        if (!relaunch) return
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        if (prefs.getBoolean(Updater.KEY_ROOT, false)) {
            // A root shell may start an activity at any time; a background app may not.
            val pending = goAsync()
            Thread {
                val component = launch.component?.flattenToShortString()
                val answer = component?.let { runCatching { RootShell.run("am start -n $it", timeoutMs = 10_000) }.getOrNull() }
                if (answer?.code != 0) runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                pending.finish()
            }.start()
            return
        }
        runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w("EfiraUpdate", "relaunch", it) }
    }
}

/**
 * True once the session is committed. isCommitted is API 29+; on Android 9 the closest is isActive, since a written and
 * closed session stays inactive until it is committed.
 */
private val PackageInstaller.SessionInfo.committed: Boolean
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isCommitted else isActive
