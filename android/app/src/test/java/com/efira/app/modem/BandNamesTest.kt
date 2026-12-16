package com.efira.app.modem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** North American band names by carrier frequency (FCC band plans, ISED 3500 / 3800 MHz bands). */
class BandNamesTest {
    private fun lte(band: Int, earfcn: Int, widthMhz: Int? = null, mcc: Int = 310) = BandNames.of(Rat.LTE, band, earfcn, widthMhz?.times(1000), mcc)

    private fun nr(band: Int, arfcn: Int, mcc: Int = 310) = BandNames.of(Rat.NR, band, arfcn, null, mcc)

    @Test
    fun band66IsNamedByItsCarrierNotItsNumber() {
        // 2120 MHz, 20 MHz wide: 2110–2130, AWS-1 (a band 4 cell moved over).
        assertEquals("AWS-1", lte(66, 66536, 20))
        // 2165 MHz, 10 MHz: AWS-3.
        assertEquals("AWS-3", lte(66, 66986, 10))
        // 2155 MHz, 20 MHz: 2145–2165, spans both.
        assertEquals("AWS-1+3", lte(66, 66886, 20))
        // Without the width: the block holding the centre.
        assertEquals("AWS-3", lte(66, 66886))
        // Downlink-only above 2180 MHz: AWS-4.
        assertEquals("AWS-4", lte(66, 67236, 10))
        assertEquals("AWS-1", lte(4, 2175, 10))
    }

    @Test
    fun aFiveMegahertzBlockIsNotItsNeighbourToo() {
        // AWS-1 F block, 2150–2155, centred 2152.5: touches AWS-3 but is not in it.
        assertEquals("AWS-1", lte(66, 66861, 5))
    }

    @Test
    fun lower700ByBlock() {
        assertEquals("Lower 700 A", lte(12, 5035, 5))
        // Band 17, 10 MHz at 739: 734–744, the B block and most of C.
        assertEquals("Lower 700 B+C", lte(17, 5780, 10))
        assertEquals("Lower 700 D", lte(29, 9690, 5))
        assertEquals("Upper 700 C", lte(13, 5230, 10))
    }

    @Test
    fun band14IsFirstNetInTheUsOnly() {
        assertEquals("FirstNet", lte(14, 5330, 10))
        assertEquals("700 PS", lte(14, 5330, 10, mcc = 302))
    }

    @Test
    fun otherNamedBands() {
        assertEquals("PCS", lte(2, 900, 10))
        assertEquals("PCS", lte(25, 8665, 5))
        assertEquals("800 SMR", lte(26, 8765, 5))
        assertEquals("WCS", lte(30, 9820, 10))
        assertEquals("CBRS", lte(48, 55990, 20))
        assertEquals("LAA", lte(46, 50665, 20))
    }

    @Test
    fun bandsPeopleCallByMhzKeepTheirs() {
        assertNull(lte(5, 2525, 10))
        assertNull(lte(26, 8915, 10))
        assertNull(lte(71, 68761, 5))
        assertNull(lte(41, 40620, 20))
    }

    @Test
    fun nrMidBandByCountry() {
        // 3750 MHz.
        assertEquals("C-band", nr(77, 650000))
        assertEquals("3800", nr(77, 650000, mcc = 302))
        assertNull(nr(78, 650000, mcc = 334))
        // 3500 MHz.
        assertEquals("3.45 GHz", nr(77, 633333))
        assertEquals("3500", nr(78, 633333, mcc = 302))
        // 3625 MHz.
        assertEquals("CBRS", nr(48, 641667))
        // NR on band 66, its SSB at 2165 MHz.
        assertEquals("AWS-3", nr(66, 433000))
        // Band 46 in NR is NR-U, not LAA.
        assertNull(nr(46, 766667))
    }

    @Test
    fun millimetreWaves() {
        assertEquals("39 GHz", nr(260, 2262499))
        assertEquals("28 GHz", nr(261, 2077916))
    }

    @Test
    fun outsideNorthAmericaNoNames() {
        assertNull(lte(66, 66536, 20, mcc = 262))
        assertNull(lte(2, 900, 10, mcc = 722))
        assertNull(nr(77, 650000, mcc = 440))
        // Mexico has AWS and PCS too.
        assertEquals("AWS-1", lte(66, 66536, 20, mcc = 334))
    }

    @Test
    fun aChannelOutsideItsBandHasNoName() {
        // Band 66 with a band 3 channel: outside band 66, so no name.
        assertNull(lte(66, 1500, 20))
    }
}
