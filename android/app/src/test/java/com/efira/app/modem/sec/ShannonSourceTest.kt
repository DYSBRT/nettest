package com.efira.app.modem.sec

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which SIM slots a Shannon reading shows. */
class ShannonSourceTest {
    @Test
    fun aSlotThePhoneDoesNotListIsNotShownThoughItsRadioSendsCells() {
        // Pixel 9 with the physical SIM removed and the eSIM in slot 2: radio 1 still camps on Vodafone.de.
        assertEquals(listOf(1), ShannonSource.shownSlots(listed = listOf(1), reporting = listOf(0, 1)))
        // A disabled SIM drops out of the list the same way.
        assertEquals(listOf(0), ShannonSource.shownSlots(listed = listOf(0), reporting = listOf(0, 1)))
    }

    @Test
    fun aListedSimIsShownWithoutCellsOfItsOwn() {
        assertEquals(listOf(0, 1), ShannonSource.shownSlots(listed = listOf(1, 0), reporting = listOf(1)))
    }

    @Test
    fun withoutTheListTheModemsRadiosSay() {
        assertEquals(listOf(0, 1), ShannonSource.shownSlots(listed = emptyList(), reporting = listOf(0, 1)))
        assertEquals(listOf(1), ShannonSource.shownSlots(listed = emptyList(), reporting = listOf(1)))
        assertEquals(emptyList<Int>(), ShannonSource.shownSlots(listed = emptyList(), reporting = emptyList()))
    }
}
