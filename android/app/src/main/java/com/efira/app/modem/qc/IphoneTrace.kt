package com.efira.app.modem.qc

import com.efira.app.modem.CellRole
import com.efira.app.modem.LatLon
import com.efira.app.modem.LteCellId
import com.efira.app.modem.ModemProcessor
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.RadioSnapshot
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import com.efira.app.modem.ordered
import com.efira.app.modem.log.LogMeta
import com.efira.app.modem.log.ModemSession
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

/**
 * Turns an iPhone baseband trace into a modem log: what efira.app/mlog makes of a sysdiagnose (an iPhone with a
 * Qualcomm modem and Apple's "Baseband" logging profile stores the modem's DIAG trace in it, logs/Baseband/…-qdss).
 *
 * The trace has been through the DIAG helper's own readers in efira.app's log viewer. Line formats:
 * - `S <sim> <ms> <stats>`: the helper's "stats" reply for a SIM, once per second of modem time.
 * - `L <reply>`: its "l3" reply, the signalling and random access logs as they came.
 * - `C <sim> <ms> <B0C2 payload>`: an LTE cell's identity and network.
 * - `Q <sim> <ms> <packet>`: the hour of QMI the system log keeps around the trace ([IphoneQmi]): serving cells and
 *   their levels each second, without the modem's own figures.
 * - `T <sim> <ms> <from the phone> <message text in hex>`: the SIP dump of iOS's own IMS (ipTelephony) from the
 *   system log, turned into the modem's IMS SIP log (0x156E) that Volte.kt reads calls from, as on Android. SMS (SIP
 *   MESSAGE) stays in the browser.
 * - `P <ms> <lat> <lon>`: fixes of a GPX track sent with the archives (a sysdiagnose has no location), stored as the
 *   app stores its own.
 * With no QMI to name cells in the trace, cells come from the diagnostics: aggregated carriers and the NR leg with
 * their levels (B193, B97F etc.), measured neighbours, and an LTE cell's identity and network wherever the trace has it
 * (`C` lines or a SIB1). A reading is stored like a MediaTek one: cells with statistics beside them
 * ([Reading.Cells.stats]).
 */
object IphoneTrace {
    /**
     * Writes [lines] to [file] as a modem log; returns the number of readings. Cell identities are collected from the
     * whole trace first (serving cell info B0C2, SIB1s): a trace spans minutes and while connected the modem logs these
     * only at a change, so a cell named anywhere is named throughout.
     */
    fun write(lines: List<String>, file: File, meta: LogMeta, processor: ModemProcessor): Int {
        val named = identities(lines)
        val nrNamed = nrIdentities(lines)
        // The trace second by second: readings, and signalling as it came.
        val events = ArrayList<Event>()
        var roundAt = -1L
        val round = LinkedHashMap<Int, String>()
        fun flush() {
            if (roundAt < 0 || round.isEmpty()) return
            val widened = round.mapValues { (_, json) -> withWidths(json, named, nrNamed) }
            val sims = widened.mapNotNull { (sim, json) ->
                val stats = runCatching { DiagStats.parse(JSONObject(json)) }.getOrNull() ?: return@mapNotNull null
                sim(sim - 1, stats, named, nrNamed)
            }
            if (sims.isNotEmpty()) {
                val stats = widened.entries.filter { (sim, _) -> sims.any { it.slot == sim - 1 } }.associate { (sim, json) -> sim - 1 to json }
                events += Event(roundAt, 1, reading = Reading.Cells(RadioSnapshot(SourceKind.QUALCOMM, roundAt, sims), stats = stats))
            }
            round.clear()
        }
        val packets = ArrayList<IphoneQmi.Packet>()
        val fixes = ArrayList<Event>()
        var said = 0L
        for (line in lines) {
            when {
                line.startsWith("S ") -> {
                    val parts = line.split(' ', limit = 4)
                    if (parts.size < 4) continue
                    val sim = parts[1].toIntOrNull() ?: continue
                    // Skip rounds without a time (the trace's clock was never set).
                    val at = parts[2].toLongOrNull()?.takeIf { it > 0 } ?: continue
                    if (at != roundAt) flush()
                    roundAt = at
                    round[sim] = parts[3]
                }
                line.startsWith("L ") -> for (log in signalling(line.substring(2))) if (log.at > 0) events += Event(log.at, 0, signal = log)
                line.startsWith("Q ") -> IphoneQmi.packet(line)?.let(packets::add)
                line.startsWith("P ") -> place(line)?.let { (at, where) -> fixes += Event(at, -1, place = where) }
                line.startsWith("T ") -> sip(line, SIP_NUMBERS + said++)?.let { events += Event(it.at, 0, signal = it) }
            }
        }
        flush()
        // QMI from the system log supplies readings where the trace has none (the trace's are the modem's own).
        // Glued sysdiagnoses each have a trace window, minutes or hours apart; QMI fills the gaps.
        val windows = windows(events.filter { it.reading != null }.map { it.at })
        packets.sortBy { it.at }
        for ((at, sims) in IphoneQmi.readings(packets) { at -> windows.none { at >= it.first - 1000 && at <= it.last } }) {
            // A call's codec (from iOS's media session) goes into the reading's statistics, as the trace's do.
            val stats = sims.mapNotNull { sim ->
                sim.diag?.speech?.down?.let { codec -> sim.slot to IphoneQmi.speechStats(codec).toString() }
            }.toMap()
            events += Event(at, 1, reading = Reading.Cells(RadioSnapshot(SourceKind.QUALCOMM, at, sims), stats = stats))
        }
        // Track fixes within the readings' span, plus the last fix under a minute before the first reading: the map
        // places a reading at the fix before it, up to a minute old (ModemTrack). The rest of the track stays out.
        val read = events.filter { it.reading != null }.map { it.at }
        if (read.isNotEmpty()) {
            val first = read.min()
            val last = read.max()
            fixes.sortBy { it.at }
            fixes.lastOrNull { it.at in first - PLACE_LEAD_MS..first }?.let { events += it }
            events += fixes.filter { it.at in first + 1..last }
        }
        events.sortWith(compareBy<Event>({ it.at }, { it.order }))
        val session = ModemSession.live(file, meta, processor, com.efira.app.modem.sec.SdmState())
        var readings = 0
        try {
            val signals = ArrayList<QcLogRaw>()
            for (event in events) {
                if (event.signal != null) {
                    signals += event.signal
                    continue
                }
                if (signals.isNotEmpty()) {
                    session.addSignals(signals.toList())
                    signals.clear()
                }
                if (event.place != null) {
                    session.addPlace(event.at, event.place)
                    continue
                }
                session.addReading(event.reading!!)
                readings++
            }
            if (signals.isNotEmpty()) session.addSignals(signals.toList())
        } finally {
            session.close()
        }
        return readings
    }

    /** Splits reading times into windows; a gap over [WINDOW_GAP_MS] starts a new one. */
    fun windows(times: List<Long>): List<LongRange> {
        val sorted = times.sorted()
        val out = ArrayList<LongRange>()
        var start = -1L
        var last = -1L
        for (at in sorted) {
            if (start >= 0 && at - last > WINDOW_GAP_MS) {
                out += start..last
                start = -1
            }
            if (start < 0) start = at
            last = at
        }
        if (start >= 0) out += start..last
        return out
    }

    /** Trace readings come every second; separate sysdiagnoses are at least minutes apart. */
    private const val WINDOW_GAP_MS = 10_000L

    /** Base for SIP message numbers, clear of the helper's (from 1) and the band combinations' (2^40). */
    private const val SIP_NUMBERS = 1L shl 41

    /**
     * Turns a line `T <sim> <ms> <1 from the phone, 0 to it> <text in hex>` into the modem's IMS SIP log (0x156E,
     * version 1, as L3.imsSip reads it: direction at 1, no Call-ID, text length at 4 and 6, text from 16).
     */
    internal fun sip(line: String, number: Long): QcLogRaw? {
        val parts = line.split(' ', limit = 5)
        if (parts.size < 5 || parts[0] != "T") return null
        val sim = parts[1].toIntOrNull()?.takeIf { it in 1..2 } ?: return null
        val at = parts[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val text = runCatching { hexToBytes(parts[4]) }.getOrNull()?.takeIf { it.isNotEmpty() && it.size <= 0xFFFF } ?: return null
        val head = ByteArray(16)
        head[0] = 1
        head[1] = if (parts[3] == "1") 1 else 0
        for (at2 in intArrayOf(4, 6)) {
            head[at2] = (text.size and 0xFF).toByte()
            head[at2 + 1] = (text.size shr 8).toByte()
        }
        return QcLogRaw(number, at, sim, L3.IMS_SIP, head + text)
    }

    /** Oldest fix before the first reading that still places it, the same limit as the map's. */
    private const val PLACE_LEAD_MS = 60_000L

    /**
     * One log entry at [at]: a reading, a signalling log or a place; [order] puts a moment's place first, then its
     * signalling.
     */
    private class Event(
        val at: Long,
        val order: Int,
        val reading: Reading.Cells? = null,
        val signal: QcLogRaw? = null,
        val place: LatLon? = null,
    )

    /** Parses a line `P <ms> <lat> <lon>` into a track fix; null if a number is invalid, off the Earth, or 0, 0. */
    internal fun place(line: String): Pair<Long, LatLon>? {
        val parts = line.split(' ')
        if (parts.size < 4 || parts[0] != "P") return null
        val at = parts[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val lat = parts[2].toDoubleOrNull()?.takeIf { it.isFinite() && it in -90.0..90.0 } ?: return null
        val lon = parts[3].toDoubleOrNull()?.takeIf { it.isFinite() && it in -180.0..180.0 } ?: return null
        if (lat == 0.0 && lon == 0.0) return null
        return at to LatLon(lat, lon)
    }

    /**
     * Adds each LTE carrier's bandwidth to the statistics where the helper has none (it reads them from B184, which an
     * iPhone doesn't write) and the trace names the cell's.
     */
    internal fun withWidths(json: String, named: Map<LteCellId, Named>, nrNamed: Map<NrCellId, Named> = emptyMap()): String {
        val stats = runCatching { JSONObject(json) }.getOrNull() ?: return json
        var changed = false
        val carriers = stats.optJSONArray("carriers")
        for (index in 0 until (carriers?.length() ?: 0)) {
            val carrier = carriers!!.optJSONObject(index) ?: continue
            if (carrier.has("bw") || !carrier.has("earfcn") || !carrier.has("pci")) continue
            val width = named[LteCellId(carrier.optLong("earfcn"), carrier.optInt("pci"))]?.bandwidthMhz ?: continue
            carrier.put("bw", width)
            changed = true
        }
        // NR carrier band where the helper has none (it reads B825 / B823, which a seconds-long trace may lack): the
        // band of its channel in the country of the trace's network, as the app does for NR cells QMI gives no band
        // for (641760 is n77 and n78; n78 in Germany).
        val nr = stats.optJSONArray("nr")
        val mcc = (named.values + nrNamed.values).firstNotNullOfOrNull { it.network?.mcc?.toIntOrNull() }
        for (index in 0 until (nr?.length() ?: 0)) {
            val carrier = nr!!.optJSONObject(index) ?: continue
            if (carrier.has("band") && !carrier.isNull("band") || !carrier.has("arfcn")) continue
            val band = nrBandForArfcn(carrier.optLong("arfcn"), mcc = mcc) ?: continue
            carrier.put("band", band)
            changed = true
        }
        return if (changed) stats.toString() else json
    }

    /** An NR cell by its channel and PCI. */
    data class NrCellId(val arfcn: Long, val pci: Int)

    /** A cell's identity, network, TAC and bandwidth, as named somewhere in the archive. */
    class Named(val cellId: Long?, val tac: Int?, val network: NasPlmn?, val bandwidthMhz: Double?)

    /**
     * Every LTE cell the archive names: from B0C2 first, else from its SIB1 (with the MIB's bandwidth if from the same
     * cell). Gaps are filled from Apple's QMI message 0x5556 in the system log ([IphoneQmi.AppleCells]: the primary
     * cell's identity and bandwidth, other carriers' bandwidths); a cell's values hold for the whole hour, and a
     * seconds-long trace may have neither B0C2 nor SIB1.
     */
    fun identities(lines: List<String>): Map<LteCellId, Named> {
        val out = HashMap<LteCellId, Named>()
        val mib = HashMap<Int, ByteArray>()
        val apple = HashMap<LteCellId, Named>()
        for (line in lines) {
            if (line.startsWith("C ")) {
                val parts = line.split(' ', limit = 4)
                if (parts.size < 4) continue
                val info = runCatching { servingCellInfo(hexToBytes(parts[3])) }.getOrNull() ?: continue
                out[info.first] = info.second
            } else if (line.startsWith("Q ")) {
                val packet = IphoneQmi.packet(line) ?: continue
                if (packet.service != 0x03 || packet.message != 0x5556) continue
                val cells = IphoneQmi.answer(packet)?.let(IphoneQmi.AppleCells::of) ?: continue
                cells.pcell?.let { p ->
                    val network = NasPlmn("%03d".format(p.mcc), if (p.mnc >= 100) "%03d".format(p.mnc) else "%02d".format(p.mnc))
                    apple[LteCellId(p.earfcn.toLong(), p.pci)] = Named(p.cellId, p.tac, network, p.widthKhz?.let { it / 1000.0 })
                }
                for (c in cells.scells) {
                    val id = LteCellId(c.earfcn.toLong(), c.pci)
                    val width = c.widthKhz?.let { it / 1000.0 } ?: apple[id]?.bandwidthMhz
                    apple[id] = Named(apple[id]?.cellId, apple[id]?.tac, apple[id]?.network, width)
                }
            } else if (line.startsWith("L ")) {
                for (log in signalling(line.substring(2))) {
                    when (log.code) {
                        L3.LTE_MIB_LOG -> mib[log.sim] = log.payload
                        L3.LTE_RRC -> {
                            val heard = runCatching { HeardCell.of(log.payload, mib[log.sim]) }.getOrNull() ?: continue
                            val id = LteCellId(heard.earfcn.toLong(), heard.pci)
                            if (id !in out) out[id] = Named(heard.cellId, heard.tac, heard.network, heard.bandwidthMhz)
                        }
                    }
                }
            }
        }
        for ((id, q) in apple) {
            val known = out[id]
            out[id] = if (known == null) q else Named(
                known.cellId ?: q.cellId, known.tac ?: q.tac, known.network ?: q.network, known.bandwidthMhz ?: q.bandwidthMhz,
            )
        }
        return out
    }

    /**
     * Every SA NR cell the system log's QMI names ([IphoneQmi]): from the system info (network, TAC, identity, with
     * channel and PCI), else from Apple's 0x5556 (the same plus bandwidth). An SA trace names none: there is no B0C2,
     * and the SIB1 read before connecting is rarely within seconds of trace.
     */
    fun nrIdentities(lines: List<String>): Map<NrCellId, Named> {
        val out = HashMap<NrCellId, Named>()
        fun put(id: NrCellId, q: Named) {
            val known = out[id]
            out[id] = if (known == null) q else Named(
                known.cellId ?: q.cellId, known.tac ?: q.tac, known.network ?: q.network, known.bandwidthMhz ?: q.bandwidthMhz,
            )
        }
        for (line in lines) {
            if (!line.startsWith("Q ")) continue
            val packet = IphoneQmi.packet(line) ?: continue
            if (packet.service != 0x03) continue
            val reply = when (packet.message) {
                0x004E, 0x004D, 0x5556 -> IphoneQmi.answer(packet) ?: continue
                else -> continue
            }
            if (packet.message == 0x5556) {
                for (cell in IphoneQmi.AppleCells.of(reply)?.sa.orEmpty()) {
                    val network = NasPlmn("%03d".format(cell.mcc), if (cell.mnc >= 100) "%03d".format(cell.mnc) else "%02d".format(cell.mnc))
                    put(NrCellId(cell.arfcn.toLong(), cell.pci), Named(cell.cellId, cell.tac, network, cell.widthKhz?.let { it / 1000.0 }))
                }
            } else {
                val system = runCatching { NasSystem.of(reply) }.getOrNull() ?: continue
                if (!system.inService(Rat.NR) && !system.limited(Rat.NR)) continue
                val arfcn = system.nrArfcn?.takeIf { it > 0 } ?: continue
                val pci = system.nrPci ?: continue
                put(NrCellId(arfcn, pci), Named(system.nrCellId, system.nrTac, system.camp(Rat.NR)?.network ?: system.network, null))
            }
        }
        return out
    }

    /**
     * LTE RRC Serving Cell Info (0xB0C2), version 3: [u8 version][u16 PCI][u32 EARFCN][u32 UL EARFCN][u8 DL and u8 UL
     * resource blocks][u32 cell identity][u16 TAC][u32 band][u16 MCC][u8 MNC digits][u16 MNC]…; matches iOS's field
     * test mode with the M25 modem. Other versions are not read.
     */
    fun servingCellInfo(payload: ByteArray): Pair<LteCellId, Named>? {
        if (payload.size < 28 || payload[0].toInt() != 3) return null
        fun u(at: Int, size: Int): Long = (0 until size).fold(0L) { value, i -> value or ((payload[at + i].toLong() and 0xFF) shl (8 * i)) }
        val pci = u(1, 2).toInt()
        val earfcn = u(3, 4)
        val blocks = u(11, 1).toInt()
        val cellId = u(13, 4)
        val tac = u(17, 2).toInt()
        val mcc = u(23, 2).toInt()
        val digits = u(25, 1).toInt()
        val mnc = u(26, 2).toInt()
        val network = if (mcc in 1..999 && (digits == 2 && mnc < 100 || digits == 3 && mnc < 1000)) NasPlmn("%03d".format(mcc), "%0${digits}d".format(mnc)) else null
        val width = mapOf(6 to 1.4, 15 to 3.0, 25 to 5.0, 50 to 10.0, 75 to 15.0, 100 to 20.0)[blocks]
        return LteCellId(earfcn, pci) to Named(cellId, tac, network, width)
    }

    /** The logs in the helper's "l3" reply. */
    fun signalling(reply: String): List<QcLogRaw> {
        val msgs = runCatching { JSONObject(reply).optJSONArray("msgs") }.getOrNull() ?: return emptyList()
        val out = ArrayList<QcLogRaw>(msgs.length())
        for (index in 0 until msgs.length()) {
            val item = msgs.optJSONObject(index) ?: continue
            val payload = runCatching { hexToBytes(item.optString("hex")) }.getOrNull() ?: continue
            out += QcLogRaw(item.optLong("n"), item.optLong("t"), item.optInt("sim", 1), item.optInt("code"), payload)
        }
        return out
    }

    /**
     * Builds a SIM's cells from the statistics alone: LTE carriers (primary first) with the NR leg, or NR alone (SA);
     * then the neighbours. Null if the modem had no carrier for it (no service, or only the other SIM's logs).
     */
    fun sim(slot: Int, stats: DiagStats, named: Map<LteCellId, Named>, nrNamed: Map<NrCellId, Named> = emptyMap()): SimRadio? {
        val lte = stats.carriers.filter { it.earfcn != null && it.pci != null }.sortedBy { it.slot }
        val nr = stats.nr.sortedWith(compareBy({ it.pcell != true }, { it.cc }))
        if (lte.isEmpty() && nr.isEmpty()) return null
        val cells = ArrayList<RadioCell>()
        for (carrier in lte) {
            val earfcn = carrier.earfcn!!.toInt()
            val primary = carrier.slot == 0
            val known = named[LteCellId(carrier.earfcn!!, carrier.pci!!)]
            cells += RadioCell(
                rat = Rat.LTE, role = if (primary) CellRole.PRIMARY else CellRole.SECONDARY,
                mcc = known?.network?.mcc, mnc = known?.network?.mnc, tac = known?.tac, cellId = known?.cellId,
                pci = carrier.pci, arfcn = earfcn, band = carrier.band ?: lteBandForEarfcn(earfcn),
                bandwidthKhz = (carrier.bandwidthMhz ?: known?.bandwidthMhz)?.let { (it * 1000).roundToInt() },
                rsrp = carrier.rsrp, rsrq = carrier.rsrq, sinr = carrier.sinr,
                cqi = carrier.cqi0?.roundToInt(),
                timingAdvance = stats.lteTimingAdvance.takeIf { primary },
            )
        }
        // With LTE, all NR carriers form the secondary leg; in SA the modem's primary carrier comes first.
        for ((index, carrier) in nr.withIndex()) {
            val primary = lte.isEmpty() && index == 0
            // SA primary cell as the system log's QMI names it: network, TAC, identity.
            val known = if (primary) nrNamed[NrCellId(carrier.arfcn, carrier.pci)] else null
            cells += RadioCell(
                rat = Rat.NR, role = if (primary) CellRole.PRIMARY else CellRole.SECONDARY,
                mcc = known?.network?.mcc, mnc = known?.network?.mnc, tac = known?.tac, cellId = known?.cellId,
                pci = carrier.pci, arfcn = carrier.arfcn.toInt(), band = carrier.band ?: nrBandForArfcn(carrier.arfcn),
                bandwidthKhz = carrier.bandwidthMhz?.let { it * 1000 } ?: known?.bandwidthMhz?.let { (it * 1000).roundToInt() },
                rsrp = carrier.rsrp, rsrq = carrier.rsrq, sinr = carrier.sinr, cqi = carrier.cqi, beam = carrier.ssb,
                timingAdvance = stats.nrTimingAdvance.takeIf { primary },
            )
        }
        // A neighbour that is also an aggregated carrier already has its carrier row: skip it.
        for (cell in stats.lteNeighbours) {
            if (cells.any { it.rat == Rat.LTE && it.pci == cell.pci && it.arfcn?.toLong() == cell.earfcn }) continue
            cells += RadioCell(
                rat = Rat.LTE, role = CellRole.NEIGHBOUR, pci = cell.pci, arfcn = cell.earfcn.toInt(),
                band = lteBandForEarfcn(cell.earfcn.toInt()), rsrp = cell.rsrp, rsrq = cell.rsrq,
            )
        }
        for (beam in stats.nrNeighbours.orEmpty()) {
            cells += RadioCell(
                rat = Rat.NR, role = CellRole.NEIGHBOUR, pci = beam.pci, arfcn = beam.arfcn.toInt(),
                rsrp = beam.rsrp, rsrq = beam.rsrq, sinr = beam.sinr, beam = beam.beam,
            )
        }
        val mode = when {
            lte.isNotEmpty() && nr.isNotEmpty() -> NetworkMode.NR_NSA
            lte.any { it.slot > 0 && it.state == 2 } -> NetworkMode.LTE_CA
            lte.isNotEmpty() -> NetworkMode.LTE
            else -> NetworkMode.NR_SA
        }
        return SimRadio(slot + 1, slot, "", mode, cells.ordered(), diag = stats)
    }
}
