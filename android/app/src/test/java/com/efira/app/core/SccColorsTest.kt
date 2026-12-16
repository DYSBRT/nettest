package com.efira.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SccColorsTest {
    @Test
    fun theOldChoicesReadAsBefore() {
        assertEquals(SccColors(), SccColors.parse("gradient"))
        assertEquals(SccColors(SccTemplate.ONE), SccColors.parse("one"))
        assertNull(SccColors.parse("rainbows"))
        assertNull(SccColors.parse("rainbows:FF0000"))
        assertNull(SccColors.parse(null))
    }

    @Test
    fun theOldPickedColoursBecomeTheSCellsOwn() {
        val ends = SccColors.parse("gradient:FF0000,0000FF,00AA33")!!
        assertEquals(SccTemplate.AURORA, ends.template)
        assertEquals(0xFF0000, ends.rgb(1, dark = true))
        assertEquals(0x0000FF, ends.rgb(7, dark = false))
        assertEquals(Oklch.between(0xFF0000, 0x0000FF, 0.5f), ends.rgb(4, dark = true))
        // The one colour, picked for the other choice, waits in it.
        assertTrue((1..7).all { ends.rgb(it, dark = true, of = SccTemplate.ONE) == 0x00AA33 })

        val first = SccColors.parse("gradient:C57EDA,,")!!
        assertEquals(0xC57EDA, first.rgb(1, dark = false))
        assertEquals(0x55E3E3, first.rgb(7, dark = true))
        assertFalse(first.changed(SccTemplate.ONE))

        val one = SccColors.parse("one:,,9C27B0")!!
        assertEquals(SccTemplate.ONE, one.template)
        assertTrue((1..9).all { one.rgb(it, dark = true) == 0x9C27B0 })
        assertFalse(one.changed(SccTemplate.AURORA))
    }

    @Test
    fun aColourIsOneSCellsAlone() {
        for (template in SccTemplate.entries) {
            val before = SccColors(template)
            val after = before.with(3, 0x9C27B0)
            for (dark in listOf(true, false)) for (slot in 1..7) {
                assertEquals(if (slot == 3) 0x9C27B0 else before.rgb(slot, dark), after.rgb(slot, dark))
            }
            assertEquals(before, after.without(3))
            assertEquals(before, after.reset())
        }
    }

    @Test
    fun anEighthSCellTakesTheSevenths() {
        val colors = SccColors().with(7, 0x123456)
        assertEquals(0x123456, colors.rgb(8, dark = true))
        assertEquals(0x123456, colors.rgb(31, dark = false))
        assertEquals(SccColors().rgb(7, dark = true), SccColors().rgb(12, dark = true))
    }

    @Test
    fun everyTemplateKeepsItsOwnChanges() {
        val aurora = SccColors().with(1, 0xFF0000)
        val both = aurora.copy(template = SccTemplate.SUNSET).with(2, 0x00FF00)
        assertEquals(SccTemplate.SUNSET.rgb(1, true), both.rgb(1, dark = true))
        val back = both.copy(template = SccTemplate.AURORA)
        assertEquals(aurora.edits, back.edits)
        assertEquals(mapOf(2 to 0x00FF00), back.reset().own[SccTemplate.SUNSET])
        assertFalse(back.reset().changed())
    }

    @Test
    fun allAndBlended() {
        val all = SccColors().all(0xABCDEF)
        assertTrue((1..7).all { all.rgb(it, dark = false) == 0xABCDEF })
        val blended = SccColors(SccTemplate.RAINBOW).with(1, 0xFF0000).with(7, 0x0000FF).blended(dark = true)
        assertEquals(0xFF0000, blended.rgb(1, dark = true))
        assertEquals(0x0000FF, blended.rgb(7, dark = true))
        assertEquals(Oklch.between(0xFF0000, 0x0000FF, 1 / 3f), blended.rgb(3, dark = false))
        // The ends not touched stay the template's: the blend takes the steps between them only.
        assertNull(SccColors().with(1, 0xFF0000).blended(dark = true).own(7))
    }

    @Test
    fun pickedColoursGoBackAndForth() {
        assertEquals("aurora", SccColors().key)
        val picked = SccColors(SccTemplate.SUNSET).with(3, 0x00AA33).with(1, 0xC57EDA).copy(template = SccTemplate.ONE).all(0xFF000001.toInt()).copy(template = SccTemplate.ICE)
        assertEquals("ice;sunset=1:C57EDA,3:00AA33;one=" + (1..7).joinToString(",") { "$it:000001" }, picked.key)
        assertEquals(picked, SccColors.parse(picked.key))
        for (template in SccTemplate.entries) assertEquals(SccColors(template), SccColors.parse(template.key))
    }

    @Test
    fun aSpoiledValueKeepsWhatReads() {
        assertEquals(SccColors(SccTemplate.OCEAN).with(2, 0x00FF00), SccColors.parse("ocean;ocean=9:FF0000,2:00FF00,x,3:GG0000;nothing=1:FFFFFF;ice="))
    }

    @Test
    fun theTemplatesReadOnTheirPages() {
        for (template in SccTemplate.entries) for (dark in listOf(true, false)) {
            val steps = (1..SCC_STEPS).map { template.rgb(it, dark) }
            for (step in steps) assertTrue("${template.key} $dark %06X".format(step), contrast(step, if (dark) 0x070B0E else 0xFFFFFF) >= if (dark) 5.0 else 3.9)
            if (template != SccTemplate.ONE) assertEquals(SCC_STEPS, steps.toSet().size)
        }
    }

    @Test
    fun oklchGoesThereAndBack() {
        for (rgb in listOf(0xC57EDA, 0x158B8C, 0xFF0000, 0x0000FF, 0x808080, 0x000000, 0xFFFFFF)) {
            for ((shift, name) in listOf(16 to "r", 8 to "g", 0 to "b")) {
                for (t in listOf(0f, 1f)) {
                    val back = Oklch.between(if (t == 0f) rgb else 0x336699, if (t == 1f) rgb else 0x336699, t)
                    assertTrue("%06X %s %06X".format(rgb, name, back), abs((rgb shr shift and 0xFF) - (back shr shift and 0xFF)) <= 1)
                }
            }
        }
        assertNotEquals(Oklch.rgb(0.7f, 0.2f, 20f), Oklch.rgb(0.7f, 0.2f, 200f))
    }

    private fun contrast(a: Int, b: Int): Double {
        fun luminance(rgb: Int): Double {
            fun channel(shift: Int): Double {
                val x = (rgb shr shift and 0xFF) / 255.0
                return if (x <= 0.04045) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }
        val (low, high) = listOf(luminance(a), luminance(b)).sorted()
        return (high + 0.05) / (low + 0.05)
    }
}
