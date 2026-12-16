package com.efira.app.modem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Parses Android's allow-2G setting from a `service call phone` answer (Snapdragon 750G, Android 12). */
class AllowTwoGTest {
    @Test
    fun theSwitchOutOfTheAnswer() {
        // Allowed: mask of every type except iDEN, GSM included (a real answer).
        assertEquals(false, AllowTwoG.offIn("Result: Parcel(00000000 0005fbff 00000000  '............')"))
        // Disallowed: the same without GSM, GPRS, EDGE, CDMA and 1xRTT (Android's 2G class).
        assertEquals(true, AllowTwoG.offIn("Result: Parcel(00000000 00057bb4 00000000  '....{..`....')"))
        // An empty mask counts as allowed; an exception or a missing parcel gives null.
        assertEquals(false, AllowTwoG.offIn("Result: Parcel(00000000 00000000 00000000  '............')"))
        assertNull(AllowTwoG.offIn("Result: Parcel(fffffffc 00000000  '........')"))
        assertNull(AllowTwoG.offIn("service: not found"))
        assertNull(AllowTwoG.offIn(""))
    }
}
