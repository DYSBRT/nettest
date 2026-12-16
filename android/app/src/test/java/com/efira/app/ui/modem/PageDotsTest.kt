package com.efira.app.ui.modem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageDotsTest {
    private fun scrub(page: Int, at: Float = page.toFloat()) = DotScrub().apply { begin(page, at) }

    @Test
    fun theLightStandsByThePagerUntilAFingerTakesIt() {
        val scrub = DotScrub()
        assertFalse(scrub.held)
        assertEquals(2.3f, scrub.at(2.3f), 0f)
        scrub.begin(2, 2.3f)
        assertTrue(scrub.held)
        scrub.move(0.4f, 10)
        assertEquals(2.7f, scrub.at(2f), 0.001f)
    }

    @Test
    fun aPageChangesPastTheHalfWayAndOnceOnly() {
        val scrub = scrub(3)
        assertNull(scrub.move(0.5f, 10))
        assertEquals(4, scrub.move(0.1f, 10))
        assertNull(scrub.move(0.1f, 10))
    }

    @Test
    fun onTheBorderItDoesNotFlicker() {
        val scrub = scrub(3)
        assertEquals(4, scrub.move(0.57f, 10))
        assertNull(scrub.move(-0.1f, 10))
        assertNull(scrub.move(0.1f, 10))
        assertEquals(3, scrub.move(-0.2f, 10))
    }

    @Test
    fun aQuickFingerSkipsPages() {
        assertEquals(8, scrub(1).move(6.8f, 10))
    }

    @Test
    fun atTheEndsItWaitsAndSetsOffBackAtOnce() {
        val scrub = scrub(8)
        assertEquals(9, scrub.move(5f, 10))
        assertNull(scrub.move(5f, 10))
        assertEquals(9f, scrub.at(0f), 0f)
        assertEquals(8, scrub.move(-0.7f, 10))
        assertEquals(0, scrub.move(-20f, 10))
        assertEquals(0f, scrub.at(0f), 0f)
    }
}
