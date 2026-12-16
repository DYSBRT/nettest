package com.efira.app.modem.asn1

import com.efira.app.modem.qc.L3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The UPER decoder over the app's schemas, on real network messages (configuration and measurements only, no
 * subscriber identities).
 */
class UperTest {
    private val lte by lazy { AsnSchema.load(File("src/main/assets/asn1/lte-rrc.schema").inputStream()) }
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun connectionSetup() {
        val setup = lte.decode("DL-CCCH-Message", bytes("70129813fd9404bcf0690acbf550861f8701c330012d7e82c078"))
        assertEquals("2", setup.find("rrc-TransactionIdentifier")!!.value)
        assertEquals("1", setup.find("srb-Identity")!!.value)
        assertEquals("ms100", setup.find("t-PollRetransmit")!!.value)
        assertEquals("n12", setup.find("maxHARQ-Tx")!!.value)
        assertEquals("sf10240", setup.find("timeAlignmentTimerDedicated")!!.value)
        assertEquals("rm31", setup.find("cqi-ReportModeAperiodic")!!.value)
        assertEquals("102", setup.find("cqi-pmi-ConfigIndex")!!.value)
        // A CHOICE has exactly one child: the alternative taken.
        assertEquals(listOf("c1"), setup.find("message")!!.children.map { it.name })
        assertEquals(listOf("rrcConnectionSetup"), setup.find("c1")!!.children.map { it.name })
    }

    @Test
    fun measurementReport() {
        val report = lte.decode("UL-DCCH-Message", bytes("081426400125a208"))
        val results = report.find("measResults")!!
        assertNotNull(results.find("measId"))
        assertNotNull(results.find("rsrpResult"))
        assertNotNull(results.find("rsrqResult"))
    }

    @Test
    fun securityModeCommandNamesItsAlgorithms() {
        val command = lte.decode("DL-DCCH-Message", bytes("340220"))
        assertNotNull(command.find("cipheringAlgorithm")!!.value)
        assertNotNull(command.find("integrityProtAlgorithm")!!.value)
    }

    @Test
    fun theTreeReadsAsIndentedLines() {
        val text = lte.decode("DL-DCCH-Message", bytes("340220")).text()
        val lines = text.lines()
        assertEquals("DL-DCCH-Message", lines.first())
        assertTrue(lines.any { it.trim().startsWith("cipheringAlgorithm : ") })
        // Each level is indented two spaces.
        assertTrue(lines[1].startsWith("  message"))
    }

    @Test
    fun aCellsIdentitiesShowAsNumbers() {
        // SIB1 of an LTE site (Snapdragon 8+ Gen 1, 0xB0C0 version 27).
        val sib1 = lte.decode("BCCH-DL-SCH-Message", bytes("4849540d31a5e62d41d814708081844d4c00"))
        val shown = ReadableTree.of(sib1)
        assertEquals("255", shown.find("mcc")!!.value)
        assertEquals("06", shown.find("mnc")!!.value)
        assertEquals("12709 (0x31A5)", shown.find("trackingAreaCode")!!.value)
        assertEquals("241357853 (0xE62D41D) · eNB 942804, cell 29", shown.find("cellIdentity")!!.value)
        assertTrue(shown.text().lines().any { it.trim() == "mcc : 255" })
        // The raw tree keeps the bits; summaries and the gNB ID length are derived from them.
        assertEquals("'0011000110100101'B", sib1.find("trackingAreaCode")!!.value)
        assertEquals(3, sib1.find("mcc")!!.children.size)
        // NR's 36-bit cell identity is left-aligned hex.
        assertEquals(0x0056300deL to 36, ReadableTree.bits("0056300de0 (36 bits)"))
    }

    @Test
    fun aReportsLevelsShowAsTheStepsTheyStandFor() {
        // NR SA report of three serving cells (German network, 3CA), in dBm and dB.
        val nr = AsnSchema.load(File("src/main/assets/asn1/nr-rrc.schema").inputStream())
        val report = ReadableTree.of(nr.decode("UL-DCCH-Message", bytes("00081005175ec42ba050c17ab01c024795e7c188")))
        val cells = report.find("measResultServingMOList")!!.children.map { it.find("resultsSSB-Cell")!!.children.map { field -> "${field.name} : ${field.value}" } }
        assertEquals(
            listOf(
                listOf("rsrp : 88 (-69 … -68 dBm)", "rsrq : 66 (-10.5 … -10 dB)", "sinr : 93 (23 … 23.5 dB)"),
                listOf("rsrp : 85 (-72 … -71 dBm)", "rsrq : 64 (-11.5 … -11 dB)", "sinr : 56 (4.5 … 5 dB)"),
                listOf("rsrp : 79 (-78 … -77 dBm)", "rsrq : 65 (-11 … -10.5 dB)", "sinr : 68 (10.5 … 11 dB)"),
            ),
            cells,
        )
        // LTE report: the serving cell's levels on LTE's own tables.
        val lteReport = ReadableTree.of(lte.decode("UL-DCCH-Message", bytes("081426400125a208")))
        val rsrp = lteReport.find("rsrpResult")!!.value!!
        val reported = rsrp.substringBefore(' ').toInt()
        assertEquals("$reported (${reported - 141} … ${reported - 140} dBm)", rsrp)
    }

    @Test
    fun aConfigurationsThresholdsShowAsTheirLevel() {
        // UPER-encoded from the schemas' 38.331 and 36.331: NR events A2, A3, A5, B1 with s-Measure; LTE
        // A3, A2 by RSRQ, A5 with s-Measure.
        fun converted(tree: AsnNode) = ReadableTree.of(tree).text().lines().map { it.trim() }.filter { it.endsWith(")") }
        val nr = AsnSchema.load(File("src/main/assets/asn1/nr-rrc.schema").inputStream())
        val nrSet = nr.decode("DL-DCCH-Message", bytes("0020480c0202280ac427024089038084e08822527c04042707000a403c1588463c"))
        assertEquals(
            listOf(
                "rsrp : 40 (-116 dBm)", "hysteresis : 2 (1 dB)",
                "rsrp : 6 (3 dB)", "hysteresis : 3 (1.5 dB)",
                "rsrq : 20 (-33.5 dB)", "sinr : 62 (8 dB)", "hysteresis : 0 (0 dB)",
                "rsrp : 30 (-110 dBm)", "hysteresis : 2 (1 dB)",
                "ssb-RSRP : 30 (-126 dBm)",
            ),
            converted(nrSet),
        )
        // Report quantity flags (rsrp : true) stay as they are.
        assertTrue(ReadableTree.of(nrSet).text().lines().any { it.trim() == "rsrp : true" })
        val lteSet = lte.decode("DL-DCCH-Message", bytes("20100420800a40ad640206506f64041078a056b20c80"))
        assertEquals(
            listOf(
                "a3-Offset : 6 (3 dB)", "hysteresis : 2 (1 dB)",
                "threshold-RSRQ : 10 (-15 dB)", "hysteresis : 1 (0.5 dB)",
                "threshold-RSRP : 30 (-110 dBm)", "threshold-RSRP : 40 (-100 dBm)", "hysteresis : 2 (1 dB)",
                "s-Measure : 50 (-90 dBm)",
            ),
            converted(lteSet),
        )
    }

    @Test
    fun aLevelIsReadByWhereItIs() {
        fun leaf(name: String, value: String) = AsnNode(name, value, emptyList())
        fun shown(parent: String, name: String, value: String) = ReadableTree.of(AsnNode(parent, null, listOf(leaf(name, value)))).children.single().value
        // The open ends of the tables, and NR's 127, which is not a level.
        assertEquals("0 (< -156 dBm)", shown("resultsSSB-Cell", "rsrp", "0"))
        assertEquals("126 (≥ -31 dBm)", shown("ssb-Results", "rsrp", "126"))
        assertEquals("127", shown("resultsCSI-RS-Cell-r16", "rsrp", "127"))
        assertEquals("127 (≥ 20 dB)", shown("csi-RS-Results", "rsrq", "127"))
        assertEquals("0 (< -23 dB)", shown("resultsSSB-Cell", "sinr", "0"))
        assertEquals("0 (< -140 dBm)", shown("measResultPCell", "rsrpResult", "0"))
        assertEquals("97 (≥ -44 dBm)", shown("measResultPCell", "rsrpResult", "97"))
        assertEquals("34 (≥ -3 dB)", shown("measResultPCell", "rsrqResult", "34"))
        assertEquals("1 (-19.5 … -19 dB)", shown("measResultPCell", "rsrqResult", "1"))
        // LTE levels inside an NR report use LTE's mapping; NR levels inside an LTE report use NR's.
        assertEquals("50 (-91 … -90 dBm)", shown("measResult", "rsrp", "50"))
        assertEquals("20 (-10 … -9.5 dB)", shown("measResult", "rsrq", "20"))
        assertEquals("50 (-107 … -106 dBm)", shown("measResultCell-r15", "rsrpResult-r15", "50"))
        assertEquals("50 (-91 … -90 dBm)", shown("measResult-r15", "rsrpResult-r15", "50"))
        assertEquals("62 (7.5 … 8 dB)", shown("measResultCell-r15", "rs-sinr-Result-r15", "62"))
        // Thresholds and offsets share names with measured levels: a single value, offsets in half decibels.
        assertEquals("40 (-116 dBm)", shown("a2-Threshold", "rsrp", "40"))
        assertEquals("127 (∞)", shown("a1-Threshold", "rsrp", "127"))
        assertEquals("40 (-100 dBm)", shown("b2-Threshold2EUTRA", "rsrp", "40"))
        assertEquals("-4 (-2 dB)", shown("a6-Offset", "sinr", "-4"))
        assertEquals("true", shown("reportQuantityCell", "rsrp", "true"))
        assertEquals("40 (-116 dBm)", shown("b1-ThresholdNR-r15", "nr-RSRP-r15", "40"))
        assertEquals("70 (12 dB)", shown("eventA5-r10", "a5-Threshold2-r13", "70"))
        assertEquals("0 (off)", shown("measConfig", "s-Measure", "0"))
        assertEquals("20 (-136 dBm)", shown("rach-ConfigCommon", "rsrp-ThresholdSSB", "20"))
        assertEquals("1 (0.5 dB)", shown("condEventA3-r16", "hysteresis-r16", "1"))
        assertEquals("4 (2 dB)", shown("eventA3H1-r18", "a3-Hysteresis-r18", "4"))
        // UMTS hysteresis has the same name but another step; NR's height and location hysteresis are not in dB.
        assertEquals("4", shown("event2a", "hysteresis", "4"))
        assertEquals("4", shown("[0]", "hysteresis", "4"))
        assertEquals("4", shown("eventH1-r18", "h1-Hysteresis-r18", "4"))
        assertEquals("4", shown("eventD1-r17", "hysteresisLocation-r17", "4"))
        // LTE extended ranges per 36.133 V13.24.0 tables 9.1.4-1 and 9.1.7-1: the steps added below and above reach
        // one step further; 0 and the top keep their open ends.
        assertEquals("-30 (< -34 dB)", shown("measResults", "measResultPCell-v1250", "-30"))
        assertEquals("-29 (-34 … -33.5 dB)", shown("measResult", "measResult-v1250", "-29"))
        assertEquals("-1 (-20 … -19.5 dB)", shown("measResult", "measResult-v1250", "-1"))
        assertEquals("-5 (-22 … -21.5 dB)", shown("measResult-r15", "rsrqResult-r15", "-5"))
        assertEquals("0 (< -19.5 dB)", shown("measResultSCell-r13", "rsrqResultSCell-r13", "0"))
        assertEquals("34 (≥ -3 dB)", shown("measResultSCell-r13", "rsrqResultSCell-r13", "34"))
        assertEquals("35 (-3 … -2.5 dB)", shown("measResultSCell-r13", "rsrqResultSCell-r13", "35"))
        assertEquals("45 (2 … 2.5 dB)", shown("[0]", "rsrq-ResultEUTRA-r16", "45"))
        assertEquals("46 (≥ 2.5 dB)", shown("[0]", "rsrq-ResultEUTRA-r16", "46"))
        assertEquals("-17 (< -156 dBm)", shown("measResult", "measResult-v1360", "-17"))
        assertEquals("-16 (-156 … -155 dBm)", shown("measResult", "measResult-v1360", "-16"))
        assertEquals("-1 (-141 … -140 dBm)", shown("measResults", "measResultPCell-v1360", "-1"))
        // LTE sidelink load events count hysteresis in hundredths (36.331 Hysteresis), not decibels.
        fun event(id: String) = ReadableTree.of(AsnNode("event", null, listOf(AsnNode("eventId", null, listOf(AsnNode(id, null, emptyList()))), leaf("hysteresis", "5")))).find("hysteresis")!!.value
        assertEquals("5", event("eventV1-r14"))
        assertEquals("5 (2.5 dB)", event("eventA3"))
    }

    @Test
    fun theMibLogShowsItsFields() {
        // 0xB0C1 from a Snapdragon 750G and its decoded MIB lines.
        val mib = decoder.decode(L3.parse(1, 0, 1, L3.LTE_MIB_LOG, bytes("026e004006000048030264"))!!)!!
        assertEquals(
            listOf("LTE MIB Message", "  Version : 2", "  Physical Cell ID : 110", "  E-ARFCN : 1600", "  SFN : 840", "  Num TX Antennas : 2", "  DL Bandwidth : 20 MHz"),
            mib.text().lines(),
        )
        // A MIB as BCCH-BCH carries it (from a Shannon modem): the frame it was sent in.
        assertEquals("'00111110'B · SFN 248", ReadableTree.of(lte.decode("BCCH-BCH-Message", bytes("84f800"))).find("systemFrameNumber")!!.value)
    }

    @Test
    fun bytesThatAreNotTheMessageFail() {
        assertThrows(AsnFailure::class.java) { lte.decode("DL-CCCH-Message", bytes("70")) }
        assertThrows(AsnFailure::class.java) { lte.decode("No-Such-Message", bytes("00")) }
    }

    @Test
    fun aLoggedMessageIsDecodedByItsChannel() {
        // The log header (version 27) around a security mode command on DL-DCCH.
        val log = bytes("1b10100f9001330004060000041909000000000300") + bytes("340220")
        val message = L3.parse(1, 0, 1, L3.LTE_RRC, log)!!
        assertEquals("Security Mode Command", message.name)
        assertNotNull(decoder.decode(message)!!.find("securityAlgorithmConfig"))
    }

    @Test
    fun nrBearerConfigurationLoggedByItselfIsDecoded() {
        // NR RRC log version 12, no cell (all ones), piece 25: the NR bearers set up by an LTE reconfiguration.
        val log = bytes("0c0000000f9001ffffffffffff08dc031900000000080014092917aec00c20")
        val message = L3.parse(1, 0, 1, L3.NR_RRC, log)!!
        assertEquals("Radio Bearer Config (PDU)", message.name)
        assertNull(message.pci)
        assertNull(message.arfcn)
        val tree = decoder.decode(message)!!
        assertEquals("5", tree.find("drb-Identity")!!.value)
        assertEquals("ms1500", tree.find("discardTimer")!!.value)
        assertEquals("len18bits", tree.find("pdcp-SN-SizeDL")!!.value)
    }

    @Test
    fun nrPiecesLoggedByThemselvesAreDecoded() {
        // Log version 26 as written by a modem: piece 36, the bearers; piece 12, a reconfiguration Complete.
        val bearers = L3.parse(1, 0, 1, L3.NR_RRC, bytes("1a000000118001ffff0000000000000000ffffffff48fc5524000000000900000000001409289f8ec50a4d83"))!!
        assertEquals("Radio Bearer Config (PDU)", bearers.name)
        assertNotNull(decoder.decode(bearers)!!.find("drb-Identity"))
        val complete = L3.parse(2, 0, 1, L3.NR_RRC, bytes("1a000000118001a9010000000000000000de9306000000000c0000000001000000000000"))!!
        assertEquals("RRC Reconfiguration Complete (PDU)", complete.name)
        assertEquals("0", decoder.decode(complete)!!.find("rrc-TransactionIdentifier")!!.value)
        // The schema has a type for every NR piece, plus SIB2 to SIB9.
        val nr = AsnSchema.load(File("src/main/assets/asn1/nr-rrc.schema").inputStream())
        assertTrue(nr.types.containsAll(L3.NR_PIECES.values.map { it.asnType } + (2..9).map { "SIB$it" }))
    }

    @Test
    fun aCapabilityEnquirysFiltersAreDecodedInPlace() {
        // An NR enquiry logged by a Snapdragon X85 on Telekom.de (no identities): the NR request filter and the later
        // common filter, each an OCTET STRING decoded in place.
        val enquiry = L3.nrRrcMessage(1, 0, 1, "DL-DCCH", bytes("344a033005300021983610cc4d08600409c0202810"), null, null)
        assertEquals("UE Capability Enquiry", enquiry.name)
        val tree = decoder.decode(enquiry)!!
        val requests = tree.find("ue-CapabilityRAT-RequestList")!!.children
        assertEquals(listOf("nr", "eutra"), requests.map { it.children.first { part -> part.name == "rat-Type" }.value })
        val filter = requests[0].children.first { it.name == "capabilityRequestFilter" }
        assertNull(filter.value)
        assertNotNull(filter.find("frequencyBandListFilter"))
        assertNotNull(filter.find("bandNR"))
        val later = tree.find("ue-CapabilityEnquiryExt")!!
        assertNull(later.value)
        assertNotNull(later.find("capabilityRequestFilterCommon"))
        val nr = AsnSchema.load(File("src/main/assets/asn1/nr-rrc.schema").inputStream())
        assertTrue(nr.types.containsAll(listOf("UE-CapabilityRequestFilterNR", "UE-CapabilityRequestFilterCommon", "UECapabilityEnquiry-v1560-IEs", "FreqBandList")))
        assertTrue("UECapabilityEnquiry" in AsnSchema.load(File("src/main/assets/asn1/lte-rrc.schema").inputStream()).types)
    }

    @Test
    fun aStringOf16KOctetsOrMoreComesInFragments() {
        // UE Capability Information with two containers: 16 384 octets of eutra-nr (one 16K fragment 0xC1 and an
        // empty rest 0x00), then two octets of nr, read from where the fragments end.
        val head = "0 0111 00 0 000 0 0010" + "0 110" + "11000001"
        val tail = "00000000" + "0 101" + "00000010" + "1010101111001101"
        fun plain(text: String) = text.filter { it == '0' || it == '1' }
        val content = ByteArray(16384) { (it * 7 + 1).toByte() }
        val bits = StringBuilder(plain(head))
        content.forEach { bits.append(String.format("%8s", Integer.toBinaryString(it.toInt() and 0xFF)).replace(' ', '0')) }
        bits.append(plain(tail))
        val pdu = ByteArray((bits.length + 7) / 8) { at -> bits.substring(at * 8, minOf(bits.length, at * 8 + 8)).padEnd(8, '0').toInt(2).toByte() }
        val containers = lte.decode("UL-DCCH-Message", pdu).find("ue-CapabilityRAT-ContainerList")!!.children
        assertEquals(listOf("eutra-nr", "nr"), containers.map { it.find("rat-Type")!!.value })
        assertEquals(AsnSchema.hex(content), containers[0].find("ueCapabilityRAT-Container")!!.value)
        assertEquals("abcd", containers[1].find("ueCapabilityRAT-Container")!!.value)
        // A fragment length must be 16K, 32K, 48K or 64K; anything else fails.
        val wrong = pdu.copyOf().also { it[2] = (it[2].toInt() and 0xF0 or 0x0C).toByte(); it[3] = (it[3].toInt() and 0x0F or 0x50).toByte() }
        assertThrows(AsnFailure::class.java) { lte.decode("UL-DCCH-Message", wrong) }
    }

    @Test
    fun aGuessedTypeMustFitToTheEnd() {
        val nr = AsnSchema.load(File("src/main/assets/asn1/nr-rrc.schema").inputStream())
        val bearers = bytes("14092917aec00c20")
        assertNotNull(nr.decodeExactly("RadioBearerConfig", bearers))
        assertNull(nr.decodeExactly("RRCReconfiguration", bearers))
        assertNull(nr.decodeExactly("CellGroupConfig", bearers))
        assertNull(nr.decodeExactly("RadioBearerConfig", bearers + 1))
    }

    @Test
    fun nasShowsItsHeadAndWhyItRefused() {
        val reject = Nas.lte(bytes("074b0f"))!!
        assertEquals("plain", reject.find("securityHeaderType")!!.value)
        assertEquals("0x4b", reject.find("messageType")!!.value)
        assertEquals("15 (no suitable cells in tracking area)", reject.find("emmCause")!!.value)
        // Integrity protected, not ciphered: the inner message is decoded.
        val wrapped = Nas.lte(bytes("17aabbccdd05075d020100"))!!
        assertEquals("aabbccdd", wrapped.find("messageAuthenticationCode")!!.value)
        assertEquals("0x5d", wrapped.find("message")!!.find("messageType")!!.value)
        // Ciphered: only the header.
        assertNotNull(Nas.lte(bytes("27aabbccdd05ffeeddcc"))!!.find("ciphered"))
        assertNull(Nas.lte(bytes("")))
    }
}
