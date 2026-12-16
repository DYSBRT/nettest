package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An X52's own data (RF card 627): the reply to the FTM command, its bus scan file and its RF device
 * report (whole, as written). Expected: 20 devices, transceiver SDR735 on QLink first, the chips in the modem's order.
 */
class RfFrontEndTest {
    private fun resource(name: String) = javaClass.getResourceAsStream("/modem/rffe/$name")!!.bufferedReader().readText().trim()

    /** Expected devices: manufacturer, part number (null: unnamed), revision, bus, USID. */
    private val shown = listOf(
        Row(0x217, "QET5100", 0x00, 0x23, 0x4),
        Row(0x217, "QET5100", 0x00, 0x21, 0x4),
        Row(0x217, "QLN5030/QDM3301:RLN5030", 0x00, 0x20, 0x2),
        Row(0x217, "QLN5030/QDM3301:RLN5030", 0x00, 0x22, 0x1),
        Row(0x134, null, 0x00, 0x23, 0x1),
        Row(0x1A5, null, 0x00, 0x23, 0xD),
        Row(0x217, "QDM2310:RSW8509/QDM2311:RSW8509", 0x01, 0x22, 0xB),
        Row(0x134, null, 0x02, 0x01, 0x7),
        Row(0x3C6, "QM56023", 0x00, 0x01, 0x6),
        Row(0x134, null, 0x02, 0x00, 0x7),
        Row(0x3C6, "QM56023", 0x00, 0x00, 0x6),
        Row(0x217, "QDM5577/QDM5579", 0x11, 0x20, 0xB),
        Row(0x217, "QDM5577/QDM5579", 0x11, 0x22, 0xE),
        Row(0x217, "QDM5577/QDM5579", 0x11, 0x22, 0x8),
        Row(0x217, null, 0x82, 0x21, 0xD),
        Row(0x217, null, 0x6E, 0x20, 0xF),
        Row(0x217, "QPA5580/QPA5581/QPA5590", 0x17, 0x21, 0xE),
        Row(0x3C6, "QM11033A", 0x00, 0x21, 0x3),
        Row(0x134, "QM12114:QPC8020", 0x00, 0x22, 0x6),
    )

    private data class Row(val maker: Int, val chip: String?, val revision: Int, val bus: Int, val usid: Int)

    @Test
    fun theModemListsItsFrontEnd() {
        val list = RfFrontEnds.fromModem(hexToBytes(resource("mi10tlite_ftm_1005.hex")))!!
        assertTrue(list.fromModem)
        assertEquals(627, list.card)
        assertNull(list.platform)
        assertNull(list.board)
        assertEquals(20, list.devices.size)
        val qlink = list.devices.first()
        assertTrue(qlink.qlink)
        assertEquals(0x00, qlink.bus)
        assertNull(qlink.usid)
        assertEquals(shown, list.devices.drop(1).map { Row(it.maker, it.chip, it.revision!!, it.bus, it.usid!!) })
        assertEquals("RF Micro", list.devices[5].makerName)
        assertEquals("Skyworks", list.devices[6].makerName)
        assertEquals("Qorvo", list.devices[9].makerName)
    }

    @Test
    fun theTransceiverIsNamedFromTheReport() {
        val names = RfFrontEnds.transceivers(resource("mi10tlite_rfdevice_report.txt"))
        // Only the "TRANSCEIVER" part: the ASM part after it lists GEN_ASM devices that aren't transceivers.
        assertEquals(listOf("SDR735"), names)
        val list = RfFrontEnds.named(RfFrontEnds.fromModem(hexToBytes(resource("mi10tlite_ftm_1005.hex")))!!, names)
        assertEquals("SDR735", list.devices.first().chip)
        assertEquals("Qualcomm", list.devices.first().makerName)
        assertEquals("QET5100", list.devices[1].chip)
    }

    @Test
    fun theScanFileGivesTheSameChips() {
        val list = RfFrontEnds.fromScan(hexToBytes(resource("mi10tlite_rffe_scan.hex")))!!
        assertFalse(list.fromModem)
        assertEquals(627, list.card)
        // The file has no QLink record: the same 19 chips without the transceiver, in the same order.
        assertEquals(shown, list.devices.map { Row(it.maker, it.chip, it.revision!!, it.bus, it.usid!!) })
    }

    @Test
    fun otherAnswersAreNotTakenForTheList() {
        // The modem doesn't know the command (0x13 and the packet echoed).
        assertNull(RfFrontEnds.fromModem(hexToBytes("134b0b1400ed03000000000000000000000000000000")))
        // Non-zero command status.
        assertNull(RfFrontEnds.fromModem(hexToBytes("4b0b1400ed0300000000017302020000000000000000000000")))
        // Too short for a 17-byte record.
        assertNull(RfFrontEnds.fromModem(hexToBytes("4b0b1400ed0300000000007302ffffff02" + "00".repeat(20))))
        assertNull(RfFrontEnds.fromScan(ByteArray(20)))
    }

    @Test
    fun aRecordOf18BytesHasOneMoreByteAfterTheRevision() {
        // One fake device in the longer layout: Skyworks SKY13550, rev 3, bus 1, USID 0xB.
        val record = "00" + "a501" + "d300" + "00" + "03" + "77" + "01" + "0b" + "ffff" + "01" + "0000000000"
        val list = RfFrontEnds.fromModem(hexToBytes("4b0b1400ed0300000000001e00000102" + "01" + record))!!
        assertEquals(30, list.card)
        assertEquals(1, list.platform)
        assertEquals(2, list.board)
        val chip = list.devices.single()
        assertEquals("SKY13550", chip.chip)
        assertEquals(3, chip.revision)
        assertEquals(1, chip.bus)
        assertEquals(0xB, chip.usid)
    }

    private fun report() = resource("mi10tlite_rfdevice_report.txt")

    @Test
    fun theReportSaysTheRfStartedAndWhatEachChipIsFor() {
        val report = RfFrontEnds.report(report())!!
        assertEquals(627, report.card)
        assertNull(report.mmWaveCard)
        assertTrue(report.toldStart)
        // "not supported" (RFC_API_ASDIV_CONFIG_INFO_PROCESS) and "RFC MMW Init Status: N/A" aren't failures.
        assertEquals(emptyList<String>(), report.failures)
        assertEquals(listOf("SDR735"), report.transceivers)
        // The three chips without a known part number on this phone.
        assertEquals(listOf("PA", "ASM"), report.roles(0x217, 0x01FD))
        assertEquals(listOf("LNA", "ASM", "XSW", "coupler"), report.roles(0x217, 0x025D))
        assertEquals(listOf("PA", "ASM", "coupler"), report.roles(0x134, 0x0043))
        assertEquals(listOf("PA", "ASM", "coupler"), report.roles(0x1A5, 0x00ED))
        assertEquals(listOf("PAPM"), report.roles(0x217, 0x0035))
        assertEquals(listOf("LNA", "ASM"), report.roles(0x217, 0x0257))
        assertEquals(listOf("XSW"), report.roles(0x3C6, 0x0029))
        assertEquals(emptyList<String>(), report.roles(0x217, 0x0FED))
    }

    @Test
    fun whatDidNotStartIsNamed() {
        val broken = report()
            .replace("RFC CMW Init Status:      RFC_INIT_STATUS_SUCCESS", "RFC CMW Init Status:      RFC_INIT_STATUS_FAILURE")
            .replace("RF QLink Init Success:  1", "RF QLink Init Success:  0")
            .replace("TI Success (ALL):           1", "TI Success (ALL):           0")
            .replace("TI Success (LTE):           1", "TI Success (LTE):           0")
            .replace("[20] RFC_API_CREATE_LTE_RFC                  RFC_API_PASS", "[20] RFC_API_CREATE_LTE_RFC                  RFC_API_FAIL")
            .replace("MMW RFC HWID:             -1", "MMW RFC HWID:             701")
        val report = RfFrontEnds.report(broken)!!
        assertEquals(listOf("RFC CMW Init Status: RFC_INIT_STATUS_FAILURE", "QLink", "LTE", "RFC_API_CREATE_LTE_RFC: RFC_API_FAIL"), report.failures)
        assertEquals(701, report.mmWaveCard)
    }

    @Test
    fun theReportStandsAloneWhereNoListCame() {
        val alone = RfFrontEnds.withReport(null, RfFrontEnds.report(report()))!!
        assertEquals(627, alone.card)
        assertTrue(alone.devices.isEmpty())
        assertNull(RfFrontEnds.withReport(null, null))
        assertNull(RfFrontEnds.report("not a report"))
        // With a list: the QLink device named from the report, which is attached.
        val list = RfFrontEnds.withReport(RfFrontEnds.fromModem(hexToBytes(resource("mi10tlite_ftm_1005.hex"))), RfFrontEnds.report(report()))!!
        assertEquals("SDR735", list.devices.first().chip)
        assertEquals(627, list.report?.card)
    }

    @Test
    fun theReportIsShownAsText() {
        // The modem writes some numbers as raw bytes: readable as text, those bytes shown as control pictures.
        val bytes = javaClass.getResourceAsStream("/modem/rffe/mi10tlite_rfdevice_report.txt")!!.readBytes()
        assertNull(com.efira.app.ui.modem.exactText(bytes))
        val shown = com.efira.app.ui.modem.readableText(bytes)!!
        assertTrue(shown.contains("Global RFC CA Enabled:      \u2401"))
        assertEquals(bytes.size, shown.length)
        // Binary stays binary.
        assertNull(com.efira.app.ui.modem.readableText(ByteArray(64) { (it % 7).toByte() }))
    }
}
