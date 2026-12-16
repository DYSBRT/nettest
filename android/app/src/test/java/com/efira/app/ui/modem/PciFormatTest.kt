package com.efira.app.ui.modem

import com.efira.app.core.PciFormat
import com.efira.app.modem.Rat
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "LTE PCI" formats ("494 / 2", "081 / 0"). */
class PciFormatTest {
    @Test
    fun writesEachFormat() {
        assertEquals("494", PciFormat.DECIMAL.write(494))
        assertEquals("1EE", PciFormat.HEX.write(494))
        assertEquals("164 / 2", PciFormat.GROUP_PHYID.write(494))
        assertEquals("494 / 2", PciFormat.PCI_PHYID.write(494))
        assertEquals("081 / 0", PciFormat.PCI_PHYID.write(81))
        assertEquals("007 / 1", PciFormat.PCI_PHYID.write(7))
        assertEquals("1007 / 2", PciFormat.PCI_PHYID.write(1007))
        assertEquals("0 / 0", PciFormat.GROUP_PHYID.write(0))
    }

    @Test
    fun onlyLteAndNrPcisAreFormatted() {
        assertEquals("420 / 0", PciFormat.PCI_PHYID.id(Rat.LTE, 420))
        assertEquals("424 / 1", PciFormat.PCI_PHYID.id(Rat.NR, 424))
        assertEquals("37", PciFormat.PCI_PHYID.id(Rat.WCDMA, 37))
        assertEquals("77", PciFormat.PCI_PHYID.id(Rat.GSM, 63))
    }
}
