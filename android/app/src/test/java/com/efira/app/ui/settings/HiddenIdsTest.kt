package com.efira.app.ui.settings

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HiddenIdsTest {
    @After
    fun shown() = HiddenIds.set(false, animated = false)

    @Test
    fun identitiesShowUntilHidden() {
        assertEquals("21302/1", hideId("21302/1"))
        assertEquals("494", hideId(494))
        assertNull(hideId(null as String?))
    }

    @Test
    fun hiddenIdentitiesAllLookTheSame() {
        HiddenIds.set(true, animated = false)
        assertEquals(HiddenIds.DASH, hideId("21302/1"))
        assertEquals(HiddenIds.DASH, hideId(7))
        assertEquals(HiddenIds.DASH, hideId(30805761L))
        // An unknown identity stays null: nothing to hide.
        assertNull(hideId(null as String?))
        assertNull(hideId(null as Int?))
    }

    @Test
    fun identitiesInALineOfWords() {
        val event = "SSB 3 → 5, ARFCN:632544, PCI: 500"
        assertEquals(event, hideIdsIn(event))
        HiddenIds.set(true, animated = false)
        assertEquals("SSB 3 → 5, ARFCN:632544, PCI: –", hideIdsIn(event))
        assertEquals("EARFCN:6400, PCI: –; EARFCN:3050, PCI: –", hideIdsIn("EARFCN:6400, PCI: 176; EARFCN:3050, PCI: 146"))
        assertEquals("262-01 · B3 · eNB – · TAC –", hideIdsIn("262-01 · B3 · eNB 105005/0 · TAC 1498"))
        assertEquals("PCI – = eNB –", hideIdsIn("PCI 12 = eNB 105005/208"))
        assertEquals("A3 · neighbour: n78 · PCI – −117 dBm, PCI – −122 dBm +1 (serving −112 dBm)", hideIdsIn("A3 · neighbour: n78 · PCI 235 −117 dBm, PCI 373 −122 dBm +1 (serving −112 dBm)"))
        assertEquals("gNB – · NCI – · RNC – · CID – · LAC – · CI – · BSIC –", hideIdsIn("gNB 1234/5 · NCI 67412345 · RNC 342 · CID 7 · LAC 26768 · CI 1234 · BSIC 37"))
        assertEquals("−PSC –, +PSC –", hideIdsIn("−PSC 12, +PSC 404"))
        // Not identities: levels, a data call ID, look-alike names.
        for (plain in listOf("PCell −103 dBm", "cid 1, reason 36", "gp1 22", "B1 · 5G found: n1 −111 dBm", "PSC ?")) assertEquals(plain, hideIdsIn(plain))
    }

    @Test
    fun turningShrinksToTheMiddle() {
        assertEquals("21302", middle("21302", 1f))
        assertEquals("130", middle("21302", 0.6f))
        assertEquals("3", middle("21302", 0.2f))
        assertEquals(HiddenIds.DASH, middle("21302", 0.05f))
        assertEquals(HiddenIds.DASH, middle("21302", 0f))
        assertEquals("49", middle("494", 0.6f))
        // "748 / 1": a middle of only a space becomes the dash; edge spaces are trimmed.
        assertEquals("8 /", middle("748 / 1", 0.45f))
        assertEquals(HiddenIds.DASH, middle("748 / 1", 0.15f))
    }
}
