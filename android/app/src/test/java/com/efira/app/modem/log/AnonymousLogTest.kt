package com.efira.app.modem.log

import com.efira.app.modem.CellRole
import com.efira.app.modem.NciSplit
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.RadioSnapshot
import com.efira.app.modem.Rat
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import com.efira.app.modem.qc.DiagCarrier
import com.efira.app.modem.qc.DiagGprs
import com.efira.app.modem.qc.DiagGsm
import com.efira.app.modem.qc.DiagLteNeighbour
import com.efira.app.modem.qc.DiagNrCarrier
import com.efira.app.modem.qc.DiagNrNeighbour
import com.efira.app.modem.qc.DebugCarrier
import com.efira.app.modem.qc.DebugDrx
import com.efira.app.modem.qc.DebugIms
import com.efira.app.modem.qc.DiagStats
import com.efira.app.modem.qc.ModemDebug
import com.efira.app.modem.qc.L3
import com.efira.app.modem.qc.L3Message
import com.efira.app.modem.qc.QcDecode
import com.efira.app.modem.qc.QcLogRaw
import com.efira.app.modem.qc.ShellLogs
import com.efira.app.modem.qc.toJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** AnonymousLog: what the anonymous copy of a log keeps and what it must drop. Made-up data. */
class AnonymousLogTest {
    private val folder = Files.createTempDirectory("anonymous-log").toFile().apply { deleteOnExit() }
    private val stats = """{"ms":1000,"carriers":[{"slot":0,"earfcn":1300,"pci":429,"band":3,"bw":20.0,"rsrp":-97.5,"sinr":12.25,"tb":40,"mbps":12.5,"rank":2,"mod":"64QAM"}],""" +
        """"nr":[{"cc":0,"pcell":true,"pci":748,"arfcn":641760,"tb":10,"mbps":30.0,"ul_mbps":4.0,"ul_bler":10.0,"rsrp":-111.2}],"nr_nb":[[641760,235,3,-117.1,-12.4]],"lte_nb":[[3050,146,-119.0,-12.0,2.0]]}"""

    private fun lte(enb: Int, sector: Int, pci: Int, tac: Int = 1498, role: CellRole = CellRole.PRIMARY) = RadioCell(
        rat = Rat.LTE, role = role, mcc = "262", mnc = "01", tac = tac, cellId = enb * 256L + sector, pci = pci, arfcn = 1300, band = 3, bandwidthKhz = 20_000,
        rsrp = -97.0, rsrq = -11.0, sinr = 12.5, cqi = 11, timingAdvance = 7,
    )

    private fun reading(at: Long, vararg cells: RadioCell, carrier: String = "Mum's SIM") = CellsRecord(
        RadioSnapshot(SourceKind.SHANNON, at, listOf(SimRadio(17, 0, carrier, NetworkMode.LTE, cells.toList(), limited = true))), mapOf(0 to stats),
    ).let { CellsRecord(it.snapshot.withStats(it.stats), it.stats) }

    private fun log(vararg records: LogRecord): File = File(folder, "Home, Example Street.mlog").also { file ->
        LogWriter(file, LogMeta(1_780_000_000_000, "test", "Maker Model", 37, "Europe/Berlin", chip = "Chip")).use { writer ->
            val builder = ChunkBuilder()
            records.forEach(builder::add)
            writer.seal(builder.seal()!!.pack())
        }
    }

    private fun copy(source: File, random: Random = Random(7)): Pair<OpenedLog, List<LogRecord>> {
        val target = File(folder, "copy-${random.nextInt()}.mlog")
        AnonymousLog.make(source, target, RrcMaskTest.decoder, random)
        val opened = LogFormat.open(target)
        return opened to opened.chunks.flatMap { LogFormat.records(target, it) }
    }

    private val at = 1_780_000_000_000

    @Test
    fun onlyWhatIsKnownToBeSafeGoesIn() {
        val source = log(
            PlaceRecord(at, 52.5200066, 13.4049540),
            reading(at + 500, lte(105005, 0, 429), lte(105006, 1, 55, role = CellRole.NEIGHBOUR)),
            SignalRecord(QcLogRaw(1, at + 600, 1, L3.LTE_RRC, ByteArray(40) { it.toByte() })),
            RawsRecord(at + 700, "1.0", "{}", listOf(RawLog(0xB0C0, 1, listOf(RawPacket(at, 1, 4, byteArrayOf(1, 2, 3, 4)))))),
            AppRecord(at + 800, -1, "could not read /sdcard/home"),
            AppRecord(at + 900, 0, "Http_Get_Start: https://my.server/file"),
            NoteRecord(at + 1_000, 0, "Cell lock 1300/429, 1300/55 — no answer"),
            NoteRecord(at + 1_100, 0, "UE capability file my home.bin: on"),
        )
        val (opened, records) = copy(source)
        assertEquals(listOf("CellsRecord", "AppRecord", "NoteRecord"), records.map { it.javaClass.simpleName })
        assertEquals("Http_Get_Start", (records[1] as AppRecord).text)
        assertTrue(opened.meta.anonymous)
        assertEquals("UTC", opened.meta.zone)
        assertEquals("Maker Model", opened.meta.device)
        // Dates are shifted; intervals between records are kept.
        assertEquals(AnonymousLog.BEGINNING, opened.meta.startedAt)
        assertEquals(AnonymousLog.BEGINNING + 500, records[0].at)
        assertEquals(400L, records[1].at - records[0].at)
        // The lock note names the cells' new PCIs and drops the failure reason.
        val (first, second) = (records[0] as CellsRecord).snapshot.sims.single().cells
        assertEquals("Cell lock 1300/${first.pci}, 1300/${second.pci}", (records[2] as NoteRecord).text)
    }

    /** A Shannon LTE RRC item: channel, direction, length, message (and any trailing bytes). */
    private fun shannon(at: Long, channel: Int, up: Boolean, pdu: ByteArray, after: ByteArray = ByteArray(0)) =
        SignalRecord(QcLogRaw(3, at, 1, 0x6252, byteArrayOf(channel.toByte(), if (up) 1 else 0, pdu.size.toByte(), 0) + pdu + after))

    /** A Snapdragon LTE RRC log: a version 27 header with [pci], [earfcn] and other fields, then the message. */
    private fun snapdragon(at: Long, pci: Int, earfcn: Int, pdu: ByteArray): SignalRecord {
        fun u16(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte())
        val head = byteArrayOf(0x1b, 0x10, 0x10, 0x0f, 0x71, 0x72) + u16(pci) + u16(earfcn) + u16(0) + byteArrayOf(0x73, 0x74, 9, 0x75, 0x76, 0x77, 0x78) + u16(pdu.size)
        return SignalRecord(QcLogRaw(4, at, 1, L3.LTE_RRC, head + pdu))
    }

    @Test
    fun rrcMessagesStayUnderABareHeader() {
        val nas = byteArrayOf(0x27, 1, 2, 3, 4, 5, 6, 7)
        val source = log(
            shannon(at - 60_000, 1, up = false, RrcMaskTest.paging(0x60, 0xD61E2AE9)),
            reading(at, lte(105005, 2, 429)),
            shannon(at + 100, 4, up = true, RrcMaskTest.report(429, 105005 * 256L + 2, 1498), after = byteArrayOf(9, 9, 9)),
            snapdragon(at + 200, 429, 1300, RrcMaskTest.transfer(nas)),
            SignalRecord(QcLogRaw(5, at + 300, 1, L3.LTE_EMM_IN, byteArrayOf(1, 2, 3, 4) + nas)),
            // One that does not decode, and an Android event.
            shannon(at + 400, 4, up = false, RrcMaskTest.transfer(nas).copyOf(5)),
            SignalRecord(QcLogRaw(6, at + 500, 1, ShellLogs.CODE_EVENT, "{}".toByteArray())),
        )
        val (opened, records) = copy(source)
        assertEquals(listOf("SignalRecord", "CellsRecord", "SignalRecord", "SignalRecord", "SignalRecord"), records.map { it.javaClass.simpleName })
        // Time starts at the message that precedes the readings.
        assertEquals(listOf(0L, 60_000L, 60_100L, 60_200L, 60_300L), records.map { it.at - AnonymousLog.BEGINNING })
        assertEquals(AnonymousLog.BEGINNING + 60_000, opened.meta.startedAt)
        val cell = (records[1] as CellsRecord).snapshot.sims.single().cells.single()
        val (report, transfer, emm) = records.takeLast(3).map { QcDecode.log((it as SignalRecord).raw) as L3Message }
        val tree = RrcMaskTest.decoder.decode(report)!!
        with(RrcMaskTest) {
            assertEquals(cell.pci.toString(), tree.find("physCellId")!!.value)
            assertEquals(cell.cellId, tree.find("cellIdentity")!!.number())
            assertEquals(cell.tac!!.toLong(), tree.find("trackingAreaCode")!!.number())
        }
        // Trailing bytes are dropped, and the header keeps only what decoding needs.
        assertEquals(4 + report.pdu.size, (records[2] as SignalRecord).raw.payload.size)
        assertEquals(cell.pci, transfer.pci)
        assertEquals(1300, transfer.arfcn)
        assertEquals("DL Information Transfer", transfer.name)
        // A ciphered NAS message keeps its header and is zero-filled to its length.
        assertTrue(emm.pdu.contentEquals(byteArrayOf(0x27, 0, 0, 0, 0, 5, 0, 0)))
        val payload = (records[3] as SignalRecord).raw.payload
        for (byte in 0x71..0x78) assertFalse(byte.toByte() in payload)
    }

    @Test
    fun aSnapdragons5gNasReadsAndNamesNobody() {
        fun nas(after: Long, code: Int, hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            .let { SignalRecord(QcLogRaw(after, at + after, 1, code, byteArrayOf(1, 0, 0, 0, 15, 4, 0) + it)) }
        val source = log(
            reading(at, lte(105005, 2, 429)),
            nas(100, L3.NR_MM_OUT, "7e 00 4c 10 00 07 f4 6120 c602f1c7"),
            nas(200, L3.NR_MM_IN, "7e 00 42 01 01 77 00 0b f2 62f220 ea 6120 c602f1c7 54 07 00 62f220 001234"),
            nas(300, L3.NR_SM_IN, "2e 01 01 c2 11 0006 01 0003 310101 06 06 0032 06 0020 29 05 01 0a0b0c0d"),
        )
        val raws = copy(source).second.drop(1).map { (it as SignalRecord).raw }
        val messages = raws.map { QcDecode.log(it) as L3Message }
        assertEquals(listOf("Service Request", "Registration Accept", "PDU Session Establishment Accept"), messages.map { it.name })
        val (service, accept, session) = messages.map { RrcMaskTest.decoder.decode(it)!! }
        with(RrcMaskTest) {
            assertEquals(accept.find("guti")!!.find("tmsi")!!.value, service.find("sTmsi")!!.find("tmsi")!!.value)
            assertNotEquals("c602f1c7", service.find("sTmsi")!!.find("tmsi")!!.value)
            assertEquals("0.0.0.0", session.find("ipv4")!!.value)
        }
        // The header unchanged, the message at its original length.
        assertEquals(listOf(13, 28, 27), messages.map { it.pdu.size })
        for (raw in raws) assertTrue(raw.payload.copyOf(7).contentEquals(byteArrayOf(1, 0, 0, 0, 15, 4, 0)))
    }

    @Test
    fun the3gBroadcastNamesTheCellTheReadingsDo() {
        fun block(number: Int, pdu: ByteArray) = SignalRecord(QcLogRaw(8, at + 100, 1, L3.WCDMA_RRC_LOG, byteArrayOf(0x89.toByte(), 7, (pdu.size + 1).toByte(), 0, 0x9C.toByte(), 0x29, 100, 0, number.toByte()) + pdu))
        // SysInfoType3: RNC 0x2AF, C-ID 0x37BD; SysInfoType1: LAC 0x1234.
        val cell = 0x2AF37BDL
        val third = byteArrayOf(0x0A, 0xBC.toByte(), 0xDE.toByte(), 0xF4.toByte()) + ByteArray(20)
        val first = byteArrayOf(0x04, 0x48, 0xD0.toByte()) + ByteArray(20)
        val records = copy(log(
            reading(at, RadioCell(rat = Rat.WCDMA, role = CellRole.PRIMARY, mcc = "262", mnc = "01", tac = 0x1234, cellId = cell, pci = 100, arfcn = 10652)), block(3, third), block(1, first),
        )).second
        val serving = (records[0] as CellsRecord).snapshot.sims.single().cells.single()
        assertNotEquals(cell, serving.cellId)
        val messages = records.drop(1).map { QcDecode.log((it as SignalRecord).raw) as L3Message }
        assertEquals(listOf("SysInfoType 3", "SysInfoType 1"), messages.map { it.name })
        with(RrcMaskTest) {
            assertEquals(serving.cellId, decoder.decode(messages[0])!!.find("cellIdentity")!!.number())
            assertEquals(serving.tac.toString(), decoder.decode(messages[1])!!.find("cn-CommonGSM-MAP-NAS-SysInfo")!!.find("lac")!!.value)
        }
        assertEquals(listOf(serving.pci, 10652), listOf(messages[0].pci, messages[0].arfcn))
    }

    @Test
    fun the2gMessagesComeUnderTheirHeads() {
        fun shared(kind: Int, body: String) = body.chunked(2).map { it.toInt(16).toByte() }.toByteArray().let { SignalRecord(QcLogRaw(9, at + 100, 1, 0x6103, byteArrayOf(kind.toByte(), 1, 2, it.size.toByte(), 0) + it)) }
        val records = copy(log(
            reading(at, RadioCell(rat = Rat.GSM, role = CellRole.PRIMARY, mcc = "262", mnc = "01", tac = 0x3727, cellId = 0xCCAD, pci = 29, arfcn = 24)),
            shared(0x20, "49061bccad62f2103727c8001e556544a400004e252b2b"), shared(0x21, "47942b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b"), shared(0x01, "050462f220"),
        )).second
        val serving = (records[0] as CellsRecord).snapshot.sims.single().cells.single()
        val messages = records.drop(1).map { QcDecode.log((it as SignalRecord).raw) as L3Message }
        assertEquals(listOf("System Information Type 3", "Packet Downlink Dummy Control Block", "Location Updating Reject"), messages.map { it.name })
        with(RrcMaskTest) {
            val broadcast = decoder.decode(messages[0])!!
            assertEquals(serving.cellId.toString(), broadcast.find("cellIdentity")!!.value)
            assertEquals("262-01 LAC ${serving.tac}", broadcast.find("locationAreaIdentification")!!.value)
        }
    }

    @Test
    fun aMessageWithACellsNumberAnywhereInItStaysOut() {
        val message = shannon(at + 100, 4, up = true, RrcMaskTest.report(429, 105005 * 256L + 2, 1498))
        val kept = (copy(log(reading(at, lte(105005, 2, 429)), message)).second[1] as SignalRecord).raw.payload
        // A cell whose identity matches the first 28 bits kept from the message: the message is dropped.
        val unlucky = Octets.get(kept, 0, 28)
        val log = log(reading(at, lte(105005, 2, 429), lte((unlucky shr 8).toInt(), (unlucky and 0xFF).toInt(), 55)), message)
        assertEquals(listOf("CellsRecord"), copy(log).second.map { it.javaClass.simpleName })
    }

    /** A Snapdragon 5G NAS message ([hex]) [after] ms after the start. */
    private fun nas(after: Long, code: Int, hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        .let { SignalRecord(QcLogRaw(after, at + after, 1, code, byteArrayOf(1, 0, 0, 0, 15, 4, 0) + it)) }

    @Test
    fun aMessageWithThePhonesOwnNumbersAnywhereInItStaysOut() {
        val message = shannon(at + 100, 4, up = true, RrcMaskTest.report(429, 105005 * 256L + 2, 1498))
        val kept = (copy(log(reading(at, lte(105005, 2, 429)), message)).second[1] as SignalRecord).raw.payload
        // 32 bits kept from the message happen to equal the UE's TMSI (from a 5G GUTI) or its session's address.
        val unlucky = "%08x".format(Octets.get(kept, 0, 32))
        val accept = nas(200, L3.NR_MM_IN, "7e 00 42 01 01 77 00 0b f2 62f220 ea 6120 $unlucky 54 07 00 62f220 001234")
        val session = nas(200, L3.NR_SM_IN, "2e 01 01 c2 11 0006 01 0003 310101 06 06 0032 06 0020 29 05 01 $unlucky")
        for (own in listOf(accept, session)) {
            assertEquals(listOf("CellsRecord", "SignalRecord"), copy(log(reading(at, lte(105005, 2, 429)), message, own)).second.map { it.javaClass.simpleName })
        }
        // With other numbers the message stays.
        val other = nas(200, L3.NR_MM_IN, "7e 00 42 01 01 77 00 0b f2 62f220 ea 6120 c602f1c7 54 07 00 62f220 001234")
        assertEquals(3, copy(log(reading(at, lte(105005, 2, 429)), message, other)).second.size)
    }

    @Test
    fun thePhonesNumbersAreLookedForAsMessagesWriteThem() {
        fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val scan = BitScan(KnownIds().apply { identity("262019876543210") }.patterns(emptySet()))
        // NAS BCD (first digit beside the type), ASN.1 digits (four bits each, any bit offset), a SUCI's own part.
        assertTrue(scan.finds(bytes("17 08 29 26 10 89 67 45 23 01")))
        assertTrue(scan.finds(bytes("a0 26 20 19 87 65 43 21 0c")))
        assertTrue(scan.finds(bytes("01 62 f2 10 f0 ff 00 00 89 67 45 23 01")))
        // Zeroed, or a different number.
        assertFalse(scan.finds(bytes("17 08 09 00 00 00 00 00 00 00")))
        assertFalse(scan.finds(bytes("17 08 29 26 10 89 67 45 23 02")))
        // Too short to identify anyone.
        assertTrue(KnownIds().apply { identity("12345678") }.patterns(emptySet()).isEmpty())
        // An address the network gives every UE (::2) identifies nobody and would match the end of any zeroed field.
        assertTrue(KnownIds().apply { address(bytes("0000000000000002")) }.patterns(emptySet()).isEmpty())
        assertEquals(setOf(64), KnownIds().apply { address(bytes("2a1b3c4d5e6f7081")) }.patterns(emptySet()).keys)
    }

    /** Android-only cell figures go into the copy too: timing advance in µs and the SINR-reported flag. */
    @Test
    fun aCellReadWithoutTheModemKeepsItsOwnFigures() {
        val cell = lte(105005, 0, 429).copy(timingAdvance = null, timingAdvanceUs = 31, sinrReported = true)
        val told = reading(at, cell).let { CellsRecord(it.snapshot.copy(sims = it.snapshot.sims.map { sim -> sim.copy(carriers = 3) }), it.stats) }
        val sim = (copy(log(told)).second.single() as CellsRecord).snapshot.sims.single()
        val copied = sim.cells.single()
        assertEquals(31, copied.timingAdvanceUs)
        assertTrue(copied.sinrReported)
        assertNull(copied.timingAdvance)
        assertEquals(3, sim.carriers)
    }

    @Test
    fun identitiesAreReplacedAndTheRestStays() {
        val source = log(reading(at, lte(105005, 0, 429)), reading(at + 1_000, lte(105005, 2, 55)), reading(at + 2_000, lte(1, 0, 429, tac = 1)))
        val sims = copy(source).second.map { (it as CellsRecord).snapshot.sims.single() }
        val (one, two, three) = sims.map { it.cells.single() }
        // Cells of one station stay together with their local cell numbers; a different station stays different.
        assertEquals(one.enb, two.enb)
        assertEquals(listOf(0, 2), listOf(one.localCell, two.localCell))
        assertNotEquals(one.enb, three.enb)
        assertEquals(one.pci, three.pci)
        assertNotEquals(one.tac, three.tac)
        // No issued number equals one from the log: neither the eNB nor the TAC.
        for (cell in listOf(one, two, three)) {
            assertFalse(cell.enb in listOf(105005, 1))
            assertFalse(cell.tac in listOf(1498, 1))
        }
        assertEquals("262-01", sims[0].carrier)
        assertEquals(1, sims[0].subscriptionId)
        assertTrue(sims[0].limited)
        val kept = lte(105005, 0, 429)
        assertEquals(kept.copy(tac = null, cellId = null, pci = null), one.copy(tac = null, cellId = null, pci = null))
        // The diagnostics name the cells the same way.
        val diag = sims[0].diag!!
        assertEquals(one.pci, diag.carriers.single().pci)
        assertEquals(-97.5, diag.carriers.single().rsrp!!, 0.0)
        assertNotNull(diag.nr.single())
    }

    @Test
    fun cellsOfOneGnbStayItsCells() {
        // Four 24-bit gNBs with two cells each: the gNB ID length shows in the NCIs themselves.
        val ncis = listOf(0x401231L, 0x401232L, 0x401235L, 0x40123EL).flatMap { gnb -> listOf(11L, 21L).map { (gnb shl 12) or it } }
        val source = log(reading(at, *Array(ncis.size) { RadioCell(rat = Rat.NR, role = CellRole.PRIMARY, mcc = "262", mnc = "02", cellId = ncis[it], pci = 100 + it) }))
        val cells = (copy(source).second.single() as CellsRecord).snapshot.sims.single().cells.map { it.cellId!! }
        for (bits in NciSplit.LENGTHS) {
            assertEquals(4, cells.map { NciSplit.gnb(it, bits) }.toSet().size)
            for (pair in cells.chunked(2)) assertEquals(1, pair.map { NciSplit.gnb(it, bits) }.toSet().size)
        }
    }

    @Test
    fun twoCopiesHaveNothingInCommon() {
        val source = log(reading(at, *Array(40) { lte(105000 + it, 0, it * 12) }))
        val codes = listOf(1, 2).map { seed -> (copy(source, Random(seed)).second.single() as CellsRecord).snapshot.sims.single().cells.map { it.pci } }
        assertNotEquals(codes[0], codes[1])
        assertEquals(40, codes[0].toSet().size)
    }

    @Test
    fun aCountThatHappensToBeACellGoesWithoutItsReadingsStatistics() {
        val count = 105005 * 256L
        val unlucky = reading(at, lte(105005, 0, 429)).let { record ->
            val json = stats.replace("\"tb\":40", "\"tb\":40,\"mods\":[$count,0,0,0]")
            CellsRecord(record.snapshot.withStats(mapOf(0 to json)), mapOf(0 to json))
        }
        val records = copy(log(unlucky, reading(at + 1_000, lte(105005, 0, 429)))).second
        assertNull((records[0] as CellsRecord).snapshot.sims.single().diag)
        assertNotNull((records[1] as CellsRecord).snapshot.sims.single().diag)
    }

    @Test
    fun statisticsComeBackAsTheyWere() {
        val parsed = DiagStats.parse(JSONObject(stats))
        val back = DiagStats.parse(JSONObject(parsed.toJson().toString()))
        assertEquals(parsed, back)
        assertEquals(3.6, back.nr.single().ulMacMbps!!, 1e-9)
    }

    /** Fields reach anonymous logs only by hand (AnonymousLog.cell, DiagStatsJson): note each new one here. */
    @Test
    fun everyFieldIsDecidedOn() {
        fun fields(type: Class<*>) = type.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.sorted().joinToString(" ")
        assertEquals("arfcn band bandwidthKhz beam cellId cqi csiRsrp csiRsrq csiSinr mcc mnc pci rat role rsrp rsrq rssi sinr sinrReported tac timingAdvance timingAdvanceUs", fields(RadioCell::class.java))
        assertEquals("carrier carriers cells diag egprs limited mode packet slot subscriptionId", fields(SimRadio::class.java))
        assertEquals(
            "callLink carriers debug gprs gsm lteDownCounted lteDownModsCounted lteLayers lteNeighbours lteTimingAdvance lteUpCounted lteUpModsCounted nr nrDownByCarrier nrLayers nrNeighbours nrPrachPower nrRatesByCarrier nrRrcState nrTimingAdvance nrUpByCarrier rtpDown rtpUp speech subscriptions wcdma windowMs",
            fields(DiagStats::class.java),
        )
        // callLink (RTCP round trip and RoHC rates of a call, efira-71; the RAT of its RTP, efira-81) identifies nothing:
        // written as is.
        assertEquals("access rohcDown rohcUp roundTripMs", fields(com.efira.app.modem.CallLink::class.java))
        // nrPrachPower (last preamble power, Qualcomm B884) identifies nothing: written as is.
        // subscriptions (helper logs by subscription and log code, efira-70) identify nothing: written as is.
        // nrUpByCarrier (Shannon uplink by carrier, helper v31) only says how the modem counted: written as is.
        // lteDownCounted, lteDownModsCounted, lteUpCounted, lteUpModsCounted (Shannon: was the LTE scheduler read) are
        // derived again from the raw items, not written.
        // 3G: UE transmit power, SIR, BLER, TPC commands and the last random access identify nothing: written as is.
        assertEquals("bler rachMaxPreambles rachMaxTxPower rachPowerOffset rachTxPower rrcState sir tpcDown txPower", fields(com.efira.app.modem.qc.DiagWcdma::class.java))
        assertEquals(
            "band bandwidthMhz bler cqi0 cqi1 cwMbps cwMcs cwModulation earfcn frameTiming layers mbps mcs mods modulation pathloss pci pmi prefixes rank ranks rbs reportedRank " +
                "rsPower rsrp rsrpRx rsrq rsrqRx rxAntennas sinr sinrRx slot state transmissionMode transportBlocks txAntennas ulAntennas ulBler ulConfigured ulEarfcn ulExtendedPrefix ulHopping " +
                "ulMbps ulMcs ulMods ulModulation ulPower ulPucch ulRbs",
            fields(DiagCarrier::class.java),
        )
        // bwp (a BWP id, 0–4) is written; bwps is not: the BWPs are derived again from the RRC, which the copy keeps
        // (RrcMask).
        assertEquals(
            "arfcn band bandwidthMhz beamSinr bler bwp bwps cc cqi csiPorts csiRsrp csiSinr csiSinrRx dlArfcn dlGrants dlMacMbps dlPhyMbps heldDlTpPrb heldUlTpPrb layers maxLayers mbps mcs mods modulation pcell pci pscell rbs ri " +
                "rsrp rsrpRx rsrq rxAntennas scg scsKhz sinr sinrRx ssb transportBlocks ulArfcn ulBler ulConfigured ulGrants ulHeadroom ulLayers ulMacMbps ulMaxPower ulMbps ulMcs ulMods ulModulation " +
                "ulPhyMbps ulPower ulPowerLimit ulPucch ulRbs ulSrs ulTxMode",
            fields(DiagNrCarrier::class.java),
        )
        // scg (an NR-DC secondary group carrier, efira-70) is written as is. pscell is not: it is derived from the RRC
        // (withPscell), which the copy keeps as RrcMask leaves it; ulConfigured too (withNrUplinks), ulMaxPower
        // (withNrMaxPower) and ulPowerLimit (withNrPowerLimit). heldDlTpPrb / heldUlTpPrb (withHeld) are not written
        // either: they are derived again from the log's readings.
        assertEquals("carriers drx ims paMode rfTemperature upBuffer", fields(ModemDebug::class.java))
        assertEquals(
            "antennas cc formats frequencyError levels snr timingError timingOffset",
            fields(DebugCarrier::class.java),
        )
        assertEquals("active awake inactivityMs longCycleMs onDurationMs retransmissionDown retransmissionUp shortCycleMs shortCycles", fields(DebugDrx::class.java))
        // The proxy's address is not written.
        assertEquals("leftSeconds proxy state", fields(DebugIms::class.java))
        assertEquals("earfcn pci rsrp rsrq sinr", fields(DiagLteNeighbour::class.java))
        assertEquals("arfcn beam pci rsrp rsrq sinr", fields(DiagNrNeighbour::class.java))
        assertEquals("channels ci dedicated reselection speech timingAdvance txDbm", fields(DiagGsm::class.java))
        assertEquals(
            "dlBlocks dlCodingScheme dlKbps dlRlcKbps dlTbf dlTimeslots llcBler llcRetx rlcRetx rxDbm timingAdvance txDbm ulBlocks ulCodingScheme ulKbps ulRlcKbps ulTbf ulTimeslots",
            fields(DiagGprs::class.java),
        )
    }
}
