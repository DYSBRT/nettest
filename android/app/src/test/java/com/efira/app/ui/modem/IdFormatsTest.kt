package com.efira.app.ui.modem

import com.efira.app.core.CellIdFormat
import com.efira.app.core.NumberFormat
import com.efira.app.modem.Rat
import org.junit.Assert.assertEquals
import org.junit.Test

/** Identity formats other than PCI and NR cell: TAC and LAC, LTE, WCDMA and GSM cells. */
class IdFormatsTest {
    @Test
    fun numbersInDecimalOrHex() {
        assertEquals("41003", NumberFormat.DECIMAL.write(41003))
        assertEquals("A02B", NumberFormat.HEX.write(41003))
    }

    @Test
    fun lteCellSplitsAtItsLastEightBits() {
        // ECI 30805761: eNB 120335, cell 1.
        assertEquals("30805761", CellIdFormat.DECIMAL.write(30805761, IdFormats.LTE_CELL_BITS))
        assertEquals("1D60F01", CellIdFormat.HEX.write(30805761, IdFormats.LTE_CELL_BITS))
        assertEquals("120335 / 1", CellIdFormat.SPLIT.write(30805761, IdFormats.LTE_CELL_BITS))
        assertEquals("1D60F / 1", CellIdFormat.SPLIT_HEX.write(30805761, IdFormats.LTE_CELL_BITS))
    }

    @Test
    fun wcdmaCellSplitsIntoRncAndCell() {
        // UC-Id 30213330: RNC 461, cell 1234.
        assertEquals("461 / 1234", CellIdFormat.SPLIT.write(30213330, IdFormats.WCDMA_CELL_BITS))
        assertEquals("1CD / 4D2", CellIdFormat.SPLIT_HEX.write(30213330, IdFormats.WCDMA_CELL_BITS))
    }

    @Test
    fun startsWithExpectedCellIdFormats() {
        // Defaults: LTE and WCDMA cells split, everything else decimal.
        val ids = IdFormats()
        assertEquals("120335 / 1", ids.cell(Rat.LTE, 30805761))
        assertEquals("eNB / Cell", ids.cellLabel(Rat.LTE))
        assertEquals("461 / 1234", ids.cell(Rat.WCDMA, 30213330))
        assertEquals("RNC / Cell", ids.cellLabel(Rat.WCDMA))
        assertEquals("21573", ids.cell(Rat.GSM, 21573))
        assertEquals("CID", ids.cellLabel(Rat.GSM))
        assertEquals("41003", ids.area(Rat.NR, 41003))
        assertEquals("LAC", ids.areaLabel(Rat.WCDMA))
    }

    @Test
    fun eachTechnologyByItsOwnFormat() {
        val ids = IdFormats(tac = NumberFormat.HEX, lteCell = CellIdFormat.DECIMAL, wcdmaCell = CellIdFormat.HEX, gsmLac = NumberFormat.HEX, gsmCell = NumberFormat.HEX)
        assertEquals("A02B", ids.area(Rat.LTE, 41003))
        assertEquals("A02B", ids.area(Rat.NR, 41003))
        assertEquals("3012", ids.area(Rat.WCDMA, 3012))
        assertEquals("BC4", ids.area(Rat.GSM, 3012))
        assertEquals("30805761", ids.cell(Rat.LTE, 30805761))
        assertEquals("Cell ID", ids.cellLabel(Rat.LTE))
        // Whole and split LTE cell IDs, both in the format's base.
        assertEquals("30805761", ids.whole(Rat.LTE, 30805761))
        assertEquals("120335 / 1", ids.lteSplit(30805761))
        assertEquals("1CD04D2", ids.cell(Rat.WCDMA, 30213330))
        assertEquals("5445", ids.cell(Rat.GSM, 21573))
    }
}
