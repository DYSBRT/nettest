package com.efira.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [Oklch.shades]: light to dark, the colour itself on its own step, hue preserved. */
class OklchShadesTest {
    private fun channels(rgb: Int) = Triple(rgb shr 16 and 0xFF, rgb shr 8 and 0xFF, rgb and 0xFF)

    /** Relative luminance, enough to tell lighter from darker. */
    private fun luminance(rgb: Int): Double {
        val (r, g, b) = channels(rgb)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    @Test
    fun theColourItselfIsOnItsStepAndTheRestGoLightToDark() {
        // An orange from the legend: lighter steps before it, darker after.
        val orange = 0xE08538
        val shades = Oklch.shades(orange)
        assertEquals(Oklch.SHADES, shades.size)
        assertTrue(orange in shades)
        for (i in 1 until shades.size) assertTrue("step $i", luminance(shades[i]) < luminance(shades[i - 1]))
    }

    @Test
    fun theHueStaysNotTurningToMud() {
        // Mixing with black turns orange brown-grey; the darkest step must keep orange's order R > G > B.
        val darkest = channels(Oklch.shades(0xE08538).last())
        assertTrue(darkest.first > darkest.second && darkest.second > darkest.third)
        // The lightest is still a tint, not white.
        val lightest = channels(Oklch.shades(0xE08538).first())
        assertTrue(lightest.first > lightest.third + 10)
    }

    @Test
    fun aGreysShadesAreGreysAndWhiteIsTheLightest() {
        val shades = Oklch.shades(0xFFFFFF)
        assertEquals(0xFFFFFF, shades.first())
        for (shade in shades) {
            val (r, g, b) = channels(shade)
            assertTrue(kotlin.math.abs(r - g) <= 1 && kotlin.math.abs(g - b) <= 1)
        }
        assertEquals(0x000000, Oklch.shades(0x000000).last())
    }
}
