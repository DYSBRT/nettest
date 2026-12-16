package com.efira.app.modem.sec

import com.efira.app.modem.CellRole
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.RadioSnapshot
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SdmNrIdentityTest {
    private fun reading(pci: Int, nci: Long?, rat: Rat = Rat.NR, shannon: Boolean = true) = Reading.Cells(
        RadioSnapshot(
            SourceKind.SHANNON, 0L,
            listOf(
                SimRadio(
                    2, 1, "Telekom.de", if (rat == Rat.NR) NetworkMode.NR_SA else NetworkMode.LTE,
                    listOf(RadioCell(rat = rat, role = CellRole.PRIMARY, mcc = "262", mnc = "01", tac = 31023, cellId = nci, pci = pci, arfcn = 641760, band = 78)),
                ),
            ),
        ),
        sdm = if (shannon) SdmRaw(0L, 900, emptyList()) else null,
    )

    @Test
    fun anNciWithAnotherCellIsTheOneBefores() {
        // Pixel 9 on Telekom.de SA, metric 43 as logged: PCI 395 with …742598; handover to 196, still …742598;
        // re-established on 196 after its SIB1: …736453; handover back to 395, still …736453; re-established: …742598.
        val ids = SdmNrIdentity()
        fun stale(pci: Int, nci: Long) = ids.stale(reading(pci, nci))
        assertTrue(stale(395, 21_249_742_598).isEmpty())
        assertEquals(setOf(1), stale(196, 21_249_742_598))
        assertTrue(stale(196, 21_249_736_453).isEmpty())
        assertEquals(setOf(1), stale(395, 21_249_736_453))
        assertTrue(stale(395, 21_249_742_598).isEmpty())
        // A reading without an NCI (not yet known for the measured cell) changes nothing.
        assertTrue(ids.stale(reading(196, null)).isEmpty())
        assertEquals(setOf(1), stale(196, 21_249_742_598))

        val shown = SdmNrIdentity.without(reading(196, 21_249_742_598), setOf(1)).snapshot.sims.single().primary!!
        assertNull(shown.cellId)
        assertNull(shown.tac)
        assertEquals("262", shown.mcc)
        assertEquals(196, shown.pci)
    }

    @Test
    fun onlyAShannonNrPrimaryCell() {
        val ids = SdmNrIdentity()
        // Another source's NR cell and an LTE primary cell are left alone.
        ids.stale(reading(395, 7, shannon = false))
        assertTrue(ids.stale(reading(196, 7, shannon = false)).isEmpty())
        ids.stale(reading(10, 8, rat = Rat.LTE))
        assertTrue(ids.stale(reading(11, 8, rat = Rat.LTE)).isEmpty())
        // Nothing to remove: the same reading object.
        val alone = reading(395, 9)
        assertSame(alone, SdmNrIdentity.without(alone, emptySet()))
    }
}
