package com.efira.app.ui.modem

import org.junit.Assert.assertEquals
import org.junit.Test

/** Tops of auto-scaled charts. */
class ChartScaleTest {
    /** Throughput: half-steps of the reading's order of magnitude, so 2001 Mbit/s gives 2500, not 5000. */
    @Test
    fun topsGoByHalfAnOrderOfMagnitude() {
        val cases = mapOf(
            0.0 to 1.0, 0.3 to 1.0, 1.0 to 1.0, 1.2 to 1.5, 9.6 to 10.0, 10.0 to 10.0, 10.5 to 15.0,
            158.0 to 200.0, 201.0 to 250.0, 999.0 to 1000.0, 1001.0 to 1500.0,
            2000.0 to 2000.0, 2001.0 to 2500.0, 2600.0 to 3000.0, 3400.0 to 3500.0, 9800.0 to 10000.0,
        )
        for ((peak, top) in cases) assertEquals("peak $peak", top, nice(peak), 1e-9)
    }

    /** SINR and transmit power: 25 until a reading reaches it, then the next multiple of 5 above it, at most 40. */
    @Test
    fun graphTopStretchesOverHighReadings() {
        assertEquals(25.0, graphTop(null), 1e-9)
        val cases = mapOf(
            -40.0 to 25.0, 23.0 to 25.0, 24.9 to 25.0, 25.0 to 30.0, 26.0 to 30.0, 29.5 to 30.0, 30.0 to 35.0, 33.0 to 35.0,
            255.0 to 40.0,
        )
        for ((highest, top) in cases) assertEquals("highest $highest", top, graphTop(highest), 1e-9)
    }
}
