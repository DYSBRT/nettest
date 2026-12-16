package com.efira.app.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import com.efira.app.BuildConfig
import com.efira.app.EfiraApp
import com.efira.app.modem.ModemJournal
import com.efira.app.modem.ModemService
import com.efira.app.modem.SimControl
import com.efira.app.modem.log.LogStore
import com.efira.app.speedtest.Script
import com.efira.app.speedtest.ScriptStep
import com.efira.app.speedtest.ServerKind
import com.efira.app.speedtest.SpeedOptions
import com.efira.app.speedtest.SpeedProviders
import com.efira.app.speedtest.SpeedServer
import com.efira.app.speedtest.SpeedTestState
import com.efira.app.speedtest.SpeedTests
import com.efira.app.speedtest.StepKind
import com.efira.app.speedtest.Phase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Remote control over USB: a computer starts and stops speed tests and scripts, saves the log and adds notes to it,
 * while showing the phone's state ([RemoteStatus]). Only the shell (adb) or root may send (DUMP
 * permission, in the manifest):
 *
 *     adb shell am broadcast --receiver-foreground -n com.efira.app/com.efira.app.remote.RemoteCommands \
 *         --es id 7 --es cmd speedtest --es server cloudflare
 *
 * Every command answers at once in the broadcast result, which the shell prints as
 * `Broadcast completed: result=1, data="{…}"`: 1 done, 2 refused or failed, 3 answer later (in the file it names). An
 * answer longer than [INLINE_MAX] goes into `files/remote/reply-<id>.json`, and the result names it. Names and texts
 * may be sent as base64 (`--es nameB64 …`) to avoid shell quoting.
 *
 * What a command starts behaves as if started on the phone: the chosen server stays chosen, and a sent script stays in
 * the list (by name: sending it again replaces the one with that name). Long work starts only while the modem is read
 * in the background ([ModemMonitor.recording]: its service keeps the process alive); the client opens the app first
 * (`am start`), which starts it.
 */
class RemoteCommands : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? EfiraApp ?: return
        val received = SystemClock.elapsedRealtime()
        val id = intent.getStringExtra("id").orEmpty().filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(40)
        val cmd = intent.getStringExtra("cmd").orEmpty()
        val pending = goAsync()
        if (RemoteStatus.heard(app, cmd)) tidyOnce(app)
        // Timing and the broadcast result stay off the main thread, which may be busy drawing (a cold start's first
        // frame) past the broadcast's 10 s limit. The command itself runs on the main thread, as UI actions do.
        app.scope.launch(Dispatchers.Default + RemoteStatus.guard) {
            try {
                val work = app.scope.async(Dispatchers.Main) { answer(app, intent, cmd) }
                // An ordered broadcast blocks the ones after it (all system broadcasts on Android 13 and earlier), so
                // commands that may wait on the network answer later in a file after a short wait.
                val budget = (if (slow(cmd, intent)) SLOW_REPLY_MS else REPLY_MS) - (SystemClock.elapsedRealtime() - received)
                val reply = withTimeoutOrNull(budget.coerceAtLeast(1)) { work.await() }
                if (reply == null) {
                    // Too slow for the broadcast: write the answer to its file when ready.
                    val file = withContext(Dispatchers.IO) { replyFile(app, id) }
                    pending.setResult(LATER, buildJsonObject {
                        put("id", id)
                        put("ok", true)
                        put("later", true)
                        put("file", file.path)
                    }.toString(), null)
                    app.scope.launch(Dispatchers.Default + RemoteStatus.guard) {
                        val late = work.await()
                        val wrote = runCatching { withContext(Dispatchers.IO) { writeReply(app, file, late.json(id)) } }.isSuccess
                        RemoteStatus.lastCommand(id, cmd, late.ok && wrote, if (wrote) late.error else REPLY_FAILED)
                    }
                } else {
                    val text = reply.json(id).toString()
                    var ok = reply.ok
                    var error = reply.error
                    val data = if (text.length <= INLINE_MAX) text else withContext(Dispatchers.IO) {
                        val file = replyFile(app, id)
                        if (runCatching { writeReply(app, file, text) }.isSuccess) {
                            buildJsonObject {
                                put("id", id)
                                put("ok", reply.ok)
                                put("file", file.path)
                            }.toString()
                        } else {
                            ok = false
                            error = REPLY_FAILED
                            buildJsonObject {
                                put("id", id)
                                put("ok", false)
                                put("error", REPLY_FAILED)
                                put("detail", "the answer could not be written to the phone's storage")
                            }.toString()
                        }
                    }
                    pending.setResult(if (ok) DONE else REFUSED, data, null)
                    RemoteStatus.lastCommand(id, cmd, ok, error)
                }
            } finally {
                pending.finish()
            }
        }
    }

    /** Commands that may wait on the network or disk: they get a short wait, then answer later. */
    private fun slow(cmd: String, intent: Intent): Boolean = when (cmd) {
        "servers" -> intent.getBooleanExtra("ping", false) || intent.getStringExtra("provider").orEmpty() !in QUICK_LISTS
        "log" -> intent.getStringExtra("op") == "save"
        else -> false
    }

    /**
     * Once per process and on every `hello`: deletes a run-once script that an earlier process was killed before
     * deleting, and restores the selection from before it.
     */
    private fun tidyOnce(app: EfiraApp) {
        app.scope.launch(RemoteStatus.guard) {
            val scripts = app.services.scripts
            if (scripts.state.value.running) return@launch
            val left = scripts.scripts.value.filter { it.id.startsWith(ONCE_PREFIX) }.map { it.id }.toSet()
            if (left.isNotEmpty()) scripts.delete(left)
            restorePick(app)
        }
    }

    /**
     * Restores the script selection from before a run-once script (starting it selects it): the same id, even if that
     * script no longer exists (the selection then falls back to the first one, as usual).
     */
    private fun restorePick(app: EfiraApp) {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(PICK_BEFORE)) return
        val before = prefs.getString(PICK_BEFORE, null)
        if (!before.isNullOrEmpty()) app.services.scripts.select(before)
        prefs.edit().remove(PICK_BEFORE).apply()
    }

    private class Reply(val ok: Boolean, val body: JsonObject, val error: String? = null, val detail: String? = null) {
        fun json(id: String): JsonObject = buildJsonObject {
            put("id", id)
            put("ok", ok)
            error?.let { put("error", it) }
            detail?.let { put("detail", it) }
            body.forEach { (key, value) -> put(key, value) }
        }
    }

    /** A refused command: [code] for the client, [detail] for a human. */
    private class Refused(val code: String, val detail: String? = null) : Exception(code)

    private suspend fun answer(app: EfiraApp, intent: Intent, cmd: String): Reply = try {
        Reply(true, handle(app, intent, cmd))
    } catch (e: Refused) {
        Reply(false, JsonObject(emptyMap()), e.code, e.detail)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Reply(false, JsonObject(emptyMap()), "failed", e.message ?: e.javaClass.simpleName)
    }

    private suspend fun handle(app: EfiraApp, intent: Intent, cmd: String): JsonObject {
        val services = app.services
        val tests = services.speedTests
        val scripts = services.scripts
        val modem = services.modem
        fun busy() = tests.state.value.running || scripts.state.value.running
        fun notBusy() {
            if (tests.state.value.running) throw Refused("busy", "a speed test is running")
            if (scripts.state.value.running) throw Refused("busy", "a script is running")
        }
        // Long work needs the modem service; without it the process is cached (and frozen) once the receiver returns.
        fun needRecording() {
            if (!modem.recording.value) throw Refused("not_recording", "open the app first: the modem is not being read")
        }
        return when (cmd) {
            "hello" -> buildJsonObject {
                put("protocol", PROTOCOL)
                put("pkg", app.packageName)
                put("version", BuildConfig.VERSION_NAME)
                put("versionCode", BuildConfig.VERSION_CODE)
                put("commit", BuildConfig.COMMIT)
                put("debug", BuildConfig.DEBUG)
                put("sdk", Build.VERSION.SDK_INT)
                put("providers", buildJsonArray { SpeedProviders.all.forEach { add(JsonPrimitive(it.kind.key)) } })
                put("kinds", buildJsonArray { ServerKind.entries.forEach { add(JsonPrimitive(it.key)) } })
                put("recording", modem.recording.value)
                put("busy", busy())
                put("watching", RemoteStatus.leftMs > 0)
                put("dir", RemoteStatus.dir(app).path)
                put("status", RemoteStatus.file(app).path)
                put("server", tests.server().toJson())
                put("options", RemoteStatus.optionsJson(tests.options.value))
                modem.session.value?.let { put("log", RemoteStatus.logJson(modem, it)) }
                put("commands", buildJsonArray { COMMANDS.forEach { add(JsonPrimitive(it)) } })
            }

            "watch" -> {
                val ms = intent.getIntExtra("ms", DEFAULT_LEASE_MS)
                if (ms <= 0) RemoteStatus.unwatch() else RemoteStatus.watch(app, ms.toLong())
                buildJsonObject {
                    put("status", RemoteStatus.file(app).path)
                    put("leaseMs", if (ms <= 0) 0 else RemoteStatus.leftMs)
                }
            }

            "status" -> RemoteStatus.snapshot(app)

            // Choose server and options without starting a test.
            "options" -> {
                choose(app, intent)
                buildJsonObject {
                    put("server", tests.server().toJson())
                    put("options", RemoteStatus.optionsJson(tests.options.value))
                }
            }

            "speedtest" -> {
                needRecording()
                notBusy()
                choose(app, intent)
                val server = tests.server()
                tests.start()
                if (!tests.state.value.running) throw Refused("not_started")
                ModemJournal.event(JOURNAL, "speed test on ${server.name}")
                follow(app)
                RemoteStatus.watch(app, LEASE_MS)
                buildJsonObject {
                    put("started", true)
                    put("server", server.toJson())
                    put("options", RemoteStatus.optionsJson(tests.options.value))
                }
            }

            "both" -> {
                needRecording()
                notBusy()
                // As on the phone: two SIMs enabled and a way to switch data (startBoth fails silently otherwise).
                val control = SimControl(app)
                if (control.read().count { it.enabled } < 2 || control.route() == SimControl.Route.NONE) {
                    throw Refused("both_unavailable", "needs two SIMs on, and root or Shizuku")
                }
                choose(app, intent)
                val before = tests.both.value
                tests.startBoth()
                // Must be a new run (the previous one stays until the next start or reset).
                val both = tests.both.value?.takeIf { it !== before && tests.state.value.running } ?: throw Refused("not_started")
                ModemJournal.event(JOURNAL, "speed test on each SIM, ${tests.server().name}")
                followBoth(app)
                RemoteStatus.watch(app, LEASE_MS)
                buildJsonObject {
                    put("started", true)
                    put("slots", buildJsonArray { both.slots.forEach { add(JsonPrimitive(it)) } })
                    put("server", tests.server().toJson())
                }
            }

            "stop" -> {
                val test = tests.state.value.running
                val script = scripts.state.value.running
                tests.stop()
                scripts.stop()
                if (test || script) ModemJournal.event(JOURNAL, "stop")
                buildJsonObject {
                    put("test", test)
                    put("script", script)
                }
            }

            "reset" -> {
                tests.reset()
                scripts.dismiss()
                buildJsonObject { }
            }

            "servers" -> servers(app, intent)

            "scripts" -> {
                val list = scripts.scripts.value
                val selected = scripts.selected.value
                val permitted = scripts.callsPermitted()
                val running = scripts.state.value.running
                withContext(Dispatchers.Default) {
                    buildJsonObject {
                        selected?.let { put("selected", it) }
                        put("callsPermitted", permitted)
                        put("running", running)
                        put("scripts", buildJsonArray { list.forEach { add(scriptJson(it)) } })
                    }
                }
            }

            "script" -> try {
                needRecording()
                notBusy()
                runScript(app, intent)
            } finally {
                // A script pushed as a file is deleted after one read, run or not (it may contain full phone numbers).
                intent.getStringExtra("file")?.let { name -> withContext(Dispatchers.IO) { sentFile(app, name).delete() } }
            }

            "history" -> {
                val n = intent.getIntExtra("n", 10).coerceIn(0, 200)
                val speed = tests.history.value.take(n)
                val runs = scripts.runs.value.take(n)
                withContext(Dispatchers.Default) {
                    buildJsonObject {
                        put("speed", buildJsonArray { speed.forEach { add(it.toJson()) } })
                        put("runs", buildJsonArray { runs.forEach { add(RemoteStatus.masked(it).toJson()) } })
                    }
                }
            }

            "log" -> log(app, intent)

            // Adds a client line to the current log, among the app's own events.
            "note" -> {
                val note = text(intent, "text")?.replace(Regex("\\s+"), " ")?.trim()?.take(NOTE_MAX)
                if (note.isNullOrEmpty()) throw Refused("bad_argument", "text or textB64")
                if (modem.session.value == null) throw Refused("no_log", "no log is being written")
                ModemJournal.event(JOURNAL, note)
                buildJsonObject {
                    put("at", System.currentTimeMillis())
                    put("text", note)
                }
            }

            else -> throw Refused("unknown_command", cmd.take(40))
        }
    }

    /** Logs the result of a speed test started from here (tests started on the phone are not logged). */
    private fun follow(app: EfiraApp) {
        val tests = app.services.speedTests
        app.scope.launch(RemoteStatus.guard) {
            val ended = tests.state.first { !it.running }
            ModemJournal.event(JOURNAL, "speed test ${summary(ended)}")
        }
    }

    /** The same for a test on each SIM, once the last SIM is done. */
    private fun followBoth(app: EfiraApp) {
        val tests = app.services.speedTests
        app.scope.launch(RemoteStatus.guard) {
            val ended = tests.both.first { it == null || it.current == null } ?: return@launch
            val each = ended.slots.joinToString("; ") { slot ->
                val result = ended.results[slot]
                "SIM ${slot + 1} " + if (result == null) "not done" else listOfNotNull(
                    result.downBps?.let { String.format(Locale.US, "DL %.1f Mbit/s", it / 1e6) },
                    result.upBps?.let { String.format(Locale.US, "UL %.1f Mbit/s", it / 1e6) },
                ).joinToString(", ").ifEmpty { "done" }
            }
            ModemJournal.event(JOURNAL, "speed test on each SIM ${summary(tests.state.value).substringBefore(',')}: $each")
        }
    }

    // ───────────── Servers and options ─────────────

    /** Selects the requested server and options as on the phone (they stay selected); none requested: unchanged. */
    private suspend fun choose(app: EfiraApp, intent: Intent) {
        val tests = app.services.speedTests
        text(intent, "serverJson")?.let { sent ->
            val json = runCatching { Json.parseToJsonElement(sent).jsonObject }.getOrNull() ?: throw Refused("bad_argument", "serverJson is not a server")
            val server = SpeedServer.fromJson(json) ?: throw Refused("no_kind", "no servers of the kind \"${(json["kind"] as? JsonPrimitive)?.content}\"")
            pick(tests, server)
        } ?: intent.getStringExtra("server")?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
            val server = tests.servers.value.firstOrNull { it.id == id }
                ?: SpeedServer.CLOUDFLARE.takeIf { id == SpeedServer.CLOUDFLARE_ID }
                ?: listed[id]
                ?: if (id.startsWith(SpeedServer.LIBRESPEED_PREFIX)) tests.libreSpeedServers().firstOrNull { it.id == id } else null
            pick(tests, server ?: throw Refused("no_server", "no server $id: list them first (servers)"))
        }
        val now = tests.options.value
        val asked = OPTION_KEYS.any(intent::hasExtra)
        if (!asked) return
        val options = now.copy(
            cellularOnly = if (intent.hasExtra("cellular")) intent.getBooleanExtra("cellular", now.cellularOnly) else now.cellularOnly,
            streams = SpeedOptions.streams(intent.getIntExtra("streams", now.streams)),
            down = SpeedOptions.seconds(intent.getIntExtra("downMin", now.down.first), intent.getIntExtra("downMax", now.down.last)),
            up = SpeedOptions.seconds(intent.getIntExtra("upMin", now.up.first), intent.getIntExtra("upMax", now.up.last)),
        )
        if (options != now) tests.setOptions(options)
    }

    private fun pick(tests: SpeedTests, server: SpeedServer) {
        val provider = server.kind.provider
        when {
            tests.servers.value.any { it.id == server.id } -> tests.select(server.id)
            server.id == SpeedServer.CLOUDFLARE_ID -> tests.select(server.id)
            provider != null -> tests.selectFrom(provider, server)
            server.id.startsWith(SpeedServer.LIBRESPEED_PREFIX) -> tests.selectLibreSpeed(server)
            else -> throw Refused("no_server", "add the server on the phone first")
        }
    }

    private suspend fun servers(app: EfiraApp, intent: Intent): JsonObject {
        val tests = app.services.speedTests
        val provider = intent.getStringExtra("provider").orEmpty()
        val search = text(intent, "search").orEmpty().trim()
        // Ping per listed server, ms, when measured (null: no answer).
        val pings = HashMap<String, Double?>()

        suspend fun withPings(all: List<SpeedServer>): List<SpeedServer> = if (intent.getBooleanExtra("ping", false)) {
            // Nearest first, as on the phone (each ping over the phone's current network).
            pings += coroutineScope { all.map { async { it.id to tests.listPing(it) } }.awaitAll() }
            all.sortedBy { pings[it.id] ?: Double.MAX_VALUE }
        } else {
            for (server in all) tests.listPingKept(server.id)?.let { pings[server.id] = it.getOrNull() }
            all
        }

        val list: List<SpeedServer> = when (provider) {
            "", "phone" -> tests.servers.value
            SpeedServer.CLOUDFLARE_ID -> listOf(SpeedServer.CLOUDFLARE)
            ServerKind.LIBRESPEED.key ->
                withPings(tests.libreSpeedServers().filter { search.isEmpty() || it.name.contains(search, true) || it.location?.contains(search, true) == true })
            else -> {
                val found = SpeedProviders.all.firstOrNull { it.kind.key == provider } ?: throw Refused("no_provider", "no speed test provider $provider")
                val all = try {
                    tests.providerServers(found, search)
                } catch (e: java.io.IOException) {
                    throw Refused("list_failed", e.message ?: "the list did not come")
                }
                if (found.pingsList) withPings(all) else all
            }
        }
        list.forEach { remember(it) }
        return buildJsonObject {
            put("provider", provider.ifEmpty { "phone" })
            put("selected", tests.selected.value)
            put("servers", buildJsonArray {
                list.forEach { server ->
                    add(buildJsonObject {
                        server.toJson().forEach { (key, value) -> put(key, value) }
                        put("uploads", server.kind.uploads)
                        if (server.id in pings) put("ping", pings[server.id]?.let { Math.round(it * 10) / 10.0 })
                    })
                }
            })
        }
    }

    private fun remember(server: SpeedServer) {
        if (listed.size > LISTED_MAX) listed.clear()
        listed[server.id] = server
    }

    // ───────────── Scripts ─────────────

    /** The `script` command after its checks: finds or imports the script and starts it. */
    private suspend fun runScript(app: EfiraApp, intent: Intent): JsonObject {
        val scripts = app.services.scripts
        val (script, once) = scriptOf(app, intent)
        try {
            if (script.leafCount == 0) throw Refused("empty_script", "the script has no steps")
            if (hasCalls(script.steps) && !scripts.callsPermitted()) {
                throw Refused("calls_not_permitted", "allow calls on the phone: run a script with calls there once")
            }
            if (once) {
                // Starting it selects it; save the previous selection on disk so it survives the process dying.
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (!prefs.contains(PICK_BEFORE)) prefs.edit().putString(PICK_BEFORE, scripts.selected.value.orEmpty()).apply()
            }
            scripts.start(script.id)
            if (!scripts.state.value.running) throw Refused("not_started")
        } catch (e: Exception) {
            if (once) {
                scripts.delete(script.id)
                restorePick(app)
            }
            throw e
        }
        // Run-once (save=false): listed while it runs, deleted after (its run stays in the history).
        if (once) app.scope.launch(RemoteStatus.guard) {
            scripts.state.first { !it.running }
            scripts.delete(script.id)
            restorePick(app)
        }
        RemoteStatus.watch(app, LEASE_MS)
        return buildJsonObject {
            put("started", true)
            put("kept", !once)
            put("script", scriptJson(script))
        }
    }

    /**
     * The script to run: a stored one by `sid` or `name`, or sent ones (`jsonB64`, `file`), stored first (replacing the
     * phone's script of the same name, else added). With `save=false` only the one to run is added, for its run; the
     * Boolean is then true (delete it afterwards).
     */
    private suspend fun scriptOf(app: EfiraApp, intent: Intent): Pair<Script, Boolean> {
        val scripts = app.services.scripts
        val sent = text(intent, "json") ?: intent.getStringExtra("file")?.let { name -> withContext(Dispatchers.IO) { readSent(app, name) } }
        if (sent == null) {
            val sid = intent.getStringExtra("sid")
            val name = text(intent, "name")
            val list = scripts.scripts.value
            val found = when {
                sid != null -> list.firstOrNull { it.id == sid }
                name != null -> list.firstOrNull { it.name == name }
                else -> throw Refused("bad_argument", "sid, name, jsonB64 or file")
            } ?: throw Refused("no_script", "no such script on the phone")
            return found to false
        }
        // Up to 1 MB of JSON: parse off the main thread.
        val (parsed, read) = withContext(Dispatchers.Default) {
            val parsed = runCatching { Json.parseToJsonElement(sent.trim()) }.getOrNull() ?: throw Refused("bad_argument", "the text is not JSON")
            parsed to scripts.read(sent)
        }
        when (RemoteStatus.maskedIn(parsed)) {
            "number" -> throw Refused("masked_number", "a call's number was sent as shown (masked): send the script's own file")
            "password" -> throw Refused("masked_password", "an address's password was sent as shown (masked): send the script's own file")
        }
        if (read.isEmpty()) throw Refused("no_script", "no script in the text")
        val name = text(intent, "name")
        fun pick(list: List<Script>) = (if (name != null) list.firstOrNull { it.name == name } else null) ?: list.first()
        if (!intent.getBooleanExtra("save", true)) {
            // A distinct id prefix, so a leftover from a dead process is recognised ([tidyOnce]).
            val once = pick(read).let { it.copy(id = ONCE_PREFIX + it.id) }
            scripts.add(listOf(once))
            return once to true
        }
        // Store each, replacing the phone's script of the same name, else appending.
        val kept = read.map { new ->
            val same = scripts.scripts.value.firstOrNull { it.name == new.name }
            if (same != null) new.copy(id = same.id).also(scripts::save) else new.also { scripts.add(listOf(it)) }
        }
        return pick(kept) to false
    }

    /** Reads a file the client pushed into the remote folder (`adb push`); the command deletes it either way. */
    private fun readSent(app: EfiraApp, name: String): String {
        val file = sentFile(app, name)
        if (!file.isFile) throw Refused("no_file", "no ${file.name} in ${file.parent}")
        if (file.length() > SENT_MAX) throw Refused("bad_argument", "the file is too big")
        return file.readText()
    }

    /** Takes only a file name inside the remote folder; paths elsewhere are never read or deleted. */
    private fun sentFile(app: EfiraApp, name: String): File = File(RemoteStatus.dir(app), name.substringAfterLast('/'))

    private fun scriptJson(script: Script): JsonObject = buildJsonObject {
        RemoteStatus.masked(script).toJson(withId = true).forEach { (key, value) -> put(key, value) }
        put("leafCount", script.leafCount)
        put("calls", hasCalls(script.steps))
    }

    private fun hasCalls(steps: List<ScriptStep>): Boolean = steps.any { it.kind.call || (it.kind == StepKind.GROUP && hasCalls(it.steps)) }

    // ───────────── Log ─────────────

    private suspend fun log(app: EfiraApp, intent: Intent): JsonObject {
        val modem = app.services.modem
        return when (intent.getStringExtra("op")) {
            // Saves the current log under the requested name, or its start time.
            "save" -> withContext(Dispatchers.IO) {
                val session = modem.session.value ?: throw Refused("no_log", "no log is being written")
                if (session.firstAt <= 0) throw Refused("log_empty", "the log has nothing in it yet")
                val already = modem.logs.isSaved(session.file)
                if (!already) {
                    val name = text(intent, "name")?.replace(Regex("[/\\\\:*?\"<>|\\x00-\\x1f]"), " ")?.trim()?.take(NAME_MAX)?.ifEmpty { null }
                    val folder = text(intent, "folder")?.trim()?.ifEmpty { null }
                    modem.saveSession(session, name ?: LogStore.stamp(session.firstAt), folder)
                }
                buildJsonObject {
                    put("already", already)
                    put("log", RemoteStatus.logJson(modem, session))
                }
            }
            // Ends this log; the next reading starts a new, unsaved one.
            "new" -> {
                val session = modem.session.value ?: throw Refused("no_log", "no log is being written")
                modem.startNewLog(session)
                buildJsonObject { put("ended", session.file.path) }
            }
            // Stops reading and its log, and closes the app.
            "stop" -> {
                val file = modem.session.value?.file?.path
                ModemService.exit(app)
                buildJsonObject { file?.let { put("ended", it) } }
            }
            else -> throw Refused("bad_argument", "op: save, new or stop")
        }
    }

    // ───────────── Helpers ─────────────

    /** A text extra as sent (`--es key`), or as base64 (`--es keyB64`) to avoid shell quoting. */
    private fun text(intent: Intent, key: String): String? {
        intent.getStringExtra(key)?.let { return it }
        val b64 = intent.getStringExtra("${key}B64") ?: return null
        val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.recoverCatching { Base64.decode(b64, Base64.URL_SAFE) }.getOrNull()
            ?: throw Refused("bad_argument", "${key}B64 is not base64")
        return String(bytes, Charsets.UTF_8)
    }

    private fun replyFile(app: EfiraApp, id: String): File {
        // Drop replies nobody waits for any more.
        RemoteStatus.forgetOld(app)
        return File(RemoteStatus.dir(app), "reply-${id.ifEmpty { System.currentTimeMillis().toString() }}.json")
    }

    /**
     * Writes an answer atomically (a temp file renamed into place). The client reads it at once; it is deleted after
     * [RemoteStatus.KEPT_MS] (or the next time the process runs, if it is frozen by then).
     */
    private fun writeReply(app: EfiraApp, file: File, text: Any) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text.toString())
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) throw java.io.IOException("the answer could not be put in place")
            }
        } finally {
            tmp.delete()
        }
        app.scope.launch(Dispatchers.IO + RemoteStatus.guard) {
            delay(RemoteStatus.KEPT_MS)
            file.delete()
        }
    }

    private fun summary(state: SpeedTestState): String {
        fun mbit(bps: Double?) = bps?.let { String.format(Locale.US, "%.1f Mbit/s", it / 1e6) }
        val result = state.result
        return when {
            state.phase == Phase.FAILED -> "failed: ${state.failure?.name?.lowercase() ?: ""}${state.detail?.let { " — $it" }.orEmpty()}".trim()
            result != null -> listOfNotNull(
                if (result.stopped) "stopped" else "done",
                mbit(result.downBps)?.let { "DL $it" },
                mbit(result.upBps)?.let { "UL $it" },
                result.pingMs?.let { String.format(Locale.US, "ping %.0f ms", it) },
            ).joinToString(", ")
            else -> state.phase.name.lowercase()
        }
    }

    companion object {
        const val PROTOCOL = 1

        /** Result codes: done, refused (or failed), answer later in a file. */
        const val DONE = 1
        const val REFUSED = 2
        const val LATER = 3

        private const val JOURNAL = "Computer"

        /** A foreground broadcast may take 10 s; slower answers go to their file. */
        private const val REPLY_MS = 7_000L
        /** Wait for commands that may block on network or disk ([slow]) before answering later. */
        private const val SLOW_REPLY_MS = 1_500L
        private const val REPLY_FAILED = "reply_failed"
        /** Server lists available locally, without the network. */
        private val QUICK_LISTS = setOf("", "phone", SpeedServer.CLOUDFLARE_ID)
        /** Id prefix of run-once scripts (save=false). */
        private const val ONCE_PREFIX = "remote-once-"
        private const val PREFS = "remote"
        /** The script selected before a run-once script ("" for none; absent: no such run pending). */
        private const val PICK_BEFORE = "pickBeforeOnce"
        private const val INLINE_MAX = 32 * 1024
        private const val DEFAULT_LEASE_MS = 15_000
        /** Lease a start grants the client, in case its own `watch` comes late. */
        private const val LEASE_MS = 20_000L
        private const val NOTE_MAX = 300
        private const val NAME_MAX = 80
        private const val SENT_MAX = 1_000_000L
        private const val LISTED_MAX = 500

        private val OPTION_KEYS = listOf("cellular", "streams", "downMin", "downMax", "upMin", "upMax")
        private val COMMANDS = listOf("hello", "watch", "status", "options", "speedtest", "both", "stop", "reset", "servers", "scripts", "script", "history", "log", "note")

        /** Servers from the last lists requested, by id, so the client can then pick one by id alone. */
        private val listed = ConcurrentHashMap<String, SpeedServer>()
    }
}
