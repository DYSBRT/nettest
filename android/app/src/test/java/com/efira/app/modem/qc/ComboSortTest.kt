package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComboSortTest {
    private fun lte(band: Int, cls: Char, layers: List<Int>, ul: Char? = null) =
        ComboBand(band = band, nr = false, dlClass = cls, dlLayers = layers, ulClass = ul, ulLayers = if (ul != null) List(if (ul == 'C') 2 else 1) { 1 } else emptyList())

    // The list in modem order: its indices are 0…4.
    private val list = listOf(
        CaCombo(listOf(lte(1, 'A', listOf(4), ul = 'A'))), // 1 carrier, 4 layers, 398M; UL 98M
        CaCombo(listOf(lte(1, 'A', listOf(2)), lte(3, 'A', listOf(2), ul = 'A'))), // 2 carriers, 4 layers, 423M; UL 98M
        CaCombo(listOf(lte(3, 'C', listOf(4, 4), ul = 'C'))), // 2 carriers, 8 layers, 795M; UL 2 carriers
        CaCombo(listOf(lte(20, 'A', listOf(2)))), // 1 carrier, 2 layers, 212M; no UL
        CaCombo(listOf(lte(1, 'A', listOf(4)), lte(3, 'A', listOf(4), ul = 'A'))), // 2 carriers, 8 layers, 795M; UL 98M
    ).withIndex().toList()

    private fun ComboSort.order(descending: Boolean) = sort(list, descending).map { it.index }

    @Test
    fun theNumberKeepsTheListsOrderOrTurnsItRound() {
        assertEquals(listOf(0, 1, 2, 3, 4), ComboSort.NUMBER.order(false))
        assertEquals(listOf(4, 3, 2, 1, 0), ComboSort.NUMBER.order(true))
    }

    @Test
    fun aColumnTappedFirstSortsBiggestFirstButTheNumber() {
        assertFalse(ComboSort.NUMBER.firstDescending)
        assertTrue(ComboSort.PEAK.firstDescending)
        assertTrue(ComboSort.DOWN.firstDescending)
        assertTrue(ComboSort.LAYERS.firstDescending)
        assertTrue(ComboSort.UP.firstDescending)
    }

    @Test
    fun thePeakSortsByTheRateDownAndEqualOnesKeepTheListsOrder() {
        assertEquals(listOf(2, 4, 1, 0, 3), ComboSort.PEAK.order(true))
        assertEquals(listOf(3, 0, 1, 2, 4), ComboSort.PEAK.order(false))
    }

    @Test
    fun theDownlinkSortsByCarriersThenTheirMegahertzOfLayers() {
        // Two carriers each: 160 MHz of layers (2 and 4) before 80; one carrier: 4 layers before 2.
        assertEquals(listOf(2, 4, 1, 0, 3), ComboSort.DOWN.order(true))
    }

    @Test
    fun theLayersSortByLayersThenTheRate() {
        // 4 layers each: 1A² 3A² (423M) before 1A⁴ (398M).
        assertEquals(listOf(2, 4, 1, 0, 3), ComboSort.LAYERS.order(true))
        assertEquals(listOf(3, 0, 1, 2, 4), ComboSort.LAYERS.order(false))
    }

    @Test
    fun theUplinkSortsByItsRateAndNoneComesLast() {
        assertEquals(listOf(2, 0, 1, 4, 3), ComboSort.UP.order(true))
        assertEquals(3, ComboSort.UP.order(false).first())
    }
}
