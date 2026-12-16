package com.efira.app.modem.asn1

import com.efira.app.modem.qc.L3
import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** MessageSummary: what a message's contents add to its list line, on made-up messages and trees. */
class MessageSummaryTest {
    private fun bytes(hex: String) = hex.replace(" ", "").let { h -> ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }
    private fun leaf(name: String, value: String) = AsnNode(name, value, emptyList())
    private fun node(name: String, vararg parts: AsnNode) = AsnNode(name, null, parts.toList())
    private fun list(name: String, vararg values: String) = AsnNode(name, null, values.mapIndexed { i, v -> leaf("[$i]", v) })

    private fun rrc(layer: L3Layer, name: String, tree: AsnNode): L3Message {
        val message = L3Message(1, 0, 1, layer, null, "DL-DCCH", name, null, null, null, ByteArray(0))
        val summary = MessageSummary.of(message) { tree } ?: return message
        return message.with(summary.inside, summary.detail)
    }

    private fun nas(layer: L3Layer, hex: String, uplink: Boolean = false): L3Message {
        val message = (if (layer == L3Layer.LTE_EMM || layer == L3Layer.LTE_ESM) L3.lteNasMessage(1, 0, 1, bytes(hex), uplink, esm = layer == L3Layer.LTE_ESM)
        else L3.nrNasMessage(1, 0, 1, bytes(hex), uplink, sm = layer == L3Layer.NR_SM))!!
        val summary = MessageSummary.of(message) { Nas.lte(it.pdu, it.uplink) } ?: return message
        return message.with(summary.inside, summary.detail)
    }

    @Test
    fun capabilitiesNameTheirTechnologies() {
        val enquiry = node("DL-DCCH-Message", node("ueCapabilityEnquiry", list("ue-CapabilityRequest", "eutra", "nr", "eutra-nr", "geran-cs", "geran-ps")))
        assertEquals("UE Capability Enquiry : eutra,nr,eutra-nr,geran-cs,geran-ps", rrc(L3Layer.LTE_RRC, "UE Capability Enquiry", enquiry).line)
        val information = node(
            "UL-DCCH-Message",
            node("ue-CapabilityRAT-ContainerList", node("[0]", leaf("rat-Type", "eutra"), node("ueCapabilityRAT-Container")), node("[1]", leaf("rat-Type", "nr"))),
        )
        assertEquals("UE Capability Information : eutra,nr", rrc(L3Layer.LTE_RRC, "UE Capability Information", information).line)
        // NR's enquiry lists the requested RATs.
        val nr = node("DL-DCCH-Message", node("ue-CapabilityRAT-RequestList", node("[0]", leaf("rat-Type", "nr")), node("[1]", leaf("rat-Type", "eutra-nr"))))
        assertEquals("UE Capability Enquiry : nr,eutra-nr", rrc(L3Layer.NR_RRC, "UE Capability Enquiry", nr).line)
    }

    @Test
    fun systemInformationNamesItsBlocks() {
        val tree = node("BCCH-DL-SCH-Message", node("sib-TypeAndInfo", node("[0]", node("sib7", leaf("t-ReselectionGERAN", "1"))), node("[1]", node("sib8"))))
        assertEquals("System Information : sib7,sib8", rrc(L3Layer.LTE_RRC, "System Information", tree).line)
        assertEquals("RRC Connection Request : mo-Data", rrc(L3Layer.LTE_RRC, "RRC Connection Request", node("UL-CCCH-Message", leaf("establishmentCause", "mo-Data"))).line)
    }

    @Test
    fun aReconfigurationNamesWhatItCarries() {
        // A ciphered NAS message in the list, then NR bearers handed over by LTE (decoded in place: it has parts).
        val tree = node(
            "DL-DCCH-Message",
            list("dedicatedInfoNASList", "27aabbccdd0102030405"),
            node("nonCriticalExtension", node("nr-Config-r15"), node("nr-RadioBearerConfig1-r15", node("drb-ToAddModList"))),
        )
        val line = rrc(L3Layer.LTE_RRC, "RRC Connection Reconfiguration", tree)
        assertEquals("RRC Connection Reconfiguration//Protected EPS NAS msg;Radio Bearer Config (PDU)", line.line)
        assertEquals("Protected EPS NAS msg;Radio Bearer Config (PDU)", line.inside)
        // A plain NAS message is named with its own contents; so is the secondary cell group's configuration.
        val plain = node(
            "DL-DCCH-Message", node("dedicatedInfoType", leaf("dedicatedInfoNAS", "0742024906005 2f5301234001b5201c101090908696e7465726e657405010a0000015e04fefe6c5a".replace(" ", ""))),
        )
        assertEquals("DL Information Transfer//Attach Accept//Activate Default EPS Bearer Context Request", rrc(L3Layer.LTE_RRC, "DL Information Transfer", plain).line)
        val group = node("DL-DCCH-Message", node("nr-SecondaryCellGroupConfig-r15", node("criticalExtensions")))
        assertEquals("RRC Connection Reconfiguration//RRC Reconfiguration (PDU)", rrc(L3Layer.LTE_RRC, "RRC Connection Reconfiguration", group).line)
        // Nothing inside: the line is just the name.
        assertEquals("RRC Connection Reconfiguration", rrc(L3Layer.LTE_RRC, "RRC Connection Reconfiguration", node("DL-DCCH-Message", node("measConfig"))).line)
        assertNull(MessageSummary.of(L3Message(1, 0, 1, L3Layer.LTE_RRC, false, "PCCH", "Paging", null, null, null, ByteArray(0))) { error("not decoded") })
    }

    @Test
    fun nasNamesItsSessionMessageAndItsCause() {
        // An attach accept whose bearer request reports a narrowed PDN type (ESM cause 51).
        val accept = nas(L3Layer.LTE_EMM, "07 42 02 49  06 00 52f530 1234  00 0b 52 01 c1 01 09 01 00 01 01 58 33")
        assertEquals("Attach Accept//Activate Default EPS Bearer Context Request : PDN type IPv6 only allowed", accept.line)
        assertEquals("Attach Reject : EPS services not allowed", nas(L3Layer.LTE_EMM, "07 44 07").line)
        assertEquals("PDN Connectivity Reject : Missing or unknown APN", nas(L3Layer.LTE_ESM, "02 01 d1 1b").line)
        assertEquals("Attach Complete//Activate Default EPS Bearer Context Accept", nas(L3Layer.LTE_EMM, "07 43 00 03 52 00 c2", uplink = true).line)
    }

    @Test
    fun aNasTransportNamesTheSmsItCarries() {
        val submit = "39 01 18  00 19 00 06 91 2143658709  0d 010f038188f8000004d4f29c0e"
        assertEquals("Uplink NAS Transport//CP-Data", nas(L3Layer.LTE_EMM, "07 63 1b $submit", uplink = true).line)
        assertEquals("Downlink NAS Transport//CP-Ack", nas(L3Layer.LTE_EMM, "07 62 02 b9 04").line)
        assertEquals("UL NAS Transport//CP-Data", nas(L3Layer.NR_MM, "7e 00 67 02 00 1b $submit", uplink = true).line)
    }

    @Test
    fun fiveGNasNamesItsSessionMessageAndItsCause() {
        assertEquals("UL NAS Transport//PDU Session Establishment Request", nas(L3Layer.NR_MM, "7e 00 67 01 00 05 2e 01 01 c1 ff 12 01", uplink = true).line)
        assertEquals("Registration Reject : 5GS services not allowed", nas(L3Layer.NR_MM, "7e 00 44 07").line)
        assertEquals("PDU Session Establishment Reject : Missing or unknown DNN", nas(L3Layer.NR_SM, "2e 01 01 c3 1b").line)
        assertEquals("Registration Complete", nas(L3Layer.NR_MM, "7e 00 43", uplink = true).line)
        // A 5G NAS message inside NR RRC, both as bytes and ciphered.
        val transfer = node("UL-DCCH-Message", leaf("dedicatedNAS-Message", "7e0067010005 2e0101c1ff".replace(" ", "")))
        assertEquals("UL Information Transfer//UL NAS Transport//PDU Session Establishment Request", rrc(L3Layer.NR_RRC, "UL Information Transfer", transfer).line)
        val ciphered = node("DL-DCCH-Message", leaf("dedicatedNAS-Message", "7e02aabbccdd01ffff"))
        assertEquals("DL Information Transfer//Protected NAS msg", rrc(L3Layer.NR_RRC, "DL Information Transfer", ciphered).line)
    }
}
