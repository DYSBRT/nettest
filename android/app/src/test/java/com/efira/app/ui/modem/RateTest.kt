package com.efira.app.ui.modem

import org.junit.Assert.assertEquals
import org.junit.Test

class RateTest {
    @Test
    fun aRateHasTwoDecimalsWhateverItsSize() {
        assertEquals("0.00", rate(0.0))
        assertEquals("0.28", rate(0.283))
        assertEquals("10.00", rate(9.999))
        assertEquals("149.10", rate(149.1))
        assertEquals("1200.00", rate(1200.0))
    }
}
