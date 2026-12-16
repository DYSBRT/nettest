package com.efira.app.modem.sec

import com.efira.app.modem.CellRole
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading

/**
 * Detects a stale NCI and TAC on a Shannon reading's NR primary cell. The serving cell list (metric 43; 42 on older
 * interfaces) names the new primary cell right after a handover but keeps the previous cell's NCI and TAC until the
 * phone reads the new SIB1 (or re-establishes, or goes idle): 2–2.5 s after most handovers on an Exynos 5400 on
 * Telekom.de SA. With a wrong NCI the cell files would give the cell another's name and map position.
 *
 * An NCI is bound to the cell (PCI and SSB channel) it first came with. Seen again with another cell it is stale, and
 * the reading drops it (and the TAC) until a new one comes. This depends on earlier readings, so it is computed in
 * order, live and on replay alike (com.efira.app.modem.log.ModemSession), and not stored in the log.
 */
class SdmNrIdentity {
    private class Bound(val nci: Long, val pci: Int?, val arfcn: Int?)

    /** By slot: the latest new NCI and the cell it came with. */
    private val bound = HashMap<Int, Bound>()

    /**
     * Slots whose NR primary cell in [reading] (the next in order) carries a previous cell's identity; empty for
     * readings not from a Shannon modem.
     */
    fun stale(reading: Reading.Cells): Set<Int> {
        if (reading.sdm == null) return emptySet()
        val stale = HashSet<Int>()
        for (sim in reading.snapshot.sims) {
            val cell = sim.primary?.takeIf { it.rat == Rat.NR } ?: continue
            val nci = cell.cellId ?: continue
            val was = bound[sim.slot]
            if (was == null || was.nci != nci) bound[sim.slot] = Bound(nci, cell.pci, cell.arfcn)
            else if (was.pci != cell.pci || was.arfcn != cell.arfcn) stale += sim.slot
        }
        return stale
    }

    companion object {
        /** [reading] without the NCI and TAC of the NR primary cell in each of [slots]. */
        fun without(reading: Reading.Cells, slots: Set<Int>): Reading.Cells {
            if (slots.isEmpty()) return reading
            val sims = reading.snapshot.sims.map { sim ->
                if (sim.slot !in slots) return@map sim
                sim.copy(cells = sim.cells.map { if (it.role == CellRole.PRIMARY && it.rat == Rat.NR) it.copy(cellId = null, tac = null) else it })
            }
            return reading.copy(snapshot = reading.snapshot.copy(sims = sims))
        }
    }
}
