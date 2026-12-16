package com.efira.app.ui.modem

import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeptListTest {
    private fun message(number: Long) = L3Message(number, number * 1_000, 1, L3Layer.NR_RRC, false, "DL-DCCH", "RRC Reconfiguration", null, null, null, ByteArray(0))

    @Test
    fun theListStaysUntilThePageGoesPastItOrBackBeforeTheMessage() {
        // Ten messages; a jump to the fourth's time.
        val all = List(10) { message(it.toLong()) }
        val kept = KeptList(all, 3)
        // The same list, or a new list for that moment ending at the message: kept.
        assertTrue(kept.holds(all))
        assertTrue(kept.holds(all.subList(0, 4)))
        // Played on, still within the list: kept.
        assertTrue(kept.holds(all.subList(0, 8)))
        // Before the message or past the list's end: the moment's own list.
        assertFalse(kept.holds(all.subList(0, 3)))
        assertFalse(kept.holds(all + message(10)))
        // A different list (other SIM, opened log): not kept.
        assertFalse(kept.holds(List(5) { message(it.toLong()) }))
        assertFalse(kept.holds(emptyList()))
    }

    @Test
    fun aLaterItemKeptFromAnEarlierMomentWaitsForItsOwnMoment() {
        // The page is at the fourth of ten with the list kept; then a jump to the eighth.
        val all = List(10) { message(it.toLong()) }
        val moment = all.subList(0, 4)
        val kept = KeptList(all, 7, moment)
        // Until the eighth's moment arrives, the page still has the fourth's list: kept.
        assertTrue(kept.holds(moment))
        // At the eighth's moment and after: kept.
        assertTrue(kept.holds(all.subList(0, 8)))
        assertTrue(kept.holds(all.subList(0, 10)))
        // Back before the eighth, to a moment other than the one left: the moment's own list.
        assertFalse(kept.holds(all.subList(0, 5)))
        assertFalse(kept.holds(all.subList(0, 4)))
    }
}
