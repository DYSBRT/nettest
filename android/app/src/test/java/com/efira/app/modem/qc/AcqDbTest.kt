package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Three records of a Snapdragon 750G's LTE acquisition database, with the header count and recency list
 * trimmed to them: Telekom 1300/429, a cell shared by Vodafone and o2 on 6300, Telekom 1444/386.
 */
class AcqDbTest {
    private val file = hexToBytes(
        "040300000162f210000000000000000000000000000000001405000002006400ad010000002d9a01da050000000000000262f22062f2300000000000000000" +
            "00000000009c18000013003200f8000000034c7800f2a90000010000000162f21000000000000000000000000000000000a40500000200320082010000062d9a01da05000000000000010002010101",
    )

    @Test
    fun recordsComeMostRecentFirst() {
        val cells = AcqDb.parseLte(file)
        assertEquals(listOf(6300, 1300, 1444), cells.map { it.earfcn })
        val shared = cells[0]
        assertEquals(listOf("262 02", "262 03"), shared.plmns)
        assertEquals(20, shared.band)
        assertEquals(10.0, shared.bandwidth!!, 0.0)
        assertEquals(248, shared.pci)
        assertEquals(30796L, shared.enb)
        assertEquals(3, shared.cell)
        assertEquals(43506, shared.tac)
        val telekom = cells[1]
        assertEquals(listOf("262 01"), telekom.plmns)
        assertEquals(3, telekom.band)
        assertEquals(20.0, telekom.bandwidth!!, 0.0)
        assertEquals(429, telekom.pci)
        assertEquals(105005L, telekom.enb)
        assertEquals(1498, telekom.tac)
    }

    @Test
    fun otherVersionsAreNotGuessed() {
        val other = file.copyOf().also { it[0] = 3 }
        assertTrue(AcqDb.parseLte(other).isEmpty())
        assertTrue(AcqDb.parseLte(null).isEmpty())
    }
}
