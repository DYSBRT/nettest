package com.efira.app.modem.sec

import com.efira.app.modem.CellLock
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** The LTE channel lock through NV, for modems whose RIL has no frequency lock request (Exynos 5123). */
class NvChannelLockTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** The list as an Exynos 5400's SIM 1 holds it unlocked: 0x0000FFFF, then zeros. */
    private val unlocked = listOf(bytes(0xFF, 0xFF, 0, 0)) + List(9) { bytes(0, 0, 0, 0) }

    private val use = "!LTEL3.Use Only Fixed Earfcn List"
    private val list = "!LTEL3.Fixed Earfcn List"

    @Test
    fun theSwitchOffMeansNoLock() {
        val record = NvChannelLock.record(bytes(0), unlocked)
        assertEquals(0, record[0])
        assertNull(ShannonForcing.lteLock(record))
    }

    @Test
    fun aLockReadsAsTheRilRecordOfAWholeChannel() {
        val record = NvChannelLock.record(bytes(1), listOf(bytes(0x9C, 0x18, 0, 0)) + List(9) { bytes(0xFF, 0xFF, 0xFF, 0xFF) })
        assertEquals(CellLock(6300, -1), ShannonForcing.lteLock(record))
    }

    @Test
    fun theSwitchOnWithoutAChannelInABandIsNoLock() {
        // 65535 is in no LTE band, and unused elements have all bits set.
        val record = NvChannelLock.record(bytes(1), listOf(bytes(0xFF, 0xFF, 0, 0)) + List(9) { bytes(0xFF, 0xFF, 0xFF, 0xFF) })
        assertNull(ShannonForcing.lteLock(record))
    }

    @Test
    fun aLockWritesTheChannelFirstTheRestUnusedAndTheSwitchLast() {
        val writes = NvChannelLock.lockWrites(use, list, bytes(0), unlocked, 6300)
        assertEquals(11, writes.size)
        assertEquals(list, writes[0].name)
        assertEquals(0, writes[0].index)
        assertArrayEquals(bytes(0x9C, 0x18, 0, 0), writes[0].value)
        for (i in 1..9) {
            assertEquals(i, writes[i].index)
            assertArrayEquals(bytes(0xFF, 0xFF, 0xFF, 0xFF), writes[i].value)
        }
        assertEquals(use, writes[10].name)
        assertArrayEquals(bytes(1), writes[10].value)
    }

    @Test
    fun aNarrowListTakesOnlyChannelsThatFit() {
        val narrow = List(4) { bytes(0, 0) }
        assertArrayEquals(bytes(0x9C, 0x18), NvChannelLock.lockWrites(use, list, bytes(0), narrow, 6300)[0].value)
        assertThrows(IOException::class.java) { NvChannelLock.lockWrites(use, list, bytes(0), narrow, 66486) }
    }

    @Test
    fun aReleaseTurnsTheSwitchOffFirstThenPutsTheListBack() {
        val locked = listOf(bytes(0x9C, 0x18, 0, 0)) + List(9) { bytes(0xFF, 0xFF, 0xFF, 0xFF) }
        // Known originals go back; an unknown one (null) or one of another width stays as it is.
        val originals = listOf(bytes(0xFF, 0xFF, 0, 0), bytes(0, 0, 0, 0), null, bytes(0, 0)) + List(6) { bytes(0, 0, 0, 0) }
        val writes = NvChannelLock.releaseWrites(use, list, bytes(1), locked, originals)
        assertEquals(use, writes[0].name)
        assertArrayEquals(bytes(0), writes[0].value)
        assertEquals(listOf(0, 1, 4, 5, 6, 7, 8, 9), writes.drop(1).map { it.index })
        assertArrayEquals(bytes(0xFF, 0xFF, 0, 0), writes[1].value)
    }

    @Test
    fun simTwoHasItsOwnItems() {
        assertEquals(use to list, NvChannelLock.names(0))
        assertEquals("${use}_DS" to "${list}_DS", NvChannelLock.names(1))
        assertNull(NvChannelLock.names(2))
    }
}
