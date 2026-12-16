package com.efira.app.ui.modem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupStashTest {
    @Test
    fun letGoOfNearItsPlaceItGoesBack() {
        assertEquals(0, sideAfter(0f, 0f, 0))
        assertEquals(0, sideAfter(0.4f, 0f, 0))
        assertEquals(0, sideAfter(-0.4f, 0f, 0))
    }

    @Test
    fun pastHalfOrThrownItGoesOverTheEdge() {
        assertEquals(1, sideAfter(0.5f, 0f, 0))
        assertEquals(-1, sideAfter(-0.5f, 0f, 0))
        assertEquals(1, sideAfter(0.2f, 2f, 0))
        assertEquals(-1, sideAfter(-0.2f, -2f, 0))
        // Dragged far, but thrown back.
        assertEquals(0, sideAfter(0.6f, -2f, 0))
    }

    @Test
    fun aThrowNeverCrossesItsPlace() {
        assertEquals(0, sideAfter(0.3f, -9f, 0))
        assertEquals(0, sideAfter(0.8f, -20f, 1))
        assertEquals(0, sideAfter(-0.8f, 20f, -1))
    }

    @Test
    fun outOfTheTabAShortPullIsEnough() {
        assertEquals(1, sideAfter(0.97f, 0f, 1))
        assertEquals(0, sideAfter(0.8f, 0f, 1))
        assertEquals(0, sideAfter(0.95f, -1f, 1))
        assertEquals(-1, sideAfter(-0.97f, 0f, -1))
        assertEquals(0, sideAfter(-0.8f, 0f, -1))
    }

    @Test
    fun theTabStaysOnThePage() {
        assertEquals(500f, tabMiddle(500f, emptyList(), 200f, 900f), 0f)
        assertEquals(200f, tabMiddle(20f, emptyList(), 200f, 900f), 0f)
        assertEquals(900f, tabMiddle(1500f, emptyList(), 200f, 900f), 0f)
        // A screen too short for both limits.
        assertEquals(200f, tabMiddle(150f, emptyList(), 200f, 120f), 0f)
    }

    @Test
    fun twoTabsStandApart() {
        assertEquals(400f, tabMiddle(480f, listOf(500f to 100f), 200f, 900f), 0f)
        assertEquals(600f, tabMiddle(520f, listOf(500f to 100f), 200f, 900f), 0f)
        // No room below the other tab: goes above it.
        assertEquals(780f, tabMiddle(900f, listOf(880f to 100f), 200f, 900f), 0f)
        assertEquals(300f, tabMiddle(300f, listOf(500f to 100f), 200f, 900f), 0f)
    }

    @Test
    fun theContentGoesIntoTheGlassOverTheEdge() {
        assertEquals(0f, veil(0f), 0f)
        assertEquals(0f, veil(0.18f), 0f)
        assertEquals(0.5f, veil(0.53f), 0.001f)
        assertEquals(1f, veil(0.9f), 0f)
        // Blur starts before the fade.
        assertEquals(0f, haze(0.1f), 0f)
        assertTrue(haze(0.15f) > 0f)
        assertEquals(1f, haze(1f), 0f)
    }

    @Test
    fun pastItsEndAHardThrowIsSlowedDown() {
        assertEquals(4f, pastEnd(4f, 6f, 13f), 0f)
        assertEquals(6f, pastEnd(6f, 6f, 13f), 0f)
        // Continuous where the slowdown starts, and never past the maximum.
        assertEquals(1f, pastEnd(6.01f, 6f, 13f) / 6.01f, 0.001f)
        assertTrue(pastEnd(20f, 6f, 13f) in 11f..13f)
        assertTrue(pastEnd(500f, 6f, 13f) <= 13f)
    }
}
