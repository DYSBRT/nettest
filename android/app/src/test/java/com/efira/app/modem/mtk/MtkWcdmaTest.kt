package com.efira.app.modem.mtk

import com.efira.app.modem.CellRole
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.RadioSnapshot
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import com.efira.app.modem.qc.hexToBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 3G from MediaTek engineering messages ([MtkWcdma]), laid out per a Dimensity 8400 md1_mdmlayout (resources
 * mtk/dimensity8400_wcdma_layout.txt, array elements as the helper writes them). No real message has been captured yet:
 * records are a real engineering message header with values placed per the layout, in the engineering mode's units (cell
 * selection RSCP and Ec/No in 1/4096 dB, connected mode in whole dB).
 */
class MtkWcdmaTest {
    private val layout = MtkLayout.parse(javaClass.getResourceAsStream("/mtk/dimensity8400_wcdma_layout.txt")!!.bufferedReader().readLines().asSequence())

    /** A real engineering message header (from a 2G measurement report) with a zeroed body. */
    private val head = javaClass.getResourceAsStream("/mtk/dimensity8400_gsm.txt")!!.bufferedReader().readLines()
        .first { it.startsWith("EM ") }.let { hexToBytes(it.removePrefix("EM ")) }.copyOfRange(0, 56)

    private fun record(name: String, size: Int, vararg values: Pair<String, Number>): Pair<MtkLayout.Message, ByteArray> {
        val id = layout.idOf(name)!!
        val message = layout.message(id)!!
        val bytes = head + ByteArray(size - 56)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(20, id)
        for ((field, value) in values) {
            val (path, shift) = field.split('+').let { it[0] to (it.getOrNull(1)?.toInt() ?: 0) }
            val f = message.fields.getValue(path)
            val at = f.offset + shift
            when (f.size) {
                1 -> bytes[at] = value.toInt().toByte()
                2 -> buffer.putShort(at, value.toInt().toShort())
                else -> buffer.putInt(at, value.toInt())
            }
        }
        return message to bytes
    }

    private fun serving() = record(
        "MSG_ID_FDD_EM_CSCE_SERV_CELL_S_STATUS_IND", 200,
        "serv_cell.uarfcn_DL" to 10712, "serv_cell.psc" to 123, "serv_cell.rscp" to -85 * 4096, "serv_cell.ec_no" to -30720, "serv_cell.band" to 1,
        "serv_cell.rssi" to -70 * 4096, "serv_cell.cell_identity" to 11_259_375, "serv_cell.multi_plmn_count" to 1,
        "serv_cell.multi_plmn_id[0].mcc1" to 2, "serv_cell.multi_plmn_id[0].mcc2" to 5, "serv_cell.multi_plmn_id[0].mcc3" to 5,
        "serv_cell.multi_plmn_id[0].mnc1" to 0, "serv_cell.multi_plmn_id[0].mnc2" to 6, "serv_cell.multi_plmn_id[0].mnc3" to 0x0F,
        "serv_cell.lac_valid" to 1, "serv_cell.lac" to 0x1234,
    )

    private fun connection(): Pair<MtkLayout.Message, ByteArray> {
        val stride = layout.message(layout.idOf("MSG_ID_FDD_EM_MEME_DCH_UMTS_CELL_INFO_IND")!!)!!.fields.getValue("umts_cell_list[0]").size
        fun cell(k: Int, uarfcn: Int, psc: Int, rscp: Int, ecno: Int, type: Int) = listOf(
            "umts_cell_list[0].UARFCN+${k * stride}" to uarfcn, "umts_cell_list[0].PSC+${k * stride}" to psc, "umts_cell_list[0].RSCP+${k * stride}" to rscp,
            "umts_cell_list[0].ECN0+${k * stride}" to ecno, "umts_cell_list[0].cell_type+${k * stride}" to type,
        )
        return record(
            "MSG_ID_FDD_EM_MEME_DCH_UMTS_CELL_INFO_IND", 64 + 3 * stride + 16, "num_cells" to 3,
            *(cell(0, 10712, 200, -95, -12, 3) + cell(1, 10712, 123, -80, -5, 0) + cell(2, 10737, 300, -101, -15, 4)).toTypedArray(),
        )
    }

    private fun sim(vararg cells: RadioCell) = Reading.Cells(RadioSnapshot(SourceKind.MEDIATEK, 0, listOf(SimRadio(1, 0, "SIM", NetworkMode.WCDMA, cells.toList()))))

    private val android = RadioCell(rat = Rat.WCDMA, role = CellRole.PRIMARY, mcc = "255", mnc = "06", pci = 123, arfcn = 10712, rsrp = -99.0, rsrq = -20.0, cellId = 1)
    private val listed = RadioCell(rat = Rat.WCDMA, role = CellRole.NEIGHBOUR, pci = 77, arfcn = 10712, rsrp = -100.0)

    @Test
    fun theCampedCell() {
        val sim = MediatekSource.withWcdma(sim(android, listed), mapOf(1 to mapOf("MSG_ID_FDD_EM_CSCE_SERV_CELL_S_STATUS_IND" to serving()))).snapshot.sims.single()
        val p = sim.primary!!
        assertEquals("10712/123 -85.0 -7.5 -70.0 255-06 4660 11259375 1", "${p.arfcn}/${p.pci} ${p.rsrp} ${p.rsrq} ${p.rssi} ${p.mcc}-${p.mnc} ${p.tac} ${p.cellId} ${p.band}")
        // Idle: no neighbours are read from this modem; Android's are kept.
        assertEquals(listOf(77), sim.neighbours.map { it.pci })
        // Whole dB where a modem reports them that way.
        val whole = record("MSG_ID_FDD_EM_CSCE_SERV_CELL_S_STATUS_IND", 200, "serv_cell.uarfcn_DL" to 10712, "serv_cell.psc" to 123, "serv_cell.rscp" to -85, "serv_cell.ec_no" to -7)
        assertEquals("-85.0 -7.0", MtkWcdma.read(mapOf("MSG_ID_FDD_EM_CSCE_SERV_CELL_S_STATUS_IND" to whole))!!.serving!!.let { "${it.rsrp} ${it.rsrq}" })
    }

    @Test
    fun aConnectionsPilotSet() {
        val messages = mapOf(
            "MSG_ID_FDD_EM_CSCE_SERV_CELL_S_STATUS_IND" to serving(),
            "MSG_ID_FDD_EM_MEME_DCH_UMTS_CELL_INFO_IND" to connection(),
            "MSG_ID_FDD_EM_URR_3G_GENERAL_STATUS_IND" to record("MSG_ID_FDD_EM_URR_3G_GENERAL_STATUS_IND", 80, "uas_3g_general_status.umts_rrc_state" to 4),
            "MSG_ID_FDD_EM_UL1_RFPD_AVG_INFO_IND" to record("MSG_ID_FDD_EM_UL1_RFPD_AVG_INFO_IND", 72, "Avg_TX_power" to 12),
        )
        val read = MediatekSource.withWcdma(sim(android, listed), mapOf(1 to messages))
        val sim = read.snapshot.sims.single()
        // The active set's cell with its identity from cell selection (same cell); the rest of the pilot set replaces
        // Android's neighbours.
        val p = sim.primary!!
        assertEquals("10712/123 -80.0 -5.0 11259375 4660", "${p.arfcn}/${p.pci} ${p.rsrp} ${p.rsrq} ${p.cellId} ${p.tac}")
        assertEquals("200 300", sim.neighbours.joinToString(" ") { "${it.pci}" })
        assertEquals("CELL_DCH 12.0", sim.diag!!.wcdma!!.let { "${it.rrcState} ${it.txPower}" })
        assertEquals(setOf(0), read.stats.keys)
        // The HS-DSCH serving cell is the primary, whether or not it is the strongest active one.
        val hs = messages + ("MSG_ID_FDD_EM_MEME_DCH_H_SERVING_CELL_INFO_IND" to record(
            "MSG_ID_FDD_EM_MEME_DCH_H_SERVING_CELL_INFO_IND", 76, "HSDSCH_Serving_UARFCN" to 10712, "HSDSCH_Serving_PSC" to 200,
        ))
        assertEquals(200, MediatekSource.withWcdma(sim(android, listed), mapOf(1 to hs)).snapshot.sims.single().primary!!.pci)
        // Android has the SIM on another RAT: no 3G data.
        val gsm = sim(RadioCell(rat = Rat.GSM, role = CellRole.PRIMARY, arfcn = 71))
        assertNull(MediatekSource.withWcdma(gsm, mapOf(1 to messages)).snapshot.sims.single().diag)
    }
}
