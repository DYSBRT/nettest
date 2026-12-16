package com.efira.app.modem

import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GSM RR broadcast (0x512F) from an X52 on a GSM 900 cell: parameters as sent, identities made up
 * (MCC/MNC 001/01, LAC 0x0101, CI 0x1234).
 */
class GsmBroadcastTest {
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun rr(channel: String, body: String, sim: Int = 1) =
        L3Message(1, 0, sim, L3Layer.GSM_RR, false, channel, "RR", null, null, null, hex(body))

    /** SI 3 after its L2 pseudo length, as logged; [rest] is the rest octets. */
    private fun si3(cellId: String = "1234", rest: String = "4e25 2b2b") = rr("BCCH", "49 06 1b $cellId 00f110 0101 c8001e 55 6544 a40000 $rest")

    @Test
    fun si3GivesTheCellsSelectionAndAccess() {
        val tracker = GsmBroadcastTracker()
        assertTrue(tracker.on(si3()))
        val cell = tracker.snapshot().getValue(0).cells.getValue(0x1234)
        assertEquals(0x0101, cell.lac)
        assertEquals(0, cell.ccchConf)
        assertEquals(1, cell.agBlocksReserved)
        assertEquals(2, cell.paMultiframes)
        assertEquals(30, cell.t3212)
        // Cell options 0x55: RADIO-LINK-TIMEOUT 5, (5 + 1) × 4 SACCH blocks.
        assertEquals(24, cell.radioLinkTimeout)
        assertEquals(6, cell.hysteresisDb)
        assertEquals(5, cell.txPowerMaxCch)
        assertTrue(cell.neci)
        assertEquals(4, cell.rxLevAccessMin)
        assertEquals(4, cell.maxRetransmissions)
        assertEquals(12, cell.txInteger)
        assertFalse(cell.barred)
        assertTrue(cell.reestablishment)
        // Its rest octets begin with L: no selection parameters.
        assertNull(cell.reselectOffsetDb)
        assertNull(cell.penaltyTime)
    }

    @Test
    fun theRestOctetsSelectionParameters() {
        // H, CBQ 0, CELL_RESELECT_OFFSET 5, TEMPORARY_OFFSET 1, PENALTY_TIME 1.
        val tracker = GsmBroadcastTracker()
        tracker.on(si3(rest = "8521 2b2b"))
        val cell = tracker.snapshot().getValue(0).cells.getValue(0x1234)
        assertEquals(10, cell.reselectOffsetDb)
        assertEquals(10, cell.temporaryOffsetDb)
        assertEquals(1, cell.penaltyTime)
    }

    @Test
    fun theNeighboursSi3sAreKeptByTheirCellIdentity() {
        val tracker = GsmBroadcastTracker()
        tracker.on(si3("1234"))
        tracker.on(si3("5678", rest = "8521 2b2b"))
        val cells = tracker.snapshot().getValue(0).cells
        assertEquals(setOf(0x1234, 0x5678), cells.keys)
        assertNull(cells.getValue(0x1234).reselectOffsetDb)
        assertEquals(10, cells.getValue(0x5678).reselectOffsetDb)
    }

    @Test
    fun si13GivesTheGprsTimers() {
        val tracker = GsmBroadcastTracker()
        assertTrue(tracker.on(rr("BCCH", "01 06 00 c000581f654a12a53b5196db2b2b2b2b2b2b2b2b")))
        val gprs = tracker.snapshot().getValue(0).gprs!!
        assertEquals(1, gprs.rac)
        assertEquals(0, gprs.nmo)
        assertEquals(2000, gprs.t3168Ms)
        assertEquals(200, gprs.t3192Ms)
        // The options extension starts with the EGPRS bit: the cell has EDGE.
        assertEquals(true, gprs.egprs)
    }

    @Test
    fun si2quaterWithoutUtranNeighbours() {
        val tracker = GsmBroadcastTracker()
        // Instance 0 of 3: measurement, GPRS measurement and NC parameters, then the 3G ones: Qsearch_I 15, no FDD.
        assertTrue(tracker.on(rr("BCCH", "55 06 07 605e327204013e93e3e0 2b2b2b2b2b2b2b2b2b2b")))
        // Instance 1 carries only E-UTRAN parameters (Rel-8): the values stay.
        assertFalse(tracker.on(rr("BCCH", "05 06 07 624004c73e41e08677d205d40c6400d14930 2b2b")))
        val info = tracker.snapshot().getValue(0)
        assertEquals(15, info.qsearchI)
        assertNull(info.fddQoffset)
    }

    @Test
    fun si2quaterReadsPastTheUtranNeighbours() {
        // No parameters before; 3G Neighbour Cell Description with one FDD channel (10700) of two cells (p(2) = 19
        // bits), then the 3G Measurement Parameters: Qsearch_I 7, FDD_Qoffset 8.
        val bits = StringBuilder()
            .append("0".repeat(11))                 // BA_IND … SI2quater_COUNT
            .append("0".repeat(7))                  // no measurement, RTD, BSIC, priority, GPRS, NC parameters, extension
            .append("1").append("0").append("0")    // 3G Neighbour Cell Description: no Index_Start_3G, no Absolute_Index_Start_EMR
            .append("1").append("0")                // UTRAN FDD Description, no Bandwidth_FDD
            .append("1").append("0").append(Integer.toBinaryString(10700).padStart(14, '0')).append("0").append("00010")
            .append("1010101010101010101")          // two cells' information
            .append("0")                            // no more FDD channels
            .append("0")                            // no UTRAN TDD Description
            .append("1").append("0111").append("0") // 3G Measurement Parameters: Qsearch_I, no Qsearch_C_Initial
            .append("1").append("1000").append("1").append("01").append("000")
        while (bits.length % 8 != 0) bits.append('0')
        val rest = bits.chunked(8).joinToString("") { "%02x".format(it.toInt(2)) }
        val tracker = GsmBroadcastTracker()
        assertTrue(tracker.on(rr("BCCH", "05 06 07 $rest 2b2b")))
        val info = tracker.snapshot().getValue(0)
        assertEquals(7, info.qsearchI)
        assertEquals(8, info.fddQoffset)
    }

    @Test
    fun thePageModeOfPagingAndAssignments() {
        val tracker = GsmBroadcastTracker()
        assertTrue(tracker.on(rr("CCCH", "15 06 21 00 01f0 2b2b")))
        assertEquals(0, tracker.snapshot().getValue(0).pageMode)
        // Extended paging in an Immediate Assignment; "same as before" (3) keeps it.
        assertTrue(tracker.on(rr("CCCH", "2d 06 3f 11 0e204a7fb23201004aa100a096758b2b2b2b2b")))
        assertFalse(tracker.on(rr("CCCH", "15 06 21 03 01f0 2b2b")))
        assertEquals(1, tracker.snapshot().getValue(0).pageMode)
    }

    @Test
    fun theChannelRequestsCause() {
        val tracker = GsmBroadcastTracker()
        tracker.on(si3())
        assertTrue(tracker.on(rr("RACH", "e5")))
        assertEquals("Originating Call", tracker.snapshot().getValue(0).cause)
        assertEquals("One Phase Packet Access", GsmRr.establishmentCause(0x75, true))
        assertEquals("Location Updating", GsmRr.establishmentCause(0x05, true))
        assertEquals("Other Procedures", GsmRr.establishmentCause(0x15, true))
        assertEquals("Location Updating", GsmRr.establishmentCause(0x15, false))
        assertEquals("Emergency Call", GsmRr.establishmentCause(0xA3, true))
        assertEquals("Answer to Paging", GsmRr.establishmentCause(0x83, true))
    }

    private fun rmac(uplink: Boolean, body: String) = L3Message(1, 0, 1, L3Layer.GSM_RMAC, uplink, null, "RLC/MAC", null, null, null, hex(body))

    @Test
    fun theEgprsDownlinkAckNackGivesTheBep() {
        // TFI 7, a channel quality report: no GMSK BEP, 8PSK mean 31 and CV 7, C_VALUE 36.
        val tracker = GsmBroadcastTracker()
        assertTrue(tracker.on(rmac(true, "20ebff202a8c45bfffffffffc00000002b2b2b2b2b2b")))
        val link = tracker.snapshot().getValue(0).link!!
        assertEquals(7, link.dlTfi)
        assertEquals(31, link.pskMeanBep)
        assertEquals(7, link.pskCvBep)
        assertNull(link.gmskMeanBep)
        assertEquals(36, link.cValue)
        // A repeat differing only in C_VALUE changes nothing.
        assertFalse(tracker.on(rmac(true, "20ebff282a8c45bfffffffffc00000002b2b2b2b2b2b")))
        assertEquals(37, tracker.snapshot().getValue(0).link!!.cValue)
    }

    @Test
    fun theUplinkAckNackGivesTheCommandedCoding() {
        // UPLINK_TFI 19, EGPRS, channel coding command 5 = MCS-6 (12 in 0x5234's numbers).
        val tracker = GsmBroadcastTracker()
        assertTrue(tracker.on(rmac(false, "24271502c05c43def20b")))
        val link = tracker.snapshot().getValue(0).link!!
        assertEquals(19, link.ulTfi)
        assertEquals(12, link.ulCommand)
        assertNull(link.dlTfi)
    }

    /**
     * Seven seconds of a Pixel 9 (Shannon) log on Telekom.de EDGE. Shannon also logs other phones' control blocks on
     * its timeslots; in three logs all 1457 of the phone's own acknowledgements named the tracked downlink TFI.
     */
    @Test
    fun theTfisAreThePhonesOwn() {
        val tracker = GsmBroadcastTracker()
        fun link() = tracker.snapshot().getValue(0).link!!
        // An Immediate Assignment on timeslot 6 of ARFCN 62: timing advance 3, uplink TFI 0, MCS-6 to begin with.
        tracker.on(rr("CCCH", "2d063f100e803e7f484003004d2000a096740b2b2b2b2b"))
        assertNull(tracker.snapshot().getValue(0).link)
        // The transfer starts, so the assignment was the phone's: an acknowledgement to TFI 0, then the downlink TBF
        // assigned to it (TFI 7), named in the phone's own acknowledgement.
        tracker.on(rmac(false, "2401153fa988c6a2c05c43d8030b2b2b2b2b2b2b2b2b"))
        assertEquals(0, link().ulTfi)
        assertEquals(12, link().ulCommand)
        assertEquals(3, link().timingAdvance)
        assertEquals(62, link().advanceArfcn)
        assertNull(link().dlTfi)
        tracker.on(rmac(false, "0800003a19807d38d4032b2b2b2b2b2b2b2b2b2b2b2b"))
        assertEquals(7, link().dlTfi)
        tracker.on(rmac(true, "20effcb821ec010acacacacacacacacacacacacacaca"))
        assertEquals(7, link().dlTfi)
        // A Packet Timeslot Reconfigure to downlink TFI 7 keeps both TFIs and commands MCS-2.
        tracker.on(rmac(false, "1c4f02aa610d0c27801f00f80b010e872b2b2b2b2b2b"))
        assertEquals(0, link().ulTfi)
        assertEquals(7, link().dlTfi)
        assertEquals(8, link().ulCommand)

        // Next transfer: timeslot 7, timing advance 2, uplink TFI 1; the downlink TFI is not known yet.
        tracker.on(rr("CCCH", "2d063f100f803e7f4e2702004fa108a096744b2b2b2b2b"))
        tracker.on(rmac(false, "2403153fa988c6a2c02e43d8020b2b2b2b2b2b2b2b2b"))
        assertEquals(1, link().ulTfi)
        assertEquals(2, link().timingAdvance)
        assertNull(link().dlTfi)
        tracker.on(rmac(false, "0801003a3d807d50d4032b2b2b2b2b2b2b2b2b2b2b2b"))
        assertEquals(10, link().dlTfi)
        // Other phones' blocks: an uplink assignment to TFI 19, acknowledgements to TFIs 3, 4 and 27, a downlink
        // assignment and a reconfigure to downlink TFI 11.
        for (other in listOf(
            "282982880d6601f2232c04382b2b2b2b2b2b2b2b2b2b", "24071502c05c43d8030b2b2b2b2b2b2b2b2b2b2b2b2b", "2408a2000000000000003fcb0175c42b2b2b2b2b2b2b",
            "24371502c0b843f8060b2b2b2b2b2b2b2b2b2b2b2b2b", "082b003a3d807c032b2b2b2b2b2b2b2b2b2b2b2b2b2b", "1c5691b1a57e03601f016043a9c32b2b2b2b2b2b2b2b",
        )) assertFalse(tracker.on(rmac(false, other)))
        assertEquals(1, link().ulTfi)
        assertEquals(10, link().dlTfi)
        // The phone's own reconfigure: MCS-4.
        tracker.on(rmac(false, "1c5506aa612d2c2a841f00f80b012e972b2b2b2b2b2b"))
        assertEquals(1, link().ulTfi)
        assertEquals(10, link().dlTfi)
        assertEquals(10, link().ulCommand)
    }

    @Test
    fun theGprsDownlinkAckNackGivesRxQual() {
        // TFI 3, Ack/Nack Description (72 bits), no channel request, C_VALUE 40, RXQUAL 2, SIGN_VAR 5.
        val bits = "000010" + "00011" + "0".repeat(72) + "0" + "101000" + "010" + "000101"
        val padded = bits.padEnd((bits.length + 7) / 8 * 8, '0')
        val tracker = GsmBroadcastTracker()
        tracker.on(rmac(true, padded.chunked(8).joinToString("") { "%02x".format(it.toInt(2)) }))
        val link = tracker.snapshot().getValue(0).link!!
        assertEquals(3, link.dlTfi)
        assertEquals(40, link.cValue)
        assertEquals(2, link.rxQual)
        assertEquals(5, link.signVar)
    }

    @Test
    fun simsAreApart() {
        val tracker = GsmBroadcastTracker()
        tracker.on(si3())
        tracker.on(rr("CCCH", "15 06 21 01 01f0 2b2b", sim = 2))
        val both = tracker.snapshot()
        assertNull(both.getValue(0).pageMode)
        assertTrue(both.getValue(1).cells.isEmpty())
        assertEquals(1, both.getValue(1).pageMode)
    }
}
