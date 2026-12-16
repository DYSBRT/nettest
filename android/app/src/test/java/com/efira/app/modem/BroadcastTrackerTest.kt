package com.efira.app.modem

import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.qc.L3
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Uplink cyclic prefix from synthetic SIBs and handover commands (UPER-encoded). */
class BroadcastTrackerTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }
    private val tracker = BroadcastTracker { decoder.decode(it) }
    private var number = 0L

    /** LTE RRC OTA, header version 27: PCI [pci] on EARFCN 1500, channel number [pdu], then the message. */
    private fun rrc(pdu: Int, hex: String, pci: Int = 51, sim: Int = 1): L3Message {
        val message = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val header = intArrayOf(0x1B, 0x10, 0x10, 0x0F, 0x90, 0x01, pci, 0, 0xDC, 0x05, 0, 0, 0x04, 0x19, pdu, 0, 0, 0, 0, message.size, 0)
        return L3.parse(++number, 5_000, sim, L3.LTE_RRC, ByteArray(header.size) { header[it].toByte() } + message)!!
    }

    private companion object {
        const val BCCH = 3
        const val DL_DCCH = 9
        const val SIB2_NORMAL = "00000c61bf8c92c0d4165a000000100481ab155596dcc00c"
        const val SIB2_EXTENDED = "00000c61bf8c92c0d4165a000000100481ab1555d6dcc00c"
        const val SIB3_ONLY = "000440e81148"
        const val HANDOVER_TO_EXTENDED = "2208209a0514a246800005000004"
        const val HANDOVER_TO_NORMAL = "2208209a0514a246800005000000"
    }

    @Test
    fun sib2NamesTheCellsUplinkPrefix() {
        assertTrue(tracker.on(rrc(BCCH, SIB2_NORMAL)))
        assertEquals(mapOf(BroadcastTracker.key(0, 1500, 51) to false), tracker.uplinkPrefixes())
        // A repeat changes nothing; another cell or the other SIM with the extended prefix does.
        assertFalse(tracker.on(rrc(BCCH, SIB2_NORMAL)))
        assertTrue(tracker.on(rrc(BCCH, SIB2_EXTENDED, pci = 52)))
        assertTrue(tracker.on(rrc(BCCH, SIB2_EXTENDED, sim = 2)))
        assertEquals(
            mapOf(BroadcastTracker.key(0, 1500, 51) to false, BroadcastTracker.key(0, 1500, 52) to true, BroadcastTracker.key(1, 1500, 51) to true),
            tracker.uplinkPrefixes(),
        )
        // System information without SIB2 changes nothing.
        assertFalse(tracker.on(rrc(BCCH, SIB3_ONLY, pci = 60)))
        assertEquals(3, tracker.uplinkPrefixes().size)
    }

    @Test
    fun aHandoverCommandNamesItForTheTargetCell() {
        assertTrue(tracker.on(rrc(DL_DCCH, HANDOVER_TO_EXTENDED)))
        assertEquals(mapOf(BroadcastTracker.key(0, 1300, 77) to true), tracker.uplinkPrefixes())
        assertTrue(tracker.on(rrc(DL_DCCH, HANDOVER_TO_NORMAL)))
        assertEquals(mapOf(BroadcastTracker.key(0, 1300, 77) to false), tracker.uplinkPrefixes())
    }
}
