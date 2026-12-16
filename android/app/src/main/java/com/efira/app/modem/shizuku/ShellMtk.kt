package com.efira.app.modem.shizuku

import com.efira.app.modem.ModemJournal
import com.efira.app.modem.mtk.MtkEm
import com.efira.app.modem.mtk.MtkLayout
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * MediaTek L1 readings without root, as MediaTek's engineering mode gets them: `AT+EINFO=<flag|8>,<EM index>,0` goes
 * to the SIM's modem side through telephony's OEM request; the modem then sends each message to rild as
 * `+ENWINFO: <EM index>,<hex of the message from byte 28>`, which lands in the radio log the shell user can read.
 * Fields are decoded with the modem's layout from md_monitor's copy in /data/md_mon. Mirrors the root helper's RIL path
 * (modemd/efira-mtkd.c, EINFO), with a few more messages. Everything switched on is switched off when reading stops.
 */
internal class ShellMtk(
    private val runner: ShellRunner,
    /** One AT command to a slot's modem side through telephony; returns the reply lines ([ShellCalls.mtkAt]). */
    private val at: (slot: Int, command: String) -> String = ShellCalls::mtkAt,
) {
    /** One-line state for the checks and the debug archive. */
    @Volatile
    var status: String? = null
        private set

    @Volatile
    var layout: MtkLayout? = null
        private set

    /** Message name → EM index (the modem's number for it in +EINFO and +ENWINFO), and back. */
    private var indexes: Map<String, Int> = emptyMap()
    private var names: Map<Int, String> = emptyMap()

    private class Kept(val at: Long, val bytes: ByteArray)

    /** Slot (from 0) → message → its last bytes, with a synthesized 28-byte header. */
    private val kept = ConcurrentHashMap<Int, ConcurrentHashMap<String, Kept>>()

    /** +EINFO's previous flag per slot, and the messages switched on there. */
    private val before = HashMap<Int, Int>()
    private val armed = HashMap<Int, MutableSet<Int>>()
    private val kicked = HashMap<Pair<Int, Int>, Long>()

    /** Switches the messages on for [slots] until cancelled, then off again. No-op without layout or OEM request. */
    suspend fun run(slots: List<Int>) {
        try {
            // Check AT passes at all before reading the layout: with Android 13's AIDL radio HAL every OEM request may
            // be refused (seen on an MT6899 with Android 17: RIL error 2).
            if (!reachable(slots.firstOrNull() ?: 0)) return
            if (!load()) return
            // An OEM request without the SIM's number reaches only the main SIM's modem side.
            for (slot in if (ShellCalls.mtkBySlot) slots else slots.take(1)) arm(slot)
            if (armed.isEmpty()) return
            status = "MediaTek L1 through the RIL: " + if (ShellCalls.mtkBySlot) armed.entries.joinToString("; ") { (slot, on) -> "SIM ${slot + 1} ${on.size} messages" }
                else "${armed.values.first().size} messages on the main SIM's side"
            ModemJournal.add(status!!)
            while (currentCoroutineContext().isActive) {
                delay(WATCH_MS)
                watch()
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { disarm() }
        }
    }

    /** Loads only the layout lines the app reads, filtered on the phone (7.4 MB in all; these are about 120 KB). */
    private suspend fun load(): Boolean {
        if (layout != null) return true
        val text = runCatching { runner.run(LAYOUT_COMMAND) }.getOrElse { failure ->
            // md_monitor's copy is the only layout the shell user can read (the modem partition is root's).
            status = if (failure.message?.contains(NO_LAYOUT) == true) "MediaTek L1 needs root here: the modem's layout is out of the shell user's reach (no md_monitor copy)"
                else "MediaTek L1: the layout could not be read (${failure.message})"
            return false
        }
        val lines = text.lineSequence().toList()
        val parsed = MtkLayout.parse(lines.asSequence(), WANTED.toSet())
        // #MSG_EM_ID_MAPPING lines: "16370, 249", a message ID and its EM index.
        val mapping = HashMap<Int, Int>()
        var section = ""
        for (line in lines) {
            if (line.startsWith("#")) section = line.trim()
            else if (section == "#MSG_EM_ID_MAPPING") {
                val parts = line.split(',').map { it.trim() }
                val id = parts.getOrNull(0)?.toIntOrNull() ?: continue
                mapping[id] = parts.getOrNull(1)?.toIntOrNull() ?: continue
            }
        }
        val found = WANTED.mapNotNull { name -> parsed.idOf(name)?.let(mapping::get)?.let { name to it } }.toMap()
        if (found.isEmpty()) {
            status = "MediaTek L1: the layout names none of the messages"
            return false
        }
        layout = parsed
        indexes = found
        names = found.entries.associate { (name, index) -> index to name }
        return true
    }

    /** True when [slot]'s modem side answers AT through telephony; else sets [status] to why not. */
    private fun reachable(slot: Int): Boolean {
        val reply = runCatching { at(slot, "AT+EINFO?") }.getOrElse { failure ->
            status = "MediaTek L1 needs root here: telephony passes no AT commands on (${failure.message})"
            return false
        }
        if (reply.lines().any { it.trim() == "ERROR" || it.trim().startsWith("+CME ERROR") }) {
            status = "MediaTek L1 needs root here: the modem refused +EINFO through telephony (${reply.lines().joinToString(" ").take(60)})"
            return false
        }
        return true
    }

    private fun arm(slot: Int) {
        val reply = runCatching { at(slot, "AT+EINFO?") }.getOrElse { failure ->
            status = "MediaTek L1: AT through the RIL refused (${failure.message})"
            return
        }
        val was = Regex("""\+EINFO:\s*(\d+)""").find(reply)?.groupValues?.get(1)?.toIntOrNull() ?: run {
            status = "MediaTek L1: +EINFO? answered «${reply.lines().joinToString(" ").take(60)}»"
            return
        }
        before[slot] = was
        val on = HashSet<Int>()
        // The PUSCH report waits for uplink traffic (see [pusch]).
        for ((name, index) in indexes) if (name != MtkEm.PUSCH_RPT && set(slot, was or EM_ON, index, off = false)) on += index
        if (on.isNotEmpty()) armed[slot] = on
        val now = System.currentTimeMillis()
        for (index in on) kicked[slot to index] = now
    }

    private fun set(slot: Int, flag: Int, index: Int, off: Boolean): Boolean =
        runCatching { at(slot, "AT+EINFO=$flag,$index,${if (off) 1 else 0}").lines().any { it.trim() == "OK" } }.getOrDefault(false)

    /**
     * Toggles a message silent for [SILENT_MS] while L1 status keeps coming, at most every [KICK_MS]: some stop after
     * a handover until then (seen on a Helio A22; the root helper does the same).
     */
    private suspend fun watch() {
        val now = System.currentTimeMillis()
        for ((slot, on) in armed) {
            // Without the SIM's number the messages arrive under whichever slot is main: take the freshest.
            val mine = if (ShellCalls.mtkBySlot) kept[slot].orEmpty() else kept.values.maxByOrNull { it[MtkEm.EL1_STATUS]?.at ?: 0L }.orEmpty()
            pusch(slot, on, mine, now)
            val alive = mine[MtkEm.EL1_STATUS]?.let { now - it.at < SILENT_MS } ?: false
            if (!alive) continue
            for (index in on) {
                // Only uplink messages stop after a handover; the others come only when there is something to report.
                val name = names[index]?.takeIf { it in KICKED } ?: continue
                val seen = mine[name]?.at ?: 0L
                if (now - seen < SILENT_MS || now - (kicked[slot to index] ?: 0L) < KICK_MS) continue
                kicked[slot to index] = now
                val flag = (before[slot] ?: 0) or EM_ON
                withContext(Dispatchers.IO) { set(slot, flag, index, off = true) }
                delay(KICK_PAUSE_MS)
                withContext(Dispatchers.IO) { set(slot, flag, index, off = false) }
            }
        }
    }

    /** Last time the uplink carried real traffic, per slot (its rate message at [UL_BUSY_BPS] or more). */
    private val ulBusy = HashMap<Int, Long>()

    /**
     * Keeps the PUSCH report (1.3 KB per message) on only during uplink traffic: with background traffic alone it comes
     * up to 9 times a second on a Helio A22 (~23 KB/s of rild URCs), overflowing the AT mux buffer during re-attaches
     * (muxd: "Internal re-assembly buffer partly flushed"). On at [UL_BUSY_BPS] or more, off after [PUSCH_QUIET_MS].
     */
    private suspend fun pusch(slot: Int, on: MutableSet<Int>, mine: Map<String, Kept>, now: Long) {
        val index = indexes[MtkEm.PUSCH_RPT] ?: return
        mine[MtkEm.UL_TPUT]?.let { rate ->
            val bps = rate.bytes.takeIf { it.size >= 36 }?.let { b -> (0 until 4).fold(0L) { v, k -> v or ((b[32 + k].toLong() and 0xFF) shl (8 * k)) } } ?: 0L
            if (bps >= UL_BUSY_BPS && now - rate.at < SILENT_MS) ulBusy[slot] = maxOf(ulBusy[slot] ?: 0L, rate.at)
        }
        val want = now - (ulBusy[slot] ?: 0L) < PUSCH_QUIET_MS
        val flag = (before[slot] ?: 0) or EM_ON
        if (want && index !in on) {
            if (withContext(Dispatchers.IO) { set(slot, flag, index, off = false) }) {
                on += index
                kicked[slot to index] = now
            }
        } else if (!want && index in on) {
            if (withContext(Dispatchers.IO) { set(slot, flag, index, off = true) }) on -= index
        }
    }

    private fun disarm() {
        for ((slot, on) in armed) {
            val was = before[slot] ?: continue
            for (index in on) set(slot, was or EM_ON, index, off = true)
            if (was != was or EM_ON) runCatching { at(slot, "AT+EINFO=$was") }
        }
        if (armed.isNotEmpty()) ModemJournal.add("MediaTek L1 through the RIL off")
        armed.clear()
        before.clear()
        kept.clear()
    }

    /** Takes one radio log line; a +ENWINFO line is kept as its message. */
    fun onLine(line: String) {
        val message = EnwInfo.parse(line) ?: return
        val name = names[message.index] ?: return
        val id = layout?.idOf(name) ?: return
        kept.getOrPut(message.slot) { ConcurrentHashMap() }[name] = Kept(System.currentTimeMillis(), EnwInfo.withHeader(id, message.index, message.body))
    }

    /** Each SIM's (1, 2) messages that are still fresh. */
    fun fresh(): Map<Int, Map<String, ByteArray>> {
        val now = System.currentTimeMillis()
        return kept.entries.associate { (slot, messages) ->
            slot + 1 to messages.filter { (name, item) -> now - item.at <= (FRESH_MS[name] ?: EM_FRESH_MS) }.mapValues { it.value.bytes }
        }.filterValues { it.isNotEmpty() }
    }

    companion object {
        /** The engineering mode's flag bit that enables EM indications. */
        const val EM_ON = 8

        /**
         * Messages switched on: L1 status (carriers, downlink), uplink (PUSCH power, transmissions, rate), MAC and data
         * rates, and the serving cell identity (Android 8 often omits it).
         */
        val WANTED = listOf(MtkEm.EL1_STATUS, MtkEm.CIQ_PUSCH, MtkEm.UL_TPUT, MtkEm.PUSCH_RPT, MtkEm.MAC_500, MtkEm.PS_RATE, MtkEm.SERVING)

        /** The layout command's output when md_monitor has no copy the shell user can read. */
        private const val NO_LAYOUT = "no layout in md_mon"

        /** The layout's head, SIM 2's modules, the EM index mapping, and the wanted messages' fields. */
        val LAYOUT_COMMAND: String = run {
            val patterns = WANTED.joinToString(" ") { "-e '$it('" }
            "F=\$(ls /data/md_mon/mdm_layout_desc_*.dat /data/vendor/md_mon/mdm_layout_desc_*.dat 2>/dev/null | head -1); " +
                "[ -n \"\$F\" ] || { echo '$NO_LAYOUT'; exit 3; }; echo '###### VER 2.0 ######'; " +
                "sed -n '/^#SIM2_INFO/,/^#SIM3_INFO/p;/^#MSG_EM_ID_MAPPING/,/^#EM_FILTER_INFO/p' \"\$F\"; echo '#MSG_INFO'; grep -F $patterns \"\$F\""
        }

        /** Messages a handover leaves stuck (as in the root helper's EINFO watch): toggled off and on when silent. */
        private val KICKED = setOf(MtkEm.CIQ_PUSCH, MtkEm.UL_TPUT, MtkEm.PUSCH_RPT)

        private const val WATCH_MS = 2_000L

        /** Uplink rate (bit/s) that turns the PUSCH report on, and how long below it turns it off. */
        private const val UL_BUSY_BPS = 256_000L
        private const val PUSCH_QUIET_MS = 5_000L
        private const val SILENT_MS = 6_000L
        private const val KICK_MS = 10_000L

        /** Off, this long, then on: without the pause the message stays off (Helio A22). */
        private const val KICK_PAUSE_MS = 500L

        /** How long each message stays valid without a repeat (MediatekSource's values). */
        private const val EM_FRESH_MS = 5_000L
        private val FRESH_MS = mapOf(MtkEm.SERVING to Long.MAX_VALUE, MtkEm.MAC_500 to 3_000L, MtkEm.PS_RATE to 3_000L, MtkEm.CIQ_PUSCH to 3_000L, MtkEm.UL_TPUT to 3_000L, MtkEm.PUSCH_RPT to 2_000L)
    }
}

/** rild's log line for a MediaTek engineering message: "[0] AT< +ENWINFO: 249,0101…", slot first. */
internal object EnwInfo {
    class Message(val slot: Int, val index: Int, val body: ByteArray)

    private val LINE = Regex("""\[(\d)]\s*AT<\s*\+ENWINFO:\s*(\d+),([0-9A-Fa-f]+)""")

    fun parse(line: String): Message? {
        val match = LINE.find(line) ?: return null
        val hex = match.groupValues[3].let { if (it.length % 2 == 0) it else it.dropLast(1) }
        if (hex.isEmpty()) return null
        val body = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return Message(match.groupValues[1].toInt(), match.groupValues[2].toInt(), body)
    }

    /** The message as the layout's offsets count it: a 28-byte header (message ID at 6, EM index at 24), then body. */
    fun withHeader(id: Int, index: Int, body: ByteArray): ByteArray {
        val out = ByteArray(28 + body.size)
        out[6] = id.toByte()
        out[7] = (id shr 8).toByte()
        for (k in 0 until 4) out[24 + k] = (index shr (8 * k)).toByte()
        body.copyInto(out, 28)
        return out
    }
}
