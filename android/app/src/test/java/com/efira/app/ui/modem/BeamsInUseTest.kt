package com.efira.app.ui.modem

import com.efira.app.modem.CellLock
import com.efira.app.modem.CellRole
import com.efira.app.modem.RadioCell
import com.efira.app.modem.Rat
import com.efira.app.modem.ResolvedCell
import org.junit.Assert.assertEquals
import org.junit.Test

/** The cells in use whose other beams the NR table lists among its neighbours: their PCI is marked on each of the rows. */
class BeamsInUseTest {
    private fun cell(role: CellRole, arfcn: Int, pci: Int, beam: Int) =
        ResolvedCell(RadioCell(Rat.NR, role, arfcn = arfcn, pci = pci, beam = beam), null, null)

    // NR SA (Telekom.de, 3 carriers): the P cell 695 heard on four other beams, a neighbour 694 on two.
    private val rows = listOf(
        cell(CellRole.PRIMARY, 641760, 695, 3), cell(CellRole.SECONDARY, 154570, 470, 3), cell(CellRole.SECONDARY, 431070, 755, 3),
        cell(CellRole.NEIGHBOUR, 641760, 695, 4), cell(CellRole.NEIGHBOUR, 641760, 693, 5), cell(CellRole.NEIGHBOUR, 641760, 695, 5),
        cell(CellRole.NEIGHBOUR, 641760, 695, 1), cell(CellRole.NEIGHBOUR, 641760, 695, 2), cell(CellRole.NEIGHBOUR, 154570, 468, 3),
        cell(CellRole.NEIGHBOUR, 641760, 694, 4), cell(CellRole.NEIGHBOUR, 431070, 753, 3), cell(CellRole.NEIGHBOUR, 641760, 694, 2),
    )

    @Test
    fun onlyTheCellInUseHeardAgainIsMarked() {
        assertEquals(setOf(CellLock(641760, 695)), beamsInUse(rows))
    }

    @Test
    fun theSamePciOnAnotherChannelIsAnotherCell() {
        val other = rows + cell(CellRole.NEIGHBOUR, 643334, 470, 2)
        assertEquals(setOf(CellLock(641760, 695)), beamsInUse(other))
    }

    @Test
    fun anAggregatedCellsBeamsToo() {
        val withS1 = rows + cell(CellRole.NEIGHBOUR, 154570, 470, 6)
        assertEquals(setOf(CellLock(641760, 695), CellLock(154570, 470)), beamsInUse(withS1))
    }

    @Test
    fun noBeamsNoMarks() {
        assertEquals(emptySet<CellLock>(), beamsInUse(rows.filter { it.cell.pci != 695 || it.cell.role != CellRole.NEIGHBOUR }))
    }
}
