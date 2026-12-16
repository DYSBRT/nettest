package com.efira.app.modem

import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Reassembles segmented system information: 3G SIB segments and 2G Packet Serving Cell Data containers. */
class BroadcastJoinerTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun bch(hex: String, number: Long) = L3Message(number, number, 1, L3Layer.UMTS_RRC, false, "BCCH-BCH", "System Information-BCH", null, null, null, bytes(hex))

    private fun pscd(hex: String, number: Long) = L3Message(number, number, 1, L3Layer.GSM_RMAC, false, null, "Packet Serving Cell Data", null, null, null, bytes(hex))

    @Test
    fun aSib1InTwoSegmentsIsReadWhole() {
        // Synthetic SIB 1 (LAC 258): tail of an unstarted SIB 2 + SIB 1's first segment, then its last.
        val joiner = BroadcastJoiner()
        val first = bch("01482007aa0893820204842800", 1)
        val last = bch("0166101f09105000", 2)
        assertTrue(joiner.on(first).isEmpty())
        // Shannon logs segments twice: a repeat changes nothing.
        assertTrue(joiner.on(first).isEmpty())
        val joined = joiner.on(last)
        assertEquals(listOf("systemInformationBlockType1"), joined.map { it.type })
        assertEquals(2, joined.single().pieces)
        val tree = decoder.decode(last.with(null, null, joined = joined))!!
        val sib1 = tree.find("assembledSystemInformation")!!.find("systemInformationBlockType1")!!
        assertEquals("258", sib1.find("lac")!!.value)
        assertEquals("5", sib1.find("rac")!!.value)
        // The duplicate of the last segment finds nothing open.
        assertTrue(joiner.on(last).isEmpty())
    }

    @Test
    fun aSegmentWithoutItsStartIsNotJoined() {
        assertTrue(BroadcastJoiner().on(bch("0166101f09105000", 1)).isEmpty())
    }

    @Test
    fun anSi1InTwoContainersIsReadWhole() {
        // Synthetic SI 1: 18 octets in the first message (continued), the last 3 in the next, then end of containers.
        val joiner = BroadcastJoiner()
        val start = pscd("344600 1f 19 0000000000000000000000000000000a 79", 1)
        val end = pscd("344601 03 00002b 00 2b2b2b2b2b2b2b2b2b2b2b2b2b2b", 2)
        assertTrue(joiner.on(start).isEmpty())
        val joined = joiner.on(end)
        assertEquals("BCCH", joined.single().type)
        val tree = decoder.decode(end.with(null, null, joined = joined))!!
        val si1 = tree.find("assembledSystemInformation")!!.find("BCCH")!!
        assertEquals("0x19 (System Information Type 1)", si1.find("messageType")!!.value)
        assertEquals("2", si1.find("pieces")!!.value)
    }

    @Test
    fun aContainerWhoseStartWasNotHeardIsDropped() {
        assertTrue(BroadcastJoiner().on(pscd("344601 03 00002b 00 2b2b2b2b2b2b2b2b2b2b2b2b2b2b", 1)).isEmpty())
        assertNull(decoder.decode(pscd("344601 03 00002b 00 2b2b2b2b2b2b2b2b2b2b2b2b2b2b", 1))!!.find("assembledSystemInformation"))
    }

    @Test
    fun theAnonymousCopysZeroedPiecesMakeNothing() {
        // The same two containers with data zeroed, as in an anonymized log.
        val joiner = BroadcastJoiner()
        assertTrue(joiner.on(pscd("344600 1f 000000000000000000000000000000000000", 1)).isEmpty())
        assertTrue(joiner.on(pscd("344601 03 000000 00 2b2b2b2b2b2b2b2b2b2b2b2b2b2b", 2)).isEmpty())
    }
}
