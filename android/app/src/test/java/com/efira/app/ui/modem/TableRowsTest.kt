package com.efira.app.ui.modem

import com.efira.app.modem.CellRole
import com.efira.app.modem.RadioCell
import com.efira.app.modem.Rat
import com.efira.app.modem.ResolvedCell
import org.junit.Assert.assertEquals
import org.junit.Test

/** Cell tables cut to their row limit: serving cells always, then the strongest neighbours in their own order. */
class TableRowsTest {
    private fun cell(role: CellRole, pci: Int, rsrp: Double?) = ResolvedCell(RadioCell(Rat.NR, role, pci = pci, rsrp = rsrp), null, null)

    // An NSA table: P, S1, S2 and five neighbours.
    private val rows = listOf(
        cell(CellRole.PRIMARY, 40, -87.3), cell(CellRole.SECONDARY, 34, -79.5), cell(CellRole.SECONDARY, 219, -91.2),
        cell(CellRole.NEIGHBOUR, 39, -89.9), cell(CellRole.NEIGHBOUR, 796, -92.4), cell(CellRole.NEIGHBOUR, 67, -97.6),
        cell(CellRole.NEIGHBOUR, 576, -82.0), cell(CellRole.NEIGHBOUR, 597, -90.0),
    )

    @Test
    fun sixRowsKeepTheServingAndTheThreeStrongest() {
        assertEquals(listOf(40, 34, 219, 39, 576, 597), fewest(rows, 6).map { it.cell.pci })
    }

    @Test
    fun noLimitOrRoomEnoughKeepsAll() {
        assertEquals(rows, fewest(rows, 0))
        assertEquals(rows, fewest(rows, 8))
    }

    @Test
    fun servingRowsAreNeverCutAndLeaveHalfTheRowsToNeighbours() {
        assertEquals(listOf(40, 34, 219, 576), fewest(rows, 2).map { it.cell.pci })
    }

    @Test
    fun nrDcsEightCarriersLeaveFourNeighbours() {
        // Verizon: n77 and seven n261 serving, five n77 neighbours; eight rows.
        val serving = listOf(cell(CellRole.PRIMARY, 522, -69.4)) + (1..7).map { cell(CellRole.SECONDARY, 955, null) }
        val neighbours = listOf(611 to -76.6, 930 to -81.5, 994 to -83.2, 794 to -85.5, 316 to -112.2).map { (pci, rsrp) -> cell(CellRole.NEIGHBOUR, pci, rsrp) }
        assertEquals(serving.map { it.cell.pci } + listOf(611, 930, 994, 794), fewest(serving + neighbours, 8).map { it.cell.pci })
    }
}
