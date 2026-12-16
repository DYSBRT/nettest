package com.efira.app.modem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regions by MCC, and splitting a modem's band list into the region's bands and the rest. */
class BandRegionsTest {
    @Test
    fun regionsByCountryCode() {
        assertEquals(BandRegion.EUROPE, BandRegion.of(255)) // Ukraine
        assertEquals(BandRegion.EUROPE, BandRegion.of(262)) // Germany
        assertEquals(BandRegion.NORTH_AMERICA, BandRegion.of(310))
        assertEquals(BandRegion.NORTH_AMERICA, BandRegion.of(330)) // Puerto Rico
        assertEquals(BandRegion.LATIN_AMERICA, BandRegion.of(334)) // Mexico
        assertEquals(BandRegion.LATIN_AMERICA, BandRegion.of(724)) // Brazil
        assertEquals(BandRegion.MIDDLE_EAST, BandRegion.of(424)) // UAE
        assertEquals(BandRegion.ASIA, BandRegion.of(460)) // China
        assertEquals(BandRegion.ASIA, BandRegion.of(404)) // India
        assertEquals(BandRegion.OCEANIA, BandRegion.of(505)) // Australia
        assertEquals(BandRegion.ASIA, BandRegion.of(520)) // Thailand
        assertEquals(BandRegion.AFRICA, BandRegion.of(655)) // South Africa
        assertEquals(null, BandRegion.of(1))
    }

    @Test
    fun aQualcommLteListSplitsIntoEuropeAndTheRest() {
        val lte = setOf(1, 2, 3, 4, 5, 7, 8, 12, 13, 17, 18, 19, 20, 25, 26, 28, 32, 34, 38, 39, 40, 41, 42, 66, 71)
        val groups = BandGroups.of(BandFamily.LTE, lte, BandRegion.EUROPE)
        assertEquals(listOf(1, 3, 7, 8, 20, 28, 32, 38, 40), groups.main)
        assertEquals(lte.size - groups.main.size, groups.rest.size)
        assertTrue(groups.rest.none { it in groups.main })
    }

    @Test
    fun seenAndHeldBandsComeFirstToo() {
        val lte = setOf(1, 3, 7, 8, 20, 28, 2, 4, 5, 12, 66, 71)
        val groups = BandGroups.of(BandFamily.LTE, lte, BandRegion.EUROPE, seen = setOf(5), held = setOf(66))
        assertEquals(listOf(1, 3, 5, 7, 8, 20, 28, 66), groups.main)
        assertEquals(listOf(2, 4, 12, 71), groups.rest)
    }

    @Test
    fun aLockOfMostBandsKeepsTheListShort() {
        // Every band but B20 held: listing the held bands would show the whole modem list.
        val lte = setOf(1, 2, 3, 4, 5, 7, 8, 12, 13, 20, 28, 66, 71)
        val held = lte - 20
        val groups = BandGroups.of(BandFamily.LTE, lte, BandRegion.EUROPE, held = held)
        assertEquals(listOf(1, 3, 7, 8, 20, 28), groups.main)
        assertEquals(listOf(2, 4, 5, 12, 13, 66, 71), groups.rest)
        assertTrue(BandGroups.most(held, lte))
        assertTrue(!BandGroups.most(setOf(1, 3, 7, 8, 20, 28), lte))
    }

    @Test
    fun nothingToFoldAwayIsOneList() {
        // Shannon NR SA list of European bands plus n41: a single leftover is not split off.
        val nr = setOf(1, 3, 7, 8, 20, 28, 41, 78)
        assertEquals(BandGroups(nr.sorted(), emptyList()), BandGroups.of(BandFamily.NR_SA, nr, BandRegion.EUROPE))
        // No band of the region: one unsplit list.
        val us = setOf(2, 5, 12, 13, 14, 17, 25, 26)
        assertEquals(BandGroups(us.sorted(), emptyList()), BandGroups.of(BandFamily.LTE, us, BandRegion.EUROPE))
    }

    @Test
    fun japanGetsItsOwnLteBands() {
        assertEquals(BandRegion.ASIA, BandRegion.of(440))
        // B11 / B21: 1500 MHz, used only in Japan.
        assertTrue(BandRegion.ASIA.bands(BandFamily.LTE).containsAll(setOf(11, 21)))
    }

    @Test
    fun gsmByItsMhz() {
        val groups = BandGroups.of(BandFamily.GSM, setOf(850, 900, 1800, 1900), BandRegion.EUROPE)
        // Two leftovers are not split off either.
        assertEquals(listOf(850, 900, 1800, 1900), groups.main)
        assertEquals(setOf(850, 1900), BandRegion.NORTH_AMERICA.bands(BandFamily.GSM))
    }
}
