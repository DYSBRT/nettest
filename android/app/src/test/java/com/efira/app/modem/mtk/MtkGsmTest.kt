package com.efira.app.modem.mtk

import com.efira.app.modem.CellRole
import com.efira.app.modem.GsmBroadcastTracker
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.RadioSnapshot
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.qc.L3Message
import com.efira.app.modem.qc.QcLogRaw
import com.efira.app.modem.qc.hexToBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** Dimensity 8400 GSM (a GPRS transfer and a call on Telekom.de): RR and RLC/MAC over the air, engineering messages. */
class MtkGsmTest {
    private val lines = javaClass.getResourceAsStream("/mtk/dimensity8400_gsm.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }
    private val layout = MtkLayout.parse(javaClass.getResourceAsStream("/mtk/dimensity8400_gsm_layout.txt")!!.bufferedReader().readLines().asSequence())
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    private val messages: List<L3Message> = lines.filter { it.startsWith("OTA ") }.mapIndexed { k, line ->
        val (_, channel, hex) = line.split(' ')
        val id = MtkSignal.channel(channel.toInt(), null)!!
        MtkSignal.log(QcLogRaw(k.toLong(), 1_000L + k, 1, MtkSignal.OTA, MtkSignal.otaPayload(id, ByteArray(0), hexToBytes(hex))))!!
    }

    private val em = lines.filter { it.startsWith("EM ") }.map { hexToBytes(it.removePrefix("EM ")) }
    private fun em(number: Int, state: Int? = null, nth: Int = 0) =
        em.filter { MtkSignal.u32(it, 20).toInt() == number && (state == null || it[60].toInt() == state) }[nth].let { layout.message(number)!! to it }

    @Test
    fun overTheAir() {
        assertEquals(
            listOf(
                "RMAC false null Packet Uplink Ack/Nack", "RMAC true null EGPRS Packet Downlink Ack/Nack", "RR false BCCH System Information Type 13",
                "RR false BCCH System Information Type 3", "RR true RACH Channel Request", "RR false CCCH Immediate Assignment",
                "RR false SACCH System Information Type 5", "RR true SACCH Measurement Report", "RR false DCCH Ciphering Mode Command",
                "RR true DCCH Ciphering Mode Complete", "RR false DCCH Assignment Command",
            ).sorted(),
            messages.map { "${it.layer.label} ${it.uplink} ${it.channel} ${it.name}" }.sorted(),
        )
        // Each decodes as Qualcomm's do.
        for (message in messages) assertNotNull(message.name, decoder.decode(message))
        // SACCH system information without the pseudo length, as in Qualcomm's log.
        assertEquals(0x06, messages.single { it.name == "System Information Type 5" }.pdu[0].toInt())
    }

    @Test
    fun whatTheBroadcastAndTheTransferSay() {
        val broadcast = GsmBroadcastTracker()
        for (message in messages) broadcast.on(message)
        val heard = broadcast.snapshot()[0]!!
        val cell = heard.cells.values.single()
        assertEquals("24 4 true", "${cell.radioLinkTimeout} ${cell.rxLevAccessMin} ${cell.neci}")
        assertNotNull(heard.gprs)
        // The phone's Ack/Nack gives the downlink TFI.
        assertNotNull(heard.link?.dlTfi)
    }

    /**
     * The cell identity from RR ("GSM RR Location Area ID Info"). The logs have no such record, so this is a real
     * message header with the cell's values from SI 3, SI 6 and MM: 262-01, LAC 0x4914, CI 20254 (MM: 2 6 2 / 0 1 15 /
     * 49 14).
     */
    private fun lai(vararg body: Int): Pair<MtkLayout.Message, ByteArray> {
        val record = em(17143, state = 5).second.copyOfRange(0, 60) + ByteArray(24).also { b -> body.forEachIndexed { k, v -> b[k] = v.toByte() } }
        java.nio.ByteBuffer.wrap(record).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(20, 17141)
        return layout.message(17141)!! to record
    }

    @Test
    fun theCellsIdentityAsRrNamesIt() {
        val told = lai(2, 6, 2, 0, 1, 0x0F, 0x49, 0x14, 0x1E, 0x4F, 0, 1, 0, 0)
        assertEquals("262 01 18708 20254", MtkGsm.identity(told)!!.let { "${it.mcc} ${it.mnc} ${it.lac} ${it.cellId}" })
        // Three-digit MNC; null when the modem has nothing (0xFF).
        assertEquals("310 260", MtkGsm.identity(lai(3, 1, 0, 2, 6, 0, 0x12, 0x34, 1, 0))!!.let { "${it.mcc} ${it.mnc}" })
        assertNull(MtkGsm.identity(lai(*IntArray(10) { 0xFF })))
        // Applied to the cell, replacing Android's values.
        val primary = RadioCell(rat = Rat.GSM, role = CellRole.PRIMARY, mcc = "262", mnc = "01", tac = 1, cellId = 2, arfcn = 71, rssi = -61.0)
        val reading = Reading.Cells(RadioSnapshot(SourceKind.MEDIATEK, 0, listOf(SimRadio(1, 0, "SIM", NetworkMode.GSM, listOf(primary)))))
        val after = MediatekSource.withGsm(reading, mapOf(1 to mapOf(MtkGsm.MEASUREMENT to em(17143, state = 5), MtkGsm.LAI to told)))
        assertEquals("262-01 18708 20254", after.snapshot.sims[0].primary!!.let { "${it.mcc}-${it.mnc} ${it.tac} ${it.cellId}" })
    }

    @Test
    fun measuredInATransfer() {
        val told = MtkGsm.read(em(17143, state = 5), null)!!
        assertEquals("71 62 -56.75", "${told.arfcn} ${told.bsic} ${told.rxDbm}")
        // Serving cell C1/C2 first, then neighbours that have them; −250 dBm is the modem's "not measured".
        assertEquals(
            "[[71,53,197,197],[74,48,176,152],[51,41,149,125],[69,26,89,65],[67,24,81,57],[61,22,70,46],[65,13,37,13]]",
            told.gsm.getJSONArray("resel").toString(),
        )
        assertEquals("74/5 51/57 69/6 67/30 61/19 65/56 58/17", told.neighbours.joinToString(" ") { "${it.arfcn}/${it.pci}" })
        assertEquals(1, told.gsm.getInt("ta"))
        assertEquals(13, told.gsm.getInt("tx"))
        assertNull(told.gsm.optJSONObject("ded"))
    }

    @Test
    fun measuredInACall() {
        val told = MtkGsm.read(em(17143, state = 6, nth = 1), em(17142))!!
        val stats = com.efira.app.modem.qc.DiagStats.parse(org.json.JSONObject().put("ms", 1000).put("carriers", org.json.JSONArray()).put("gsm", told.gsm))
        val gsm = stats.gsm!!
        val channel = gsm.dedicated!!
        assertEquals("52 52 0 0 0 8 24", "${channel.rxLevFull} ${channel.rxLevSub} ${channel.rxQualFull} ${channel.rxQualSub} ${channel.timingAdvance} ${channel.txLevel} ${channel.radioLinkCounter}")
        assertEquals("25.0 27", "${gsm.ci} ${gsm.txDbm}")
        // C1 and C2 are meaningless in a call.
        assertEquals(emptyList<Any>(), gsm.reselection)
    }

    @Test
    fun besideAndroidsCells() {
        val primary = RadioCell(rat = Rat.GSM, role = CellRole.PRIMARY, arfcn = 71, rssi = -61.0)
        val known = RadioCell(rat = Rat.GSM, role = CellRole.NEIGHBOUR, arfcn = 74, rssi = -70.0)
        val unheard = RadioCell(rat = Rat.GSM, role = CellRole.NEIGHBOUR, arfcn = 99, rssi = -95.0)
        val sim = SimRadio(1, 0, "SIM", NetworkMode.GSM, listOf(primary, known, unheard))
        val reading = Reading.Cells(RadioSnapshot(SourceKind.MEDIATEK, 0, listOf(sim)))
        val call = MtkCall().also { it.speech(layout.message(17511)!!, speech(32, 34, 1)) }
        val after = MediatekSource.withGsm(reading, mapOf(1 to mapOf(MtkGsm.MEASUREMENT to em(17143, state = 5))), mapOf(1 to call))
        val cells = after.snapshot.sims[0].cells
        assertEquals("PRIMARY 71 62 -56.75", cells[0].let { "${it.role} ${it.arfcn} ${it.pci} ${it.rssi}" })
        // Neighbours come from the modem: Android's 74 gets the modem's level and BSIC; 99 (not measured) is dropped.
        assertEquals(7, cells.count { it.role == CellRole.NEIGHBOUR })
        assertEquals("5 -62.0", cells.single { it.arfcn == 74 }.let { "${it.pci} ${it.rssi}" })
        assertEquals(0, cells.count { it.arfcn == 99 })
        // A 2G call's codec comes from the speech frames alone.
        assertEquals("AMR-WB 12.65 AMR-WB 6.60", after.snapshot.sims[0].diag!!.speech!!.let { "${it.down} ${it.up}" })
        assertEquals(setOf(0), after.stats.keys)
        // A report for another cell (Android has moved on) is ignored.
        val moved = Reading.Cells(RadioSnapshot(SourceKind.MEDIATEK, 0, listOf(sim.copy(cells = listOf(primary.copy(arfcn = 80))))))
        assertNull(MediatekSource.withGsm(moved, mapOf(1 to mapOf(MtkGsm.MEASUREMENT to em(17143, state = 5)))).snapshot.sims[0].diag)
    }

    /** A Dimensity speech codec message (UL, DL, network at bytes 60–62). */
    private fun speech(up: Int, down: Int, network: Int) = ByteArray(72).also { it[60] = up.toByte(); it[61] = down.toByte(); it[62] = network.toByte() }
}
