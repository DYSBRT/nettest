package com.efira.app.speedtest

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedOptionsTest {
    @Test
    fun scalesPerUnit() {
        assertEquals(listOf(0, 100, 500, 1000, 2000, 5000), SpeedOptions.scales(SpeedUnit.MBIT))
        assertEquals(listOf(0, 10, 50, 100, 250, 500), SpeedOptions.scales(SpeedUnit.MBYTE))
    }

    @Test
    fun unitSwitchKeepsThePlaceAmongTheChoices() {
        val mbit = SpeedOptions(unit = SpeedUnit.MBIT, scale = 1000)
        val mbyte = mbit.withUnit(SpeedUnit.MBYTE)
        assertEquals(SpeedUnit.MBYTE, mbyte.unit)
        assertEquals(100, mbyte.scale)
        assertEquals(mbit, mbyte.withUnit(SpeedUnit.MBIT))
        assertEquals(500, SpeedOptions(unit = SpeedUnit.MBIT, scale = 5000).withUnit(SpeedUnit.MBYTE).scale)
        assertEquals(0, SpeedOptions(unit = SpeedUnit.MBYTE, scale = 0).withUnit(SpeedUnit.MBIT).scale)
        assertEquals(mbit, mbit.withUnit(SpeedUnit.MBIT))
    }

    @Test
    fun storedScaleIsOneOfTheUnits() {
        // A stored MB/s scale of 1000–5000 becomes the largest, 500.
        assertEquals(500, SpeedOptions.scale(5000, SpeedUnit.MBYTE))
        assertEquals(500, SpeedOptions.scale(1000, SpeedUnit.MBYTE))
        assertEquals(100, SpeedOptions.scale(100, SpeedUnit.MBYTE))
        assertEquals(5000, SpeedOptions.scale(5000, SpeedUnit.MBIT))
        assertEquals(0, SpeedOptions.scale(0, SpeedUnit.MBIT))
        assertEquals(0, SpeedOptions.scale(7, SpeedUnit.MBYTE))
    }
}
