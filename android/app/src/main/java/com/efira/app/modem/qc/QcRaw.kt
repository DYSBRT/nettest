package com.efira.app.modem.qc

import com.efira.app.modem.Blocked
import com.efira.app.modem.CellRole
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.RadioSnapshot
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import com.efira.app.modem.ordered
import org.json.JSONObject

/**
 * One SIM's part of a round as the helpers returned it, before decoding: QMI answers by [QmiReads] key and the
 * diagnostics helper's statistics line (for every SIM from helper version 8, only the selected SIM before).
 * Modem logs store rounds in this shape, so a log read back goes through the same decoding as live data, including
 * later improvements.
 */
class QcSimRaw(
    /** SIM slot, 0-based. */
    val slot: Int,
    val subscriptionId: Int,
    val carrier: String,
    /** Whether the phone's SIM list names this slot (an unlisted slot counts only with cells on it). */
    val known: Boolean,
    val frames: Map<String, ByteArray>,
    /** The diagnostics helper's `stats` reply, verbatim. */
    val stats: String?,
)

/** One raw round of every SIM, and when it ended. */
class QcRaw(val at: Long, val sims: List<QcSimRaw>)

/**
 * A raw log from the diagnostics helper (`l3`): number, time, SIM (1, 2), log code and payload. [tick] is the modem's
 * own timestamp where the helper gives it (Shannon: the SDM header's, 1/32768 s), else null.
 */
class QcLogRaw @JvmOverloads constructor(
    val number: Long, val at: Long, val sim: Int, val code: Int, val payload: ByteArray, val tick: Long? = null,
)

/** Decodes raw rounds and logs, the same way for the live modem and for a log read back. */
object QcDecode {
    fun reading(raw: QcRaw): Reading {
        val sims = ArrayList<SimRadio>()
        val rounds = raw.sims.map { sim ->
            val frames = HashMap<String, QmiReply>()
            for ((key, bytes) in sim.frames) {
                if (key in QmiReads.HEARD) continue
                try {
                    frames[key] = QmiReply.parse(bytes)
                } catch (_: Exception) {
                    // An unparsable frame counts as no read.
                }
            }
            val heard = runCatching { HeardCell.of(sim.frames[QmiReads.SIB1], sim.frames[QmiReads.MIB]) }.getOrNull()
            sim to QmiRound(frames, heard)
        }
        // A listed SIM stays while the other SIM answers, even if its own round did not (out of service after a lock
        // on a band with no cell): it is out of service, not gone, so its lock can still be released. No answer for
        // any SIM (modem restarting) still means no SIM.
        val anyAnswered = rounds.any { (_, round) -> round.answered }
        for ((sim, round) in rounds) {
            val shown = if (round.answered) sim.known || round.cells().isNotEmpty() else sim.known && anyAnswered
            if (!shown) continue
            val measured = sim.stats?.let { line -> runCatching { DiagStats.parse(JSONObject(line)) }.getOrNull() }
            sims += round.sim(sim.subscriptionId, sim.slot, sim.carrier).withDiag(measured, round.lteConnected)
        }
        if (sims.isEmpty()) return Reading.Stopped(Blocked.NO_SIM)
        return Reading.Cells(RadioSnapshot(SourceKind.QUALCOMM, raw.at, sims), raw)
    }

    /**
     * Decodes a raw log. [stream] carries state from earlier logs (split messages, a message two logs carry); null
     * reads the log on its own. [shannon]: the Shannon decoder state, the stream's by default; with neither, a Shannon
     * log is read on its own too.
     */
    fun log(raw: QcLogRaw, stream: L3Stream? = null, shannon: com.efira.app.modem.sec.SdmState? = stream?.shannon): ModemLog? {
        // MediaTek signalling and random access (from md_monitor or the classic trace) use codes of their own.
        if (com.efira.app.modem.mtk.MtkRach.isRach(raw.code)) return com.efira.app.modem.mtk.MtkRach.log(raw)
        if (com.efira.app.modem.mtk.MtkSignal.isSignal(raw.code)) return com.efira.app.modem.mtk.MtkSignal.log(raw)?.from(raw.code, com.efira.app.modem.mtk.MtkSignal.head(raw))
        // Android telephony events and data connections seen by the shell user (no root, via Shizuku).
        if (ShellLogs.isShell(raw.code)) return ShellLogs.log(raw)
        // Qualcomm event reports, which the helper mixes into the logs.
        if (raw.code == DiagEvents.CODE) return DiagEvents.parse(raw.number, raw.at, raw.sim, raw.payload)
        // Shannon signalling uses its own codes in the same log (Qualcomm's 3G NAS log code falls inside that range).
        if (raw.code != L3.UMTS_NAS_LOG && com.efira.app.modem.sec.SdmRaw.isSignal(raw.code)) {
            return if (stream?.repeated(raw) == true) null else com.efira.app.modem.sec.SdmDecode.log(raw, shannon ?: com.efira.app.modem.sec.SdmState())
        }
        val whole = if (stream != null) stream.next(raw) ?: return null else raw
        return L3.parse(whole.number, whole.at, whole.sim, whole.code, whole.payload) ?: RachLogs.parse(whole.number, whole.at, whole.sim, whole.code, whole.payload)
    }

    /**
     * Merges diagnostics into the cells: the serving cell gets the CQI the phone last reported (QMI has none), an
     * aggregated carrier without a QMI level gets the measured one; neighbours keep QMI's levels only.
     *
     * SINR is the measured one wherever the diagnostics have it: QMI's signal info holds a value for 3–6 s or longer
     * (it moves mostly with its own whole-dB RSRP), so it lagged seconds behind. The NR leg's SS-RSRP and RSRQ come
     * from the same signal info, so they are replaced too; LTE RSRP and RSRQ come from the cell list, fresh every
     * 250 ms, and stay.
     */
    private fun SimRadio.withDiag(stats: DiagStats?, lteConnected: Boolean?): SimRadio {
        if (stats == null) return this
        val sim = withDiagLeg(stats, lteConnected)
        val measured = stats.withoutGoneLeg(sim).withNrPrimary(sim.cells).withHeldSinr(sim.cells)
        val filled = sim.cells.map { cell ->
            if (cell.rat == Rat.NR) return@map cell.withNr(measured)
            if (cell.rat != Rat.LTE) return@map cell
            if (cell.role == CellRole.PRIMARY) {
                val pcell = measured.forPcell((cell.arfcn ?: return@map cell).toLong(), cell.pci ?: return@map cell) ?: return@map cell
                return@map cell.copy(
                    cqi = pcell.cqi0?.let { Math.round(it).toInt() } ?: cell.cqi,
                    sinr = pcell.sinr ?: cell.sinr,
                )
            }
            // Neighbours get no SINR: B193 has neighbour records only around a change (2–8 s after data starts on the
            // X52, one or two cells), and their SINR can be nonsense (on the X85 a cell 8 dB below the PCell on its
            // channel read 21.8 dB beside an RSRQ of −16.6 in the same record).
            if (cell.role != CellRole.SECONDARY) return@map cell
            val carrier = measured.forScell((cell.arfcn ?: return@map cell).toLong(), cell.pci ?: return@map cell) ?: return@map cell
            if (cell.rsrp != null) cell.copy(sinr = carrier.sinr ?: cell.sinr)
            else cell.copy(rsrp = carrier.rsrp, rsrq = carrier.rsrq, sinr = carrier.sinr)
        }
        return sim.copy(cells = filled.withNrCarriers(measured) + measured.nrNeighbourCells(), diag = measured)
    }

    /**
     * The NR leg beside LTE from the diagnostics while QMI names none yet. QMI's system and signal info name a new leg
     * 3 s after the secondary cell group was added (2969–3000 ms on an X85 and an X105, every time), so the leg came
     * late and a shorter one never; the helper has its carriers from the first round. They count only as RRC
     * configured them (B825: DL channel known, state not IDLE), and only while the LTE anchor is RRC connected
     * ([lteConnected], QMI's flag; where QMI gives none, the anchor sent PUCCH in the window). The helper drops released
     * carriers only with the next B825, up to a round after QMI marks LTE idle; and after LTE idle → NR SA, QMI says LTE
     * for about a second while the helper already has the SA cell. The leg's cell is the carrier marked primary, else
     * the one with an uplink (EN-DC sends NR uplink on the PSCell), else the lowest carrier index.
     *
     * B825 can also name a leg that is gone: after an LTE handover or re-establishment without the secondary group, or
     * a new connection after a detach, the modem keeps the last configuration as CONNECTED until the next group is added
     * (SM8550, SM8350: tens of seconds). So a configured carrier must also be in use in this window ([inUse]).
     */
    private fun SimRadio.withDiagLeg(stats: DiagStats, lteConnected: Boolean?): SimRadio {
        if (mode != NetworkMode.LTE && mode != NetworkMode.LTE_CA) return this
        if (cells.any { it.rat == Rat.NR && it.role != CellRole.NEIGHBOUR }) return this
        if (stats.nrRrcState == "IDLE") return this
        val configured = stats.nr.filter { it.dlArfcn != null }
        if (configured.none { it.inUse }) return this
        val anchor = cells.firstOrNull { it.rat == Rat.LTE && it.role == CellRole.PRIMARY } ?: return this
        val connected = lteConnected ?: (stats.forPcell((anchor.arfcn ?: return this).toLong(), anchor.pci ?: return this)?.ulPucch != null)
        if (!connected) return this
        val carrier = configured.firstOrNull { it.pcell == true }
            ?: configured.filter { it.ulArfcn != null }.minByOrNull { it.cc }
            ?: configured.minBy { it.cc }
        val leg = RadioCell(rat = Rat.NR, role = CellRole.SECONDARY, pci = carrier.pci, arfcn = carrier.arfcn.toInt(), band = carrier.band ?: nrBandForArfcn(carrier.arfcn))
        return copy(mode = NetworkMode.NR_NSA, cells = (cells + leg).ordered())
    }

    /**
     * Whether the carrier carried blocks either way or a channel report in this window. Its levels don't tell: the
     * helper holds the last ones 5 s after the cell is gone.
     */
    private val DiagNrCarrier.inUse: Boolean get() = transportBlocks > 0 || ulMbps != null || cqi != null

    /**
     * Beside LTE with no leg, NR carriers not in use are a leg that is gone (see [withDiagLeg]): they are left out, or
     * the pages would still read the SIM as NSA and show the gone cell.
     */
    private fun DiagStats.withoutGoneLeg(sim: SimRadio): DiagStats {
        if (sim.mode != NetworkMode.LTE && sim.mode != NetworkMode.LTE_CA) return this
        if (nr.all { it.inUse }) return this
        return copy(nr = nr.filter { it.inUse })
    }

    /**
     * Picks the primary NR carrier when the helper names none. The helper learns it only from B823, which comes with a
     * cell change, so on a connection set up before the app started every carrier has a null pcell until the next
     * handover. The PCell is then the carrier of QMI's serving NR cell: the primary in SA, the leg beside LTE in NSA
     * (QMI names only the leg's primary cell there); the other carriers are SCells.
     */
    private fun DiagStats.withNrPrimary(cells: List<RadioCell>): DiagStats {
        if (nr.isEmpty() || nr.any { it.pcell != null }) return this
        val serving = cells.firstOrNull { it.rat == Rat.NR && it.role == CellRole.PRIMARY }
            ?: cells.firstOrNull { it.rat == Rat.NR && it.role == CellRole.SECONDARY } ?: return this
        val primary = serving.nrCarrier(this) ?: return this
        return copy(nr = nr.map { it.copy(pcell = it === primary) })
    }

    /**
     * Fills the primary NR carrier's SS-SINR from QMI's signal info when the diagnostics measured none, matching the
     * serving cell's own fallback (an X105 (SM8975) encrypts the log the SINR comes in). QMI gives
     * only the serving cell's value, held for seconds; SCells stay empty.
     */
    private fun DiagStats.withHeldSinr(cells: List<RadioCell>): DiagStats {
        val primary = nr.firstOrNull { it.pcell == true } ?: return this
        if (primary.sinr != null) return this
        val serving = cells.firstOrNull { it.rat == Rat.NR && it.role == CellRole.PRIMARY }
            ?: cells.firstOrNull { it.rat == Rat.NR && it.role == CellRole.SECONDARY } ?: return this
        val held = serving.sinr ?: return this
        if (serving.nrCarrier(this) !== primary) return this
        return copy(nr = nr.map { if (it === primary) it.copy(sinr = held) else it })
    }

    /** The diagnostics carrier matching a QMI NR cell: same PCI where QMI gives one, and same channel. */
    private fun RadioCell.nrCarrier(measured: DiagStats): DiagNrCarrier? {
        val channel = arfcn?.toLong()
        if (pci == null && channel == null) return null
        // QMI gives the SSB ARFCN, or in SA sometimes the carrier's own ARFCN.
        return measured.nr.firstOrNull { (pci == null || it.pci == pci) && (channel == null || it.arfcn == channel || it.dlArfcn == channel) }
    }

    /**
     * Gives a serving NR cell its carrier's measured levels, serving beam and bandwidth (QMI gives none for NR). QMI
     * names an NR SCell by channel only, so its PCI comes from the carrier too. The band is the modem's (B825) where
     * it fits the channel: QMI's is just the most common band for the channel, n78 where Verizon's C-band is n77 (seen
     * on an SM8850: PCell n78, its SCell on the same channel n77).
     */
    private fun RadioCell.withNr(measured: DiagStats): RadioCell {
        if (role == CellRole.NEIGHBOUR) return this
        val carrier = nrCarrier(measured) ?: return this
        return copy(
            pci = pci ?: carrier.pci, rsrp = carrier.rsrp ?: rsrp, rsrq = carrier.rsrq ?: rsrq, sinr = carrier.sinr ?: sinr, beam = carrier.ssb ?: beam,
            bandwidthKhz = bandwidthKhz ?: carrier.bandwidthMhz?.let { it * 1000 },
            band = carrier.band?.takeIf { arfcn == null || nrBandFitsArfcn(it, arfcn.toLong()) } ?: band,
        )
    }

    /**
     * Appends diagnostics NR carriers that QMI lists no cell for: beside LTE, QMI names only the leg's primary cell,
     * so SCells of the leg's own aggregation (NSA with NR CA) are known only from diagnostics. Added only next to a
     * serving NR cell (QMI's, or the leg withDiagLeg took from the diagnostics) the diagnostics also know, and never a
     * carrier marked primary: the helper keeps the carriers of a leg that has gone or changed.
     */
    private fun List<RadioCell>.withNrCarriers(measured: DiagStats): List<RadioCell> {
        val last = indexOfLast { it.rat == Rat.NR && it.role != CellRole.NEIGHBOUR }
        if (last < 0) return this
        val listed = filter { it.rat == Rat.NR && it.role != CellRole.NEIGHBOUR }.mapNotNull { it.nrCarrier(measured) }
        if (listed.isEmpty()) return this
        val more = measured.nr.filter { carrier -> carrier.pcell != true && listed.none { it === carrier } }.map { carrier ->
            RadioCell(
                rat = Rat.NR, role = CellRole.SECONDARY, pci = carrier.pci, arfcn = carrier.arfcn.toInt(),
                band = carrier.band ?: nrBandForArfcn(carrier.arfcn), bandwidthKhz = carrier.bandwidthMhz?.let { it * 1000 },
                rsrp = carrier.rsrp, rsrq = carrier.rsrq, sinr = carrier.sinr, beam = carrier.ssb,
            )
        }
        if (more.isEmpty()) return this
        return subList(0, last + 1) + more + subList(last + 1, size)
    }

    /**
     * NR cells the modem hears besides the serving ones (B97F), which QMI doesn't list: one row per measured beam
     * (channel, PCI, SSB index) with its filtered levels, strongest first. The helper omits each serving cell's
     * serving beam; its other beams stay.
     */
    private fun DiagStats.nrNeighbourCells(): List<RadioCell> = nrNeighbours.orEmpty().map { beam ->
        RadioCell(rat = Rat.NR, role = CellRole.NEIGHBOUR, pci = beam.pci, arfcn = beam.arfcn.toInt(), rsrp = beam.rsrp, rsrq = beam.rsrq, sinr = beam.sinr, beam = beam.beam)
    }
}
