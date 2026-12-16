package com.efira.app.modem.sec

import com.efira.app.modem.qc.RachConfig

/**
 * What [SdmDecode] carries from a Shannon modem's readings and signalling to the ones after them, one per stream: the
 * live modem's ([ShannonSource]; its log decodes the signalling with the same state), a log read back
 * ([com.efira.app.modem.log.ModemSession.load]), an anonymous copy being made. A past moment decoded again uses a
 * [copy], so it cannot change what the live stream decodes next.
 *
 * Guarded by its own lock: a [copy] may be taken on another thread than the one decoding into it.
 */
class SdmState {
    /** Each SIM's last NR accesses and their cells, oldest dropped first ([SdmDecode.nrTaOfCell]). */
    internal val accessCells = HashMap<Int, ArrayDeque<AccessCell>>()

    /** Per SIM: what its LTE random access needs from its readings. */
    internal val rachStates = HashMap<Int, RachState>()

    /** The CID each 2G serving cell was read with, for readings that carry none of their own. */
    internal val cellIdOf = HashMap<GsmCellKey, Int>()

    /** LAC and CID (packed) of cells whose own SI 3 gave a padding-like CID. */
    internal val paddingLikeCells = HashSet<Int>()

    /** The PHY carrier each SCell was last paired with by RBs, keyed by the SCell's SSB channel and PCI. */
    internal val carrierOf = HashMap<Long, Int>()

    /** The MCS table the NR uplink last used, as its block sizes showed (true: up to 256QAM); null until known. */
    internal var uplinkTo256: Boolean? = null

    /** A snapshot: decoding into it leaves this one unchanged. */
    fun copy(): SdmState = synchronized(this) {
        val copy = SdmState()
        for ((slot, cells) in accessCells) copy.accessCells[slot] = ArrayDeque(cells)
        for ((sim, rach) in rachStates) copy.rachStates[sim] = rach.copy()
        copy.cellIdOf.putAll(cellIdOf)
        copy.paddingLikeCells.addAll(paddingLikeCells)
        copy.carrierOf.putAll(carrierOf)
        copy.uplinkTo256 = uplinkTo256
        copy
    }

    /** An NR random access (record arrival, ms) and the primary cell it was made on: SSB NR-ARFCN and PCI. */
    internal class AccessCell(val at: Long, val arfcn: Int, val pci: Int)

    /** What a SIM's random access needs from its readings: cell settings, path loss, last preamble. */
    internal class RachState(var config: RachConfig? = null, var preambles: Int? = null, var pathloss: Double? = null, var preamble: Int? = null) {
        fun copy() = RachState(config, preambles, pathloss, preamble)
    }

    /** A 2G cell without its CID. */
    internal data class GsmCellKey(val mcc: String, val mnc: String, val lac: Int, val arfcn: Int, val bsic: Int?)
}
