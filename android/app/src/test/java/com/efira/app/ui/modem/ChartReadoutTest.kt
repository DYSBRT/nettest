package com.efira.app.ui.modem

import com.efira.app.modem.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chart text: legend values, the time grid, and the reading under a held finger. */
class ChartReadoutTest {
    @Test
    fun valuesKeepTheirDigitsAndATrueMinus() {
        assertEquals("−101", chartValue(-101.4, 0))
        assertEquals("−102", chartValue(-101.5, 0))
        assertEquals("4.5", chartValue(4.46, 1))
        assertEquals("−12.0", chartValue(-12.0, 1))
        assertEquals("149.10", chartValue(149.1, 2))
        // No minus sign before zero.
        assertEquals("0", chartValue(-0.4, 0))
        assertEquals("0.0", chartValue(-0.04, 1))
        assertEquals("0.00", chartValue(-0.001, 2))
    }

    /** Every span a pinch settles on, and any in between, gets two to five grid steps. */
    @Test
    fun theTimeGridKeepsFewRoundSteps() {
        assertEquals(5_000L, timeStep(10_000))
        assertEquals(30_000L, timeStep(120_000))
        assertEquals(60_000L, timeStep(300_000))
        assertEquals(120_000L, timeStep(600_000))
        for (span in ChartSpan.SPANS + (10_000L..600_000L step 3_700L)) {
            val parts = span.toDouble() / timeStep(span)
            assertTrue("span $span: $parts parts", parts <= 5.0 && parts >= 2.0)
        }
    }

    @Test
    fun theHeldFingerTakesTheNearestReadingInSight() {
        val shown = listOf(0L, 1_000L, 2_000L, 3_000L).map(::sample)
        assertEquals(2_000L, readingAt(shown, 500, 3_000, 1_600)?.at)
        assertEquals(1_000L, readingAt(shown, 500, 3_000, 0)?.at)
        assertEquals(3_000L, readingAt(shown, 500, 3_000, 9_000)?.at)
        assertNull(readingAt(shown, 4_000, 5_000, 4_500))
    }

    private fun sample(at: Long) = Sample(
        at = at, cellId = 1, rsrp = -100.0, rsrq = null, sinr = 5.0, rssi = null, s1Rsrp = null, s1Sinr = null, s1Rssi = null,
        pusch = null, down = null, up = null, rbs = null, mods = null, ulMods = null, ranks = null,
    )
}
