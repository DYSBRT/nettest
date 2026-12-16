package com.efira.app.modem.asn1

import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * OCTET STRING (CONTAINING …) fields decoded in place, and 3G NAS system information. UPER-encoded from
 * synthetic values (PLMN 001-01, cell 0x0010203, TAC 258, LAC 258).
 */
class ContainedTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun anLteSib1sLateExtensionReads() {
        // SIB1 of a band 66 cell: 64 in the Rel-8 field, B4 as an additional band, 66 in the Rel-9 extension.
        val message = L3Message(1, 1, 1, L3Layer.LTE_RRC, false, "BCCH-DL-SCH", "System Information Block Type 1", null, null, null, bytes("484004030102001020381bf01050c0780e0080"), "BCCH-DL-SCH-Message")
        val sib1 = decoder.decode(message)!!.find("systemInformationBlockType1")!!
        val late = sib1.find("lateNonCriticalExtension")!!
        assertNull(late.value)
        assertEquals(listOf("4"), late.find("multiBandInfoList")!!.children.map { it.value })
        // The field the SIB1 facts take the band from.
        assertEquals("66", sib1.find("freqBandIndicator-v9e0")!!.value)
    }

    @Test
    fun threeGsNasSystemInformationReads() {
        // SIB1: LAC 258; CS: T3212 of 10 decihours, attach allowed; PS: RAC 5, network mode I.
        val message = L3Message(1, 1, 1, L3Layer.UMTS_RRC, false, null, "SysInfoType 1", null, null, null, bytes("040409085009105000"))
        val sib1 = decoder.decode(message)!!
        assertEquals("258", sib1.find("cn-CommonGSM-MAP-NAS-SysInfo")!!.find("lac")!!.value)
        val (cs, ps) = sib1.find("cn-DomainSysInfoList")!!.children.map { it.find("gsm-MAP")!! }
        assertEquals("60 min", cs.find("t3212")!!.value)
        assertEquals("IMSI attach and detach allowed", cs.find("att")!!.value)
        assertEquals("5", ps.find("rac")!!.value)
        assertEquals("I", ps.find("networkModeOfOperation")!!.value)
    }

    @Test
    fun aPagingResponseIn3gReadsAsRr() {
        // An Initial Direct Transfer (synthetic TMSI 00000001 and IDNNS) answering a CS paging.
        val message = L3Message(1, 1, 1, L3Layer.UMTS_RRC, true, "UL-DCCH", "Initial Direct Transfer", null, null, null, bytes("14000100603138101ab8c4d02fa000000008"))
        val nas = decoder.decode(message)!!.find("nas-Message")!!
        assertNull(nas.value)
        assertEquals("0x27 (Paging Response)", nas.find("messageType")!!.value)
        assertEquals("2", nas.find("cipheringKeySequenceNumber")!!.value)
    }

    @Test
    fun aSegmentOfA3gBlockStaysBits() {
        // The last segment of a SIB 1 split in two (synthetic bits): not a whole SIB 1, so not decoded.
        val message = L3Message(1, 1, 1, L3Layer.UMTS_RRC, false, "BCCH-BCH", "System Information-BCH", null, null, null, bytes("02a6102489a1280108"))
        val tree = decoder.decode(message)!!
        assertEquals("1", tree.find("segmentIndex")!!.value)
        assertNull(tree.find("cn-CommonGSM-MAP-NAS-SysInfo"))
        assertEquals(true, tree.find("sib-Data-variable")!!.value?.isNotEmpty())
    }
}
