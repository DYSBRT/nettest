package com.efira.app.modem.sec

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The LTE and NR transmit power NV of a Pixel 9 (g5400c-260908). */
class ShannonTxPowerTest {
    private val lte = ShannonTxPower.LTE
    private val nr = ShannonTxPower.NR

    private val lteSupers = listOf(1, 25, 3, 66, 26, 7, 8, 12, 13, 14, 12, 26, 26, 20, 21, 256, 25, 26, 28, 29, 30, 75, 41, 39, 40, 41, 77, 46, 77, 66, 71, 0, 0, 0, 0)
    private val lteDual = listOf(1, 2, 3, 4, 20, 25, 38, 40, 41, 66) + List(20) { 0 }
    private val lteTx0 = listOf(
        1000, 1000, 1000, 1000, 1300, 1100, 1300, 1300, 1300, 1300, 1300, 1300, 1300, 1300, 0, 1200, 1000, 1300, 1300, 0, 700, 0,
        1100, 1200, 1100, 1100, 1000, 0, 1000, 1000, 1300, 0, 1200, 1200, 0,
    )
    private val lteTx1 = listOf(1000, 1000, 1000, 1000, 1300, 1000, 1100, 1100, 1100, 1000) + List(25) { 0 }

    private val nrSupers = listOf(
        1, 25, 3, 26, 7, 8, 12, 13, 14, 12, 26, 26, 20, 21, 256, 25, 26, 28, 29, 30, 75, 41, 39, 40, 41, 46, 77, 66, 70, 71, 75, 75, 77, 77, 79, 255, 256,
    ) + List(8) { 0 }
    private val nrDual = listOf(1, 2, 3, 20, 25, 38, 40, 41, 48, 66, 77, 78, 79) + List(17) { 0 }
    private val nrTx0 = listOf(
        1000, 1000, 1000, 1300, 1100, 1300, 1300, 1300, 1300, 1300, 1300, 1300, 1300, 0, 0, 1000, 1300, 1300, 0, 700, 0, 1100, 1200,
        1100, 1100, 0, 1000, 1000, 700, 1300, 0, 0, 1000, 1000, 500, 1200, 1200,
    ) + List(8) { 0 }
    private val nrTx1 = listOf(1000, 1000, 1000, 1300, 1000, 1100, 1100, 1100, 1000, 1000, 1000, 1000) + List(33) { 0 }

    private fun nv(name: String, numbers: List<Int>, width: Int) = name to NvValue(name, numbers.map { ShannonNv.bytesOf(it.toLong(), width) })

    private fun values(
        tables: TxPowerTables = lte, tx0: List<Int> = lteTx0, tx1: List<Int> = lteTx1, supers: List<Int> = lteSupers, dual: List<Int> = lteDual,
    ): Map<String, NvValue?> = mapOf(nv(tables.tx0, tx0, 2), nv(tables.tx1, tx1, 2), nv(tables.slotBands, supers, 4), nv(tables.dualTx, dual, 1))

    private fun nrValues() = values(nr, nrTx0, nrTx1, nrSupers, nrDual)

    @Test
    fun slotsReadAsTheBandsTheyCalibrate() {
        assertEquals(
            listOf(1, 2, 3, 4, 5, 7, 8, 12, 13, 14, 17, 18, 19, 20, 21, 256, 25, 26, 28, 29, 30, 32, 38, 39, 40, 41, 42, 46, 48, 66, 71, 0, 0, 0, 0),
            ShannonTxPower.slotBands(lteSupers),
        )
        // NR's table keeps LTE's ranges (17, 19, 21, 32 are no NR bands), then n70…n79 and two satellite slots.
        assertEquals(
            listOf(1, 2, 3, 5, 7, 8, 12, 13, 14, 17, 18, 19, 20, 21, 256, 25, 26, 28, 29, 30, 32, 38, 39, 40, 41, 46, 48, 66, 70, 71, 75, 76, 77, 78, 79, 255, 256) +
                List(8) { 0 },
            ShannonTxPower.slotBands(nrSupers),
        )
        // No order fits: a band calibrated lower than the slot before it.
        assertNull(ShannonTxPower.slotBands(listOf(3, 1)))
    }

    @Test
    fun lteBandsThatTransmitWithTheirSecondTransmitter() {
        val bands = lte.bands(values())!!
        // Downlink-only (B21 here, B29, B32, B46), unused slots and the satellite slot are left out.
        assertEquals(
            listOf(1, 2, 3, 4, 5, 7, 8, 12, 13, 14, 17, 18, 19, 20, 25, 26, 28, 30, 38, 39, 40, 41, 42, 48, 66, 71),
            bands.map { it.band },
        )
        fun of(band: Int) = bands.single { it.band == band }
        // Slots differ by phone: B28 is slot 18 here, slot 17 is B26; TX1 slot 5 is B25.
        assertEquals(2, of(3).tx0)
        assertEquals(2, of(3).tx1)
        assertEquals(18, of(28).tx0)
        assertEquals(17, of(26).tx0)
        assertEquals(5, of(25).tx1)
        assertNull(of(7).tx1)
        assertNull(of(8).tx1)
        assertEquals(4, of(20).tx1)
        // The stock value of a band's second transmitter is its first one's.
        for (band in bands) band.tx1?.let { assertEquals(lteTx0[band.tx0], lteTx1[it]) }
    }

    @Test
    fun nrBandsOnlyNrOnes() {
        val bands = nr.bands(nrValues())!!
        assertEquals(
            listOf(1, 2, 3, 5, 7, 8, 12, 13, 14, 18, 20, 25, 26, 28, 30, 38, 39, 40, 41, 48, 66, 70, 71, 77, 78, 79),
            bands.map { it.band },
        )
        fun of(band: Int) = bands.single { it.band == band }
        assertEquals(33, of(78).tx0)
        assertEquals(11, of(78).tx1)
        assertEquals(32, of(77).tx0)
        assertEquals(17, of(28).tx0)
        assertNull(of(28).tx1)
        // n79's second transmitter is listed but holds 0: skipped.
        assertNull(of(79).tx1)
        for (band in bands) band.tx1?.let { assertEquals(nrTx0[band.tx0], nrTx1[it]) }
        assertEquals(listOf(nr.tx0 to 33, nr.tx1 to 11), nr.raise(of(78)).map { it.name to it.index })
    }

    @Test
    fun raiseAndPutBack() {
        val b3 = lte.bands(values())!!.single { it.band == 3 }
        val raise = lte.raise(b3)
        assertEquals(listOf(lte.tx0 to 2, lte.tx1 to 2), raise.map { it.name to it.index })
        // 6000 as the NV holds it: "70,17".
        raise.forEach { assertEquals("70,17", ShannonNv.hex(it.value)) }
        assertFalse(lte.raised(values(), b3))
        val written = values(tx0 = lteTx0.toMutableList().also { it[2] = 6000 }, tx1 = lteTx1.toMutableList().also { it[2] = 6000 })
        assertTrue(lte.raised(written, b3))
        // Only one of its two elements set: not raised.
        assertFalse(lte.raised(values(tx0 = lteTx0.toMutableList().also { it[2] = 6000 }), b3))
        // Restored from the journal; an element without an original stays.
        val stock = ShannonNv.bytesOf(1000, 2)
        val back = lte.restore(b3) { name, index -> if (name == lte.tx0 && index == 2) stock else null }
        assertEquals(1, back.size)
        assertArrayEquals(stock, back.single().value)
    }

    @Test
    fun nothingWhenTheTableDoesNotReadAsExpected() {
        assertNull(lte.bands(values() - lte.slotBands))
        // The second transmitter names a band no slot has.
        assertNull(lte.bands(values(dual = listOf(1, 2, 3, 4, 20, 25, 38, 40, 41, 67) + List(20) { 0 })))
        // TX0 of another length than the slot table.
        assertNull(lte.bands(values(tx0 = lteTx0.dropLast(1))))
        // The other radio's NV don't count for this one.
        assertNull(nr.bands(values()))
    }
}
