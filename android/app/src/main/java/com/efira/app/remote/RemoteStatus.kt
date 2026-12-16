package com.efira.app.remote

import android.os.SystemClock
import android.util.Log
import com.efira.app.EfiraApp
import com.efira.app.modem.ModemMonitor
import com.efira.app.modem.log.ModemSession
import com.efira.app.speedtest.ActiveStep
import com.efira.app.speedtest.BothSims
import com.efira.app.speedtest.PingResult
import com.efira.app.speedtest.Script
import com.efira.app.speedtest.ScriptRun
import com.efira.app.speedtest.ScriptState
import com.efira.app.speedtest.ScriptStep
import com.efira.app.speedtest.SpeedOptions
import com.efira.app.speedtest.SpeedResult
import com.efira.app.speedtest.SpeedTestState
import com.efira.app.speedtest.StepKind
import com.efira.app.speedtest.StepResult
import com.efira.app.speedtest.pathLabel
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * The app's state for a client watching over USB ([RemoteCommands]): the running speed test and script
 * (dial value, phase, curves, each step), the current log, and the last command. Written to
 * `<external files>/remote/status.json` (shell path: `/sdcard/Android/data/<package>/files/remote/status.json`),
 * replaced atomically each time so a reader always gets a whole file: every 200 ms while a test or script runs (the
 * dial's step), every second otherwise, and only while the client's lease is fresh ([watch]). When it expires the file
 * holds only `"watching": false`. A snapshot says until when it is valid (`until`, phone clock); one read after that is
 * stale (a process killed in between could not clear it).
 *
 * Without the modem being read nothing keeps the process alive: Android freezes it about 10 s after the last command.
 * The file is then written only until [IDLE_AWAKE_MS] after the client's last command (its `watch` every 5 s keeps it
 * going) and cleared before the freeze; a process that finds it uncleared when the client returns clears it.
 *
 * Only flow values are read; modem readings are not collected here, so watching keeps nothing awake. No phone numbers
 * (a call step's number is cut to its last two digits), no passwords in addresses, no SIM or phone identities.
 */
object RemoteStatus {
    const val VERSION = 1

    /** Elapsed realtime the lease ends at. */
    @Volatile
    private var until = 0L
    private var loop: Job? = null
    private var seq = 0L

    /** Elapsed realtime of the client's last command. */
    @Volatile
    private var heardAt = 0L

    /** True once the folder was tidied in this process (old answers, a status left by an earlier process). */
    @Volatile
    private var tidied = false

    @Volatile
    private var last: JsonObject? = null

    /** Logs failures in this package's coroutines and keeps the app (above all its modem log) running. */
    internal val guard = CoroutineExceptionHandler { _, e -> Log.w(TAG, "remote: ${e.javaClass.simpleName}: ${e.message}") }

    fun dir(app: EfiraApp): File = File(app.getExternalFilesDir(null) ?: app.filesDir, "remote").apply { mkdirs() }

    fun file(app: EfiraApp): File = File(dir(app), "status.json")

    /** Ms left on the lease (0: nobody is watching). */
    val leftMs: Long get() = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0)

    /** The client watches for [ms] more (1 s … 2 min) from now; the file is written until then. */
    @Synchronized
    fun watch(app: EfiraApp, ms: Long) {
        until = maxOf(until, SystemClock.elapsedRealtime() + ms.coerceIn(MIN_LEASE_MS, MAX_LEASE_MS))
        if (loop?.isActive != true) loop = app.scope.launch(Dispatchers.IO + guard) { run(app) }
    }

    /** Ends the lease now: the file is cleared at once (the loop's wait is cut short). */
    @Synchronized
    fun unwatch() {
        until = 0
        loop?.cancel()
    }

    /**
     * A command arrived, so the client is present ([keepUntil]). The first one in a process, and every `hello`, also
     * tidies the folder ([tidy]) and returns true (the caller then tidies its own files).
     */
    fun heard(app: EfiraApp, cmd: String): Boolean {
        heardAt = SystemClock.elapsedRealtime()
        if (tidied && cmd != "hello") return false
        tidied = true
        app.scope.launch(Dispatchers.IO + guard) { tidy(app) }
        return true
    }

    /** Records the command just answered, for the next snapshot. */
    fun lastCommand(id: String, cmd: String, ok: Boolean, error: String?) {
        last = buildJsonObject {
            put("id", id)
            put("cmd", cmd)
            put("ok", ok)
            error?.let { put("error", it) }
            put("at", System.currentTimeMillis())
        }
    }

    /**
     * Until when the file is written: the lease's end, but without the modem being read (nothing prevents the freeze)
     * no later than [IDLE_AWAKE_MS] after the client's last command.
     */
    private fun keepUntil(app: EfiraApp): Long =
        if (app.services.modem.recording.value || busy(app)) until else minOf(until, heardAt + IDLE_AWAKE_MS)

    private suspend fun run(app: EfiraApp) {
        val me = currentCoroutineContext()[Job]
        var failures = 0
        try {
            while (SystemClock.elapsedRealtime() < keepUntil(app)) {
                // An unwritable file (storage full, folder gone) skips a step; the app goes on.
                val wrote = runCatching { write(app, snapshot(app, watching = true)) }.isSuccess
                failures = if (wrote) 0 else failures + 1
                if (failures >= MAX_FAILURES) {
                    until = 0
                    break
                }
                delay(if (busy(app)) BUSY_STEP_MS else IDLE_STEP_MS)
            }
        } finally {
            val again = synchronized(this) {
                // A newer loop took over (unwatch, then watch at once): it writes from now on.
                if (loop !== me) return@synchronized false
                loop = null
                if (SystemClock.elapsedRealtime() < keepUntil(app)) return@synchronized true
                // Lease over (or the process is ending): leave only "nobody is watching".
                runCatching { write(app, cleared(app)) }
                false
            }
            // Renewed between the last check and here: restart.
            if (again) watch(app, MIN_LEASE_MS)
            runCatching { forgetOld(app) }
        }
    }

    /**
     * Cleans the folder for nobody watching: deletes old answers and sent files, and clears the status if an earlier
     * process left a snapshot (killed, frozen, or updated while watched).
     */
    private fun tidy(app: EfiraApp) {
        forgetOld(app)
        synchronized(this) {
            if (until > SystemClock.elapsedRealtime() || loop?.isActive == true) return
            val file = file(app)
            if (!file.isFile) return
            val text = runCatching { file.readText() }.getOrNull() ?: return
            if (!text.contains("\"watching\":false")) write(app, cleared(app))
        }
    }

    /** Deletes answers (`reply-*`) and sent scripts (`in-*`) older than [KEPT_MS]: the client has read them or left. */
    internal fun forgetOld(app: EfiraApp) {
        val old = System.currentTimeMillis() - KEPT_MS
        dir(app).listFiles()?.forEach {
            if ((it.name.startsWith("reply-") || it.name.startsWith("in-")) && it.lastModified() < old) it.delete()
        }
    }

    private fun busy(app: EfiraApp): Boolean = app.services.speedTests.state.value.running || app.services.scripts.state.value.running

    @Synchronized
    private fun next(): Long = ++seq

    /** One writer at a time (the loop, its end, [tidy]): they share the temp file. */
    @Synchronized
    private fun write(app: EfiraApp, json: JsonObject) {
        val target = file(app)
        val tmp = File(target.parentFile, "status.json.tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    private fun cleared(app: EfiraApp): JsonObject = buildJsonObject {
        put("v", VERSION)
        put("seq", next())
        put("at", System.currentTimeMillis())
        put("uptime", SystemClock.elapsedRealtime())
        put("pkg", app.packageName)
        put("watching", false)
    }

    /**
     * The app's current state, for the file ([watching]: numbered, with `until`) or as the `status` command's answer
     * (not numbered; its `seq` is the file's last).
     */
    fun snapshot(app: EfiraApp, watching: Boolean = false): JsonObject {
        val services = app.services
        val modem = services.modem
        val speed = services.speedTests.state.value
        val script = services.scripts.state.value
        val now = System.currentTimeMillis()
        val uptime = SystemClock.elapsedRealtime()
        return buildJsonObject {
            put("v", VERSION)
            put("seq", if (watching) next() else synchronized(this@RemoteStatus) { seq })
            put("at", now)
            put("uptime", uptime)
            put("pkg", app.packageName)
            put("watching", watching || leftMs > 0)
            put("leaseMs", leftMs)
            if (watching) put("until", now + (keepUntil(app) - uptime).coerceAtLeast(0))
            put("recording", modem.recording.value)
            put("busy", speed.running || script.running)
            modem.session.value?.let { put("log", logJson(modem, it)) }
            put("speed", speedJson(speed))
            services.speedTests.both.value?.let { put("both", bothJson(it)) }
            put("script", scriptJson(script))
            last?.let { put("lastCommand", it) }
        }
    }

    internal fun logJson(modem: ModemMonitor, session: ModemSession): JsonObject = buildJsonObject {
        val file = session.file
        put("file", file.path)
        put("name", file.nameWithoutExtension)
        put("saved", modem.logs.isSaved(file))
        modem.logs.folderOf(file)?.let { put("folder", it) }
        if (session.firstAt > 0) put("firstAt", session.firstAt)
        if (session.lastAt > 0) put("lastAt", session.lastAt)
        put("bytes", file.length())
    }

    internal fun optionsJson(options: SpeedOptions): JsonObject = buildJsonObject {
        put("cellular", options.cellularOnly)
        put("streams", options.streams)
        put("down", range(options.down))
        put("up", range(options.up))
        put("unit", options.unit.key)
    }

    private fun speedJson(state: SpeedTestState): JsonObject = buildJsonObject {
        put("phase", state.phase.name.lowercase())
        put("running", state.running)
        state.server?.let { put("server", it.toJson()) }
        state.where?.let { put("where", it) }
        state.transport?.let { put("transport", it.key) }
        state.ping?.let { put("ping", pingJson(it)) }
        num("pingLive", state.pingLive)
        state.downPing?.let { put("downPing", pingJson(it)) }
        state.upPing?.let { put("upPing", pingJson(it)) }
        num("latencyLive", state.latencyLive)
        num("liveBps", state.liveBps)
        num("progress", state.progress.toDouble())
        num("downBps", state.downBps)
        num("upBps", state.upBps)
        num("downPeak", state.downPeak)
        num("upPeak", state.upPeak)
        num("downAverage", state.downAverage)
        num("upAverage", state.upAverage)
        state.downBytes?.let { put("downBytes", it) }
        state.upBytes?.let { put("upBytes", it) }
        put("autoStreams", state.autoStreams)
        state.streamsLive?.let { put("streamsLive", it) }
        put("downSeconds", range(state.downSeconds))
        put("upSeconds", range(state.upSeconds))
        curve("down", state.downCurve)
        curve("up", state.upCurve)
        state.cell?.let { put("cell", it.toJson()) }
        state.failure?.let { put("failure", it.name.lowercase()) }
        state.detail?.let { put("detail", it) }
        if (state.startedAt > 0) put("startedAt", state.startedAt)
        if (state.endedAt > 0) put("endedAt", state.endedAt)
        state.result?.let { put("result", it.toJson()) }
    }

    /**
     * A curve as history stores it (at most 150 points, each the mean of the samples it covers: SpeedResult.squeeze),
     * with each point's duration: the dial's 200 ms, or a whole multiple once squeezed.
     */
    private fun JsonObjectBuilder.curve(name: String, points: List<Float>) {
        val squeezed = SpeedResult.squeeze(points)
        put("${name}Curve", buildJsonArray { squeezed.forEach { add(JsonPrimitive(if (it.isFinite()) Math.round(it * 10) / 10f else -1f)) } })
        put("${name}CurveStepMs", CURVE_STEP_MS * (if (points.size <= CURVE_POINTS) 1 else (points.size + CURVE_POINTS - 1) / CURVE_POINTS))
        put("${name}CurveCount", points.size)
    }

    private fun bothJson(both: BothSims): JsonObject = buildJsonObject {
        put("slots", buildJsonArray { both.slots.forEach { add(JsonPrimitive(it)) } })
        both.current?.let { put("current", it) }
        put("moving", both.moving)
        both.last?.let { put("last", it) }
        put("networks", buildJsonObject { both.networks.forEach { (slot, name) -> put(slot.toString(), name) } })
        put("results", buildJsonObject { both.results.forEach { (slot, result) -> put(slot.toString(), result.toJson()) } })
        put("started", both.started)
    }

    private fun scriptJson(state: ScriptState): JsonObject = buildJsonObject {
        state.script?.let { script ->
            put("id", script.id)
            put("name", script.name)
            put("steps", script.leafCount)
            put("repeat", script.repeat)
        }
        put("running", state.running)
        put("round", state.round)
        put("bytes", state.bytes)
        if (state.startedAt > 0) put("startedAt", state.startedAt)
        if (state.endedAt > 0) put("endedAt", state.endedAt)
        state.end?.let { put("end", it.key) }
        state.detail?.let { put("detail", it) }
        put("active", buildJsonArray { state.active.forEach { add(activeJson(it)) } })
        put("resultsCount", state.results.size)
        put("results", buildJsonArray { state.results.takeLast(STATUS_RESULTS).forEach { add(masked(it).toJson()) } })
    }

    private fun activeJson(step: ActiveStep): JsonObject = buildJsonObject {
        put("path", pathLabel(step.path))
        put("kind", step.kind.key)
        put("repeat", step.repeat)
        put("repeats", step.repeats)
        step.target?.let { put("target", if (step.kind == StepKind.CALL) maskNumber(it) else it) }
        num("liveBps", step.liveBps)
        step.phase?.let { put("phase", it.name.lowercase()) }
        num("pingMs", step.pingMs)
        if (step.kind == StepKind.PING) {
            put("sent", step.sent)
            put("received", step.received)
        }
        step.progress?.let { num("progress", it.toDouble()) }
        step.seconds?.let { put("seconds", it) }
        if (step.waiting) put("waiting", true)
        step.call?.let { put("call", it.name.lowercase()) }
    }

    private fun pingJson(ping: PingResult): JsonObject = buildJsonObject {
        num("ms", ping.ms)
        num("jitter", ping.jitterMs)
        num("min", ping.minMs)
        num("max", ping.maxMs)
    }

    private fun range(range: IntRange): JsonArray = buildJsonArray {
        add(JsonPrimitive(range.first))
        add(JsonPrimitive(range.last))
    }

    /** Writes [value] only if finite (JSON has no NaN). */
    private fun JsonObjectBuilder.num(key: String, value: Double?) {
        if (value != null && value.isFinite()) put(key, value)
    }

    // ───────────── Phone numbers stay on the phone ─────────────

    /** A phone number as written to the status: its last two digits. */
    fun maskNumber(number: String): String {
        val digits = number.filter { it.isDigit() }
        return MASK + digits.takeLast(2).takeIf { digits.length > 4 }.orEmpty()
    }

    fun masked(step: ScriptStep): ScriptStep = when (step.kind) {
        StepKind.CALL -> step.copy(number = if (step.number.isEmpty()) "" else maskNumber(step.number))
        StepKind.GROUP -> step.copy(steps = step.steps.map(::masked))
        else -> if (step.urls.any { PASSWORD.containsMatchIn(it) }) step.copy(urls = step.urls.map(::maskPassword)) else step
    }

    /** Replaces an address's password (`ftp://user:password@host/…`) with [MASK]; the rest is kept. */
    fun maskPassword(url: String): String = PASSWORD.replace(url) { "${it.groupValues[1]}:$MASK@" }

    fun masked(script: Script): Script = script.copy(steps = script.steps.map(::masked))

    fun masked(result: StepResult): StepResult = if (result.kind == StepKind.CALL && result.target != null) result.copy(target = maskNumber(result.target)) else result

    fun masked(run: ScriptRun): ScriptRun = run.copy(results = run.results.map(::masked))

    /**
     * Detects text sent back as written to the status, with a call's number ("number") or an address's password
     * ("password") masked: importing it would lose them. Null if nothing is masked.
     */
    fun maskedIn(element: JsonElement): String? = when (element) {
        is JsonObject -> element.entries.firstNotNullOfOrNull { (key, value) ->
            when {
                key == "number" && value is JsonPrimitive && MASK in value.content -> "number"
                key == "urls" && value is JsonArray && value.any { it is JsonPrimitive && ":$MASK@" in it.content } -> "password"
                else -> maskedIn(value)
            }
        }
        is JsonArray -> element.firstNotNullOfOrNull(::maskedIn)
        else -> null
    }

    /** Placeholder for hidden digits or passwords. */
    const val MASK = "•••"

    /** `scheme://user:password@`: the password part. */
    private val PASSWORD = Regex("^([A-Za-z][A-Za-z0-9+.-]*://[^/@:]*):[^/@]*@")

    private const val TAG = "Efira"

    /** Without the modem being read: write until this long after the last command (the freeze comes at ~10 s). */
    private const val IDLE_AWAKE_MS = 8_000L

    /** Files handed to the client are kept this long. */
    internal const val KEPT_MS = 120_000L

    /** Consecutive write failures that end the lease (the next `watch` retries). */
    private const val MAX_FAILURES = 10

    private const val MIN_LEASE_MS = 1_000L
    private const val MAX_LEASE_MS = 120_000L

    /** Step while a test or script runs: the dial's own step (Meter.STEP_MS). */
    private const val BUSY_STEP_MS = 200L
    private const val IDLE_STEP_MS = 1_000L
    private const val STATUS_RESULTS = 50
    private const val CURVE_STEP_MS = 200
    /** Max curve points, as SpeedResult.squeeze keeps them. */
    private const val CURVE_POINTS = 150
}
