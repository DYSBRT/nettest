package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComboQueryTest {
    private fun lte(band: Int, cls: Char = 'A') = ComboBand(band, false, cls, listOf(2), null, emptyList())
    private fun nr(band: Int, cls: Char = 'A') = ComboBand(band, true, cls, listOf(4), null, emptyList())

    private val caThree = CaCombo(listOf(lte(3, 'C'), lte(7), lte(20)))
    private val endc = CaCombo(listOf(lte(1), lte(3), nr(78)))
    private val twice = CaCombo(listOf(lte(3), lte(3), lte(7)))

    private fun finds(query: String, combo: CaCombo) = ComboQuery(query).matches(combo)

    @Test
    fun notation() {
        assertTrue(finds("3C-7A-20A", caThree))
        assertTrue(finds("3c 7a 20a", caThree))
        assertFalse(finds("3A-7A-20A", caThree))
        assertTrue(finds("1A + n78A", endc))
        assertTrue(finds("1-3-n78", endc))
    }

    @Test
    fun bareBandsAndPrefixes() {
        assertTrue(finds("B3 B7", caThree))
        assertTrue(finds("n78", endc))
        assertFalse(finds("78", endc))      // an LTE band 78, not NR's
        assertFalse(finds("n78", caThree))
        assertTrue(finds("3n78", endc))     // no class swallowed before the n
        assertTrue(finds("3B7", caThree))   // bands 3 and 7: B before a digit is the next band's prefix
    }

    @Test
    fun repeatedBand() {
        assertTrue(finds("3-3", twice))
        assertFalse(finds("3-3", caThree))
        // A classed term first, so the bare one doesn't claim its carrier.
        assertTrue(finds("3 3C", CaCombo(listOf(lte(3, 'C'), lte(3)))))
    }

    @Test
    fun onlyPickedBands() {
        val pick = BandPick(setOf("1", "7"), only = true)
        assertTrue(pick.matches(CaCombo(listOf(lte(1)))))
        assertTrue(pick.matches(CaCombo(listOf(lte(7, 'C')))))
        assertTrue(pick.matches(CaCombo(listOf(lte(1), lte(7), lte(7)))))
        assertFalse(pick.matches(CaCombo(listOf(lte(1), lte(3), lte(7)))))
        assertFalse(pick.matches(endc))
        assertTrue(BandPick(setOf("1", "3", "n78"), only = true).matches(endc))
    }

    @Test
    fun everyPickedBand() {
        val pick = BandPick(setOf("1", "7"), only = false)
        assertTrue(pick.matches(CaCombo(listOf(lte(1), lte(3), lte(7)))))
        assertFalse(pick.matches(CaCombo(listOf(lte(1)))))
        assertTrue(BandPick(setOf("3"), only = false).matches(caThree))
        assertTrue(BandPick(emptySet(), only = true).matches(caThree))
    }

    @Test
    fun repeatsAreOfSeparatePiecesOfABand() {
        assertEquals(setOf("3"), twice.repeats)
        assertEquals(emptySet<String>(), caThree.repeats) // 3C: two carriers side by side
        assertEquals(setOf("n78"), CaCombo(listOf(lte(3), nr(78), nr(78))).repeats)
        assertEquals(setOf("3", "n78"), CaCombo(listOf(lte(3), lte(3), nr(78), nr(78), nr(78))).repeats)
        assertEquals(emptySet<String>(), CaCombo(listOf(lte(78), nr(78))).repeats) // an LTE band 78 is another
        // A band present only for uplink isn't a second piece of it.
        assertEquals(emptySet<String>(), CaCombo(listOf(nr(78), ComboBand(78, true, 'A', emptyList(), 'A', listOf(1)))).repeats)
    }

    @Test
    fun hiddenRepeats() {
        val one = CaCombo(listOf(lte(3), lte(7), nr(78)))
        val two = CaCombo(listOf(lte(3), lte(7), nr(78), nr(78)))
        val both = CaCombo(listOf(lte(3), lte(3), nr(78), nr(78)))
        val all = listOf(one, two, both)
        assertEquals(all, all.filter(RepeatPick(emptySet(), emptySet())::matches))
        assertEquals(listOf(one), all.filter(RepeatPick(setOf("n78"), emptySet())::matches))
        assertEquals(listOf(one, two), all.filter(RepeatPick(setOf("3"), emptySet())::matches))
        // The search asks for it itself.
        val search = ComboQuery("n78A-n78A")
        assertEquals(setOf("n78"), search.repeats)
        assertEquals(listOf(two, both), all.filter { search.matches(it) && RepeatPick(setOf("n78"), search.repeats).matches(it) })
        assertEquals(emptySet<String>(), ComboQuery("78 n78 3").repeats)
    }

    @Test
    fun repeatsOffered() {
        val one = CaCombo(listOf(lte(3), lte(7), nr(78)))
        val two = CaCombo(listOf(lte(3), lte(7), nr(78), nr(78)))
        val both = CaCombo(listOf(lte(3), lte(3), nr(78), nr(78)))
        fun offered(vararg found: CaCombo, hidden: Set<String> = emptySet(), asked: Set<String> = emptySet()) = RepeatPick.offered(found.toList(), hidden, asked)
        assertEquals(listOf("n78", "3"), offered(one, two, both)) // what most of them have first
        assertEquals(listOf("3", "n78"), offered(one, both)) // as many: LTE first
        assertEquals(emptyList<String>(), offered(one))
        assertEquals(emptyList<String>(), offered(two)) // all have it: no choice
        assertEquals(listOf("n78"), offered(two, hidden = setOf("n78"))) // hidden: there to bring back
        assertEquals(listOf("3"), offered(one, two, both, asked = setOf("n78")))
    }

    @Test
    fun theBandsOfTheSearch() {
        assertEquals(setOf("n78", "40", "1"), ComboQuery("n78 40c 1a").bands.toSet())
        val search = ComboQuery("n78 1")
        assertTrue(BandPick(search.bands, only = true).matches(CaCombo(listOf(lte(1), nr(78)))))
        assertFalse(BandPick(search.bands, only = true).matches(endc))
    }

    @Test
    fun nothingToSearch() {
        assertTrue(ComboQuery("").empty)
        assertTrue(ComboQuery("  - + ").empty)
        assertTrue(finds("", caThree))
    }
}
