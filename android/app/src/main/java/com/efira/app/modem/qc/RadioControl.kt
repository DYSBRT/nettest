package com.efira.app.modem.qc

import java.io.File

/**
 * Data preferences under Forcing: reads, changes and restores the NV items behind [RadioSettings]. Before an item is
 * first changed, its content (or absence, and whether it was an item file) is saved to [dir]/radio_backup.json, so an
 * undo restores exactly what the modem had, even after the app was closed.
 *
 * Applying: the modem goes to low power, a second later the live switches go over QMI NAS, the items are written, EFS
 * is synced and refreshed, and the modem goes online again, with the radio off for about 2 s (traced on an X52).
 * Switches act at once; a setting without one takes effect at the modem's next start ([Applied.needsRestart]).
 * The modem is always put back online, even when a step fails.
 *
 * Where the modem reports a setting's state itself (NR CA, NR UL MIMO: [RadioSetting.told]), a switch to the state it
 * already reports is not sent, and undo restores the first reported state. A refused switch is not a failure when the
 * setting has an item: the item is written and applies from the modem's next start (an SM8550 refuses NR UL MIMO
 * on with INVALID_OPERATION). Such a setting is [State.waiting] ([RadioWaiting], radio_waiting.json) until the modem
 * restarts ([restarted]), reports it done, or its items change.
 *
 * Settings the modem keeps itself ([RadioSettings.switches]: EN-DC, Voice over NR…) are read from it and switched
 * over QMI with the radio on, before that window; when one changes the phone's capabilities, the SIM re-registers so
 * the network learns of it.
 */
class RadioControl(private val source: QualcommSource, private val dir: File, private val bootCount: () -> Int = { 0 }) {
    /**
     * The modem's current state: every setting's choice, its modem-kept switches by key (absent if unsupported), and
     * whether a backup exists.
     */
    class State(
        val choices: Map<String, RadioChoice>, val backup: Boolean, val switches: Map<String, Boolean> = emptyMap(), val filter: Filter? = null,
        val category: Category = Category(uplinkCa = true, dl256 = true),
        /** Settings waiting for the modem's next start (it refused their switch), with their value from then. */
        val waiting: Map<String, RadioChoice> = emptyMap(),
    )

    /**
     * LTE UL CA and DL 256-QAM / 1024-QAM, both set through one LTE UE category ([RadioSettings.lteCategory]). The
     * modem doesn't report them: they are the last values set since boot, else both on (no limit).
     */
    data class Category(val uplinkCa: Boolean, val dl256: Boolean)

    /**
     * The LTE CA combinations filter for the SIM's [network] ("262 01"): whether the modem holds one, and its [text]
     * as typed ([CaFilter]); with none held, the text last set for that network.
     */
    class Filter(val network: String, val on: Boolean, val text: String)

    /**
     * Result of an apply or undo: the error (null if none), whether a change waits for a restart, and a [note] for the
     * log (a switch the modem refused).
     */
    class Applied(val error: String?, val needsRestart: Boolean, val note: String? = null)

    /** Result of the low power window: the error (null if none) and the refused switches with the modem's reply. */
    private class Window(val error: String?, val refused: Map<NasSwitch, String>)

    /** A live switch to [wanted] for [setting]. */
    private class Live(val setting: RadioSetting, val wanted: RadioChoice, val switch: NasSwitch)

    private val backupFile get() = File(dir, "radio_backup.json")
    private val waitingFile get() = File(dir, "radio_waiting.json")

    @Synchronized
    fun read(slot: Int): State {
        val items = readItems(RadioSettings.all.flatMap { it.files(slot) }.distinct())
        val told = readTold()
        val kept = loadWaiting()
        val left = LinkedHashMap(kept.settings)
        val waiting = LinkedHashMap<String, RadioChoice>()
        val choices = RadioSettings.all.associate { setting ->
            val files = setting.files(slot)
            val held = setting.read(files.associateWith { items[it] })
            // An entry for other items (the other SIM's copy) is settled when that SIM is read.
            val entry = kept.settings[setting.key]?.takeIf { it.files == files }
            val waits = setting.waits(entry?.choice, held, told[setting.key])
            if (waits != null) waiting[setting.key] = waits else if (entry != null) left.remove(setting.key)
            setting.key to setting.shown(held, told[setting.key], waits)
        }
        if (left.size != kept.settings.size) saveWaiting(RadioWaiting(kept.boot, left))
        return State(choices, !loadBackup().empty, readSwitches(slot), readFilter(slot), readCategory(), waiting)
    }

    /** The app restarted the modem: whatever waited for that is done, or won't happen. */
    @Synchronized
    fun restarted() {
        waitingFile.delete()
    }

    private fun loadWaiting(): RadioWaiting = RadioWaiting.fromJson(runCatching { waitingFile.readText() }.getOrNull(), bootCount())

    private fun saveWaiting(waiting: RadioWaiting) {
        if (waiting.settings.isEmpty()) {
            waitingFile.delete()
            return
        }
        runCatching {
            dir.mkdirs()
            val part = File(dir, waitingFile.name + ".part")
            part.writeText(waiting.toJson())
            if (!part.renameTo(waitingFile)) part.delete()
        }
    }

    private val categoryFile get() = File(dir, "lte_category.json")

    /** Values set since the phone last booted; a reboot restores the modem's own as far as is known. */
    private fun readCategory(): Category {
        val kept = runCatching { org.json.JSONObject(categoryFile.readText()) }.getOrNull()?.takeIf { it.optInt("boot", -1) == bootCount() }
        return Category(kept?.optBoolean("uplinkCa", true) ?: true, kept?.optBoolean("dl256", true) ?: true)
    }

    /** Sets the LTE category for these two in the low power window (radio off for about 2 s). */
    @Synchronized
    fun category(category: Category): Applied {
        val window = applyWindow(listOf(RadioSettings.lteCategory(category.uplinkCa, category.dl256)), emptyMap())
        (window.error ?: window.refused.values.firstOrNull())?.let { return Applied(it, false) }
        runCatching {
            dir.mkdirs()
            categoryFile.writeText(org.json.JSONObject().put("boot", bootCount()).put("uplinkCa", category.uplinkCa).put("dl256", category.dl256).toString())
        }
        return Applied(null, false)
    }

    private val filterFile get() = File(dir, "ca_filter.json")

    /** Filters set here, by network, as typed; [readFilter] returns them while the modem holds none. */
    private fun typedFilters(): org.json.JSONObject = runCatching { org.json.JSONObject(filterFile.readText()) }.getOrNull() ?: org.json.JSONObject()

    private fun readFilter(slot: Int): Filter? {
        val (network, held) = runCatching { source.caFilterRead(slot) }.getOrNull() ?: return null
        return Filter(network, held.isNotEmpty(), if (held.isNotEmpty()) CaFilter.toText(held) else typedFilters().optString(network))
    }

    /**
     * Sets the LTE CA combinations filter for the SIM's network ([text] as typed), or removes it. The modem stores and
     * reports it at once but rebuilds its list only after the low power window, which is opened for it; the SIMs then
     * re-register and the network asks for the list again. A detach and attach without the window wasn't enough on a
     * SM8550: it kept reporting every combination until the modem restarted. Without [window] it waits
     * for the window another setting opens right after.
     */
    @Synchronized
    fun filter(slot: Int, on: Boolean, text: String, window: Boolean = true): Applied {
        val modem = if (on) CaFilter.toModem(text)?.takeIf { it.isNotEmpty() } ?: return Applied("the filter is not written as combinations (7c4c 3c4 1a4; …)", false) else ""
        val network = source.caFilterRead(slot)?.first ?: return Applied("no serving network", false)
        source.caFilterWrite(slot, modem)?.let { return Applied(it, false) }
        runCatching {
            dir.mkdirs()
            filterFile.writeText(typedFilters().put(network, text.trim()).toString())
        }
        return Applied(if (window) applyWindow(emptyList(), emptyMap()).error else null, false)
    }

    /**
     * Setting states the modem reports itself, by key. They are modem-wide, not per SIM: SIM 1's reply stands for both,
     * and the switches go on a client bound to no SIM. A modem without the request, or an older helper, reports none.
     */
    private fun readTold(): Map<String, RadioChoice> {
        val settings = RadioSettings.all.mapNotNull { setting -> setting.told?.let { setting.key to it } }
        val answers = runCatching { source.nasGet(0, settings.map { (_, told) -> told.get }) }.getOrDefault(emptyMap())
        return settings.mapNotNull { (key, told) -> answers[told.get]?.let(told.read)?.let { key to it } }.toMap()
    }

    /** Modem-kept switches as reported; a failed read leaves them out instead of failing the whole state. */
    private fun readSwitches(slot: Int): Map<String, Boolean> {
        val answers = runCatching { source.nasGet(slot, RadioSettings.switches.map { it.get }.distinct()) }.getOrDefault(emptyMap())
        return RadioSettings.switches.mapNotNull { switch -> answers[switch.get]?.let(switch.read)?.let { switch.key to it } }.toMap()
    }

    /**
     * Sets the modem-kept switches (by key) with the radio on. The first refusal stops it; the SIM re-registers when a
     * switch the network must learn of went through.
     */
    @Synchronized
    fun switch(slot: Int, changes: Map<String, Boolean>): Applied {
        var reattach = false
        // A request carrying other switches' values (the DSDA pair) sends them as reported, with the changes applied.
        val told = if (RadioSettings.switches.any { it.key in changes && it.setWith != null }) readSwitches(slot) + changes else changes
        for (switch in RadioSettings.switches) {
            val on = changes[switch.key] ?: continue
            val request = switch.setWith?.invoke(on, told) ?: switch.set(on)
            source.nasSwitch(request, slot)?.let { return Applied("${switch.title}: ${it.message}", false).also { if (reattach) source.reattach(slot) } }
            reattach = reattach || switch.reattach
        }
        return Applied(if (reattach) source.reattach(slot) else null, false)
    }

    /** Sets the given settings (by key); the others stay as they are. */
    @Synchronized
    fun apply(slot: Int, changes: Map<String, RadioChoice>): Applied {
        val settings = RadioSettings.all.filter { it.key in changes }
        if (settings.isEmpty()) return Applied(null, false)
        val paths = settings.flatMap { it.files(slot) }.distinct()
        val now = readItems(paths)
        // New content per setting; two settings sharing an item (NR UL / DL MIMO) see each other's change.
        // Restoring the modem's own value uses what the phone held before the app first changed the item.
        val before = loadBackup().items
        val next = HashMap(now)
        for (setting in settings) {
            val mine = setting.files(slot).associateWith { next[it] }
            next.putAll(setting.contentFor(changes.getValue(setting.key), mine, mine.keys.filter(before::containsKey).associateWith { before.getValue(it).content }))
        }
        val writes = paths.filter { !(next[it] contentEquals now[it]) }.associateWith { next[it] }
        val told = readTold()
        val switches = settings.mapNotNull { setting -> changes.getValue(setting.key).let { wanted -> switchOf(setting, wanted, told)?.let { Live(setting, wanted, it) } } }
        if (switches.isEmpty() && writes.isEmpty()) return Applied(null, false)
        // A setting sharing a written item (NR UL MIMO when DL changes) is restored with it; keep its reported state.
        val touched = RadioSettings.all.filter { it.key in changes || it.files(slot).any(writes::containsKey) }.map { it.key }
        keepOriginals(writes.keys, now, told.filterKeys { it in touched })
        // Restored content is written as it was saved: as an item or a regular file.
        val window = applyWindow(switches.map { it.switch }, writes.mapValues { (path, content) -> content to (before[path]?.takeIf { it.content contentEquals content }?.item ?: true) })
        return applied(slot, window, switches, settings, writes.keys, settings.filter { told[it.key] == changes[it.key] }.map { it.key }.toSet())
    }

    /** The live switch to [wanted]; none for a setting without one, or when the modem reports it already set. */
    private fun switchOf(setting: RadioSetting, wanted: RadioChoice, told: Map<String, RadioChoice>): NasSwitch? =
        if (told[setting.key] == wanted) null else setting.live?.invoke(wanted)

    /**
     * Result of a window: a setting whose item was [written] applies at once if its switch went through or the modem
     * reported it [already] set, else from the modem's next start; one whose switch was refused waits for that start.
     */
    private fun applied(slot: Int, window: Window, switches: List<Live>, settings: List<RadioSetting>, written: Set<String>, already: Set<String>): Applied {
        val refused = switches.filter { it.switch in window.refused }
        val taken = (switches - refused.toSet()).map { it.setting.key }.toSet() + already
        val restart = refused.isNotEmpty() || settings.any { setting -> setting.key !in taken && setting.files(slot).any(written::contains) }
        // These settings' waiting entries are replaced; a refusal waits only if the window went through.
        val waiting = loadWaiting()
        val left = waiting.settings.filterKeys { key -> settings.none { it.key == key } }
        val added = if (window.error == null) refused.associate { it.setting.key to RadioWaiting.Entry(it.wanted, it.setting.files(slot)) } else emptyMap()
        if (left.size != waiting.settings.size || added.isNotEmpty()) saveWaiting(RadioWaiting(waiting.boot, left + added))
        val note = refused.joinToString("; ") { "${it.setting.key}: ${window.refused[it.switch]} After a restart" }.ifEmpty { null }
        return Applied(window.error, restart, note)
    }

    /** Restores every item the app changed and the live settings with them, then drops the backup. */
    @Synchronized
    fun undo(slot: Int): Applied {
        val backup = loadBackup()
        if (backup.empty) return Applied(null, false)
        val restored = backup.items.mapValues { (_, saved) -> saved.content }
        // Live settings return to what the modem reported before the first change, else to what restored items say.
        val told = readTold()
        val switches = RadioSettings.all.mapNotNull { setting ->
            if (setting.live == null) return@mapNotNull null
            val files = setting.files(slot)
            val wanted = backup.told[setting.key] ?: run {
                if (files.none(restored::containsKey)) return@mapNotNull null
                setting.read(files.associateWith { if (it in restored) restored[it] else readItems(listOf(it))[it] })
            }
            switchOf(setting, wanted, told)?.let { Live(setting, wanted, it) }
        }
        val window = applyWindow(switches.map { it.switch }, backup.items.mapValues { (_, saved) -> saved.content to saved.item })
        if (window.error == null) backupFile.delete()
        return applied(slot, window, switches, RadioSettings.all, restored.keys, emptySet())
    }

    /**
     * The apply sequence: low power, switches, items, commit, online. Online is always requested at the end; commit
     * only when an item was written.
     */
    private fun applyWindow(switches: List<NasSwitch>, writes: Map<String, Pair<ByteArray?, Boolean>>): Window {
        var error: String? = null
        val refused = LinkedHashMap<NasSwitch, String>()
        try {
            source.modemMode(lowPower = true)
            // Sent immediately, the switches are refused (INTERNAL): wait a second first.
            Thread.sleep(SETTLE_MS)
            for (switch in switches) {
                val failure = source.nasSwitch(switch) ?: continue
                if (failure.refused) refused[switch] = failure.message else error = error ?: failure.message
            }
            for ((path, value) in writes) {
                val (content, item) = value
                if (content == null) source.efsDelete(path) else source.efsWrite(path, content, item)
            }
            if (writes.isNotEmpty()) source.efsCommit()
        } catch (failure: Exception) {
            error = failure.message ?: failure.javaClass.simpleName
        } finally {
            runCatching { source.modemMode(lowPower = false) }.onFailure { error = error ?: (it.message ?: "online failed") }
        }
        return Window(error, refused)
    }

    private fun readItems(paths: List<String>): Map<String, ByteArray?> = paths.associateWith { source.efsRead(it, 4096) }

    /**
     * Saves the content of [paths] before their first change, and the modem's reported state of the touched settings
     * ([told]); what is already saved stays. A setting whose item the app changed before the modem was asked has no
     * such first state: what it reports now is the app's doing, so it isn't saved.
     */
    private fun keepOriginals(paths: Collection<String>, now: Map<String, ByteArray?>, told: Map<String, RadioChoice>) {
        val backup = loadBackup()
        val fresh = paths.filter { it !in backup.items }
        val freshTold = told.filter { (key, _) -> key !in backup.told && RadioSettings.all.first { it.key == key }.files(0).none(backup.items::containsKey) }
        if (fresh.isEmpty() && freshTold.isEmpty()) return
        val items = LinkedHashMap(backup.items)
        for (path in fresh) items[path] = RadioBackup.Saved(now[path], now[path] == null || source.efsIsItem(path))
        dir.mkdirs()
        val part = File(dir, backupFile.name + ".part")
        part.writeText(RadioBackup(items, backup.told + freshTold).toJson())
        if (!part.renameTo(backupFile)) part.delete()
    }

    private fun loadBackup(): RadioBackup = runCatching { RadioBackup.fromJson(backupFile.readText()) }.getOrNull() ?: RadioBackup(emptyMap())

    private companion object {
        const val SETTLE_MS = 1_200L
    }
}
