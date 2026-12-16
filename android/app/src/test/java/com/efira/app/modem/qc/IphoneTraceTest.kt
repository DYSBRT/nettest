package com.efira.app.modem.qc

import com.efira.app.modem.CellRole
import com.efira.app.modem.LteCellId
import com.efira.app.modem.ModemProcessor
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.log.LogMeta
import com.efira.app.modem.log.ModemSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * An iPhone's baseband trace turned into a modem log. Real rounds: the first 3 s efira-qdss extracted from an iPhone
 * sysdiagnose (Telekom.de NSA, B3 + B3 + B20 with n78; signalling omitted from the file), plus its single
 * serving cell info log (B0C2), which came at the end.
 */
class IphoneTraceTest {
    private val lines = javaClass.getResourceAsStream("/modem/iphone/trace-rounds.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() }
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    @Test
    fun theServingCellInfoNamesTheCellAsTheIphonesFieldTestDid() {
        val payload = hexToBytes("03ad0114050000644b00006464002d9a01da0503000000060102010000")
        val (cell, named) = IphoneTrace.servingCellInfo(payload)!!
        assertEquals(LteCellId(1300, 429), cell)
        assertEquals(26881280L, named.cellId)
        assertEquals(1498, named.tac)
        assertEquals(NasPlmn("262", "01"), named.network)
        assertEquals(20.0, named.bandwidthMhz!!, 0.0)
        // Other versions aren't read: their fields may be elsewhere.
        assertNull(IphoneTrace.servingCellInfo(byteArrayOf(2) + payload.copyOfRange(1, payload.size)))
    }

    @Test
    fun theCellsAreTheDiagnosticsOwnWithTheIdentityTheTraceNamesLater() {
        val named = IphoneTrace.identities(lines)
        val first = lines.first { it.startsWith("S 1 ") }.split(' ', limit = 4)[3]
        val sim = IphoneTrace.sim(0, DiagStats.parse(JSONObject(first)), named)!!
        assertEquals(NetworkMode.NR_NSA, sim.mode)
        val primary = sim.primary!!
        assertEquals(Rat.LTE, primary.rat)
        assertEquals(1300, primary.arfcn)
        assertEquals(429, primary.pci)
        assertEquals(3, primary.band)
        // Identified by the B0C2 that came 14 s later: the same cell throughout.
        assertEquals(26881280L, primary.cellId)
        assertEquals(1498, primary.tac)
        assertEquals("262", primary.mcc)
        assertEquals("01", primary.mnc)
        assertEquals(20_000, primary.bandwidthKhz)
        val leg = sim.secondary.single { it.rat == Rat.NR }
        assertEquals(641760, leg.arfcn)
        assertEquals(748, leg.pci)
        assertEquals(78, leg.band)
        assertEquals(90_000, leg.bandwidthKhz)
        assertTrue(sim.secondary.any { it.rat == Rat.LTE && it.arfcn == 1444 && it.pci == 386 })
        assertTrue(sim.neighbours.any { it.rat == Rat.NR })
        assertTrue(sim.neighbours.any { it.rat == Rat.LTE && it.pci == 369 })
        // SIM 2 had no carrier: no SIM.
        val second = lines.first { it.startsWith("S 2 ") }.split(' ', limit = 4)[3]
        assertNull(IphoneTrace.sim(1, DiagStats.parse(JSONObject(second)), named))
    }

    @Test
    fun theLogReadsBackWithTheCarriersAndTheirWidths() {
        val file = File(Files.createTempDirectory("iphone").toFile().apply { deleteOnExit() }, "iphone.mlog")
        val meta = LogMeta(1796737913000L, "", "Apple iPhone 17 Pro Max", 0, "GMT+01:00", chip = "Qualcomm (M25)", baseband = "2.20.04")
        assertEquals(3, IphoneTrace.write(lines, file, meta, ModemProcessor(decoder)))
        val loaded = ModemSession.load(file, decoder)
        val reading = loaded.view(1796737914000L).reading as Reading.Cells
        val sim = reading.snapshot.sims.single()
        assertEquals(0, sim.slot)
        assertEquals(CellRole.PRIMARY, sim.cells.first().role)
        // The statistics carry the PCell's width too (the helper names none without B184), for the CA matrix.
        val pcell = sim.diag!!.carriers.first { it.slot == 0 }
        assertEquals(20.0, pcell.bandwidthMhz!!, 0.0)
        assertEquals(3, sim.diag!!.carriers.size)
    }

    @Test
    fun aTracksFixesAreTheLogsPlacesOverItsReadingsOnly() {
        // GPX fixes (P lines): the last one before the first reading and those up to the last reading become the log's
        // places; an older one, one from the morning, one off the Earth, one at 0, 0 (a tracker without a fix) and one
        // after the last reading don't.
        val file = File(Files.createTempDirectory("iphone").toFile().apply { deleteOnExit() }, "iphone.mlog")
        val meta = LogMeta(1796737913000L, "", "Apple iPhone 17 Pro Max", 0, "GMT+01:00", chip = "Qualcomm (M25)", baseband = "2.20.04")
        val fixes = listOf(
            "P 1796700000000 50.1 8.6",
            "P 1796737900000 50.110000 8.680000",
            "P 1796737912000 50.110100 8.680200",
            "P 1796737914500 50.110200 8.680400",
            "P 1796737915000 95.0 8.68",
            "P 1796737914800 0 0",
            "P 1796737930000 50.110300 8.680600",
        )
        assertEquals(null, IphoneTrace.place("P 1796737915000 95.0 8.68"))
        IphoneTrace.write(lines + fixes, file, meta, ModemProcessor(decoder))
        val places = ModemSession.load(file, decoder).placesUpTo()
        assertEquals(listOf(1796737912000L, 1796737914500L), places.map { it.at })
        assertEquals(50.1102, places.last().value.lat, 1e-9)
        assertEquals(8.6804, places.last().value.lon, 1e-9)
    }

    @Test
    fun theSystemLogsQmiNamesTheWidthsATraceOfSecondsLeavesOut() {
        // A trace with neither B0C2 nor SIB1 gives its carriers no widths. Apple's
        // 0x5556 in the system log gives them: PCell 100 RBs, the two SCells 50 each.
        val qmi = javaClass.getResourceAsStream("/modem/iphone/qmi-rounds.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() }
        val named = IphoneTrace.identities(qmi)
        assertEquals(20.0, named[LteCellId(1300, 429)]!!.bandwidthMhz!!, 0.0)
        assertEquals(26881280L, named[LteCellId(1300, 429)]!!.cellId)
        assertEquals(NasPlmn("262", "01"), named[LteCellId(1300, 429)]!!.network)
        assertEquals(10.0, named[LteCellId(1444, 386)]!!.bandwidthMhz!!, 0.0)
        assertEquals(10.0, named[LteCellId(6400, 55)]!!.bandwidthMhz!!, 0.0)
        val stats = JSONObject(IphoneTrace.withWidths(
            """{"carriers":[{"slot":0,"earfcn":1300,"pci":429},{"slot":1,"earfcn":1444,"pci":386}],"nr":[{"cc":0,"pci":748,"arfcn":641760,"bw":90}]}""",
            named,
        ))
        assertEquals(20.0, stats.getJSONArray("carriers").getJSONObject(0).getDouble("bw"), 0.0)
        assertEquals(10.0, stats.getJSONArray("carriers").getJSONObject(1).getDouble("bw"), 0.0)
        // 641760 is both n77 and n78: n78 on a German network (262).
        assertEquals(78, stats.getJSONArray("nr").getJSONObject(0).getInt("band"))
    }

    @Test
    fun anSaTraceNamesItsCellByTheSystemLogsQmi() {
        // From the SA archive: the modem's n1 cell with its levels; network, TAC and identity from the system log.
        val sa = javaClass.getResourceAsStream("/modem/iphone/sa.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() }
        val nrNamed = IphoneTrace.nrIdentities(sa)
        val round = sa.first { it.startsWith("S ") }.split(' ', limit = 4)[3]
        val sim = IphoneTrace.sim(0, DiagStats.parse(JSONObject(IphoneTrace.withWidths(round, emptyMap(), nrNamed))), emptyMap(), nrNamed)!!
        assertEquals(NetworkMode.NR_SA, sim.mode)
        val cell = sim.primary!!
        assertEquals(Rat.NR, cell.rat)
        assertEquals(431070, cell.arfcn)
        assertEquals(85, cell.pci)
        assertEquals(1, cell.band)
        assertEquals(20_000, cell.bandwidthKhz)
        assertEquals(31021, cell.tac)
        assertEquals(21252260864L, cell.cellId)
        assertEquals("262", cell.mcc)
        assertEquals("01", cell.mnc)
        assertEquals(-100.5, cell.rsrp!!, 0.0)
    }

    @Test
    fun iosSipDumpIsReadAsTheModemsSipLog() {
        // A T line: an INVITE sent by iOS's IMS (dump lines joined by CRLF), as the modem's 0x156E version 1.
        val text = "INVITE sip:0800@ims.example.org;user=phone SIP/2.0\r\nCall-ID: abc@example\r\nCSeq: 1 INVITE\r\n\r\n" +
            "v=0\r\nm=audio 50000 RTP/AVP 104\r\na=rtpmap:104 AMR-WB/16000"
        val hex = text.toByteArray().joinToString("") { "%02x".format(it) }
        val raw = IphoneTrace.sip("T 1 1796760058544 1 $hex", 7L)!!
        assertEquals(L3.IMS_SIP, raw.code)
        assertEquals(1796760058544L, raw.at)
        val message = L3.parse(raw.number, raw.at, raw.sim, raw.code, raw.payload)!!
        assertEquals("INVITE", message.name)
        assertEquals(true, message.uplink)
        assertEquals(text, String(message.pdu))
        // Towards the phone, and a line that isn't a SIP message.
        assertEquals(false, L3.parse(7L, 1L, 1, L3.IMS_SIP, IphoneTrace.sip("T 1 5 0 $hex", 7L)!!.payload)!!.uplink)
        assertNull(IphoneTrace.sip("T 1 0 1 $hex", 7L))
        assertNull(IphoneTrace.sip("T 3 5 1 $hex", 7L))
    }

    @Test
    fun gluedArchivesHaveATraceWindowEachAndQmiBetweenThem() {
        // Two sysdiagnoses an hour apart: two windows. A QMI reading between them stays; one inside a window goes.
        val windows = IphoneTrace.windows(listOf(1_000L, 2_000L, 3_000L, 3_601_000L, 3_602_000L))
        assertEquals(listOf(1_000L..3_000L, 3_601_000L..3_602_000L), windows)
        assertEquals(emptyList<LongRange>(), IphoneTrace.windows(emptyList()))
    }

    @Test
    fun theSystemLogsQmiReadsBeforeTheTraceWithoutTheModemsFigures() {
        // The QMI of 14:46:54 and 14:47:00 (IphoneQmiTest's), then the trace of 14:51:53: five readings in time order.
        val qmi = javaClass.getResourceAsStream("/modem/iphone/qmi-rounds.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() }
        val file = File(Files.createTempDirectory("iphone").toFile().apply { deleteOnExit() }, "both.mlog")
        val meta = LogMeta(1796737614220L, "", "Apple iPhone 17 Pro Max", 0, "GMT+01:00")
        assertEquals(5, IphoneTrace.write(qmi + lines, file, meta, ModemProcessor(decoder)))
        val loaded = ModemSession.load(file, decoder)
        val early = (loaded.view(1796737614999L).reading as Reading.Cells).snapshot.sims.single()
        assertEquals(1300, early.primary!!.arfcn)
        assertEquals(26881280L, early.primary!!.cellId)
        assertNull(early.diag)
        val traced = (loaded.view(1796737914000L).reading as Reading.Cells).snapshot.sims.single()
        assertEquals(3, traced.diag!!.carriers.size)
    }
}
