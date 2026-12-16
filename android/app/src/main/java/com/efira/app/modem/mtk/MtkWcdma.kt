package com.efira.app.modem.mtk

import com.efira.app.modem.CellRole
import com.efira.app.modem.RadioCell
import com.efira.app.modem.Rat
import org.json.JSONObject

/**
 * 3G (WCDMA FDD) from MediaTek engineering messages ("DHL EM Message": "WCDMA Serv Cell RF", "WCDMA L1 HS-Cell Info",
 * "WCDMA RRC Status", "WCDMA L1 RF Power"), read by the field names in the phone's md1_mdmlayout (a Dimensity 8400
 * calls them MSG_ID_FDD_EM_…; older modems may omit "FDD_"):
 * - CSCE_SERV_CELL_S_STATUS: the camped cell as cell selection measures it: UARFCN, PSC, RSCP and Ec/No (1/4096 dB,
 *   as MediaTek's engineering mode divides them), RSSI, band, cell ID (28 bits), PLMN (one digit per byte), LAC if
 *   valid;
 * - MEME_DCH_UMTS_CELL_INFO: in CELL_DCH, the pilot set with each cell's type (0 A, 1 AS, 2 VA active; 3 M
 *   monitored; 4 D detected) and RSCP and Ec/No in whole dB; MEME_DCH_H_SERVING_CELL_INFO: the HS-DSCH serving cell;
 * - URR_3G_GENERAL_STATUS: the RRC state, by this modem's numbering;
 * - UL1_RFPD_AVG_INFO: mean transmit power, dBm.
 * A level is taken as whole dB when in range, else as 1/4096 dB: the unit of each message comes from MediaTek's code
 * and the Dimensity 8400 layout, not from a phone (no 3G network was available for testing). Idle neighbours are not
 * read on this modem; Android's are kept.
 */
object MtkWcdma {
    private fun names(base: String) = listOf("MSG_ID_FDD_EM_$base", "MSG_ID_EM_$base")

    val SERVING = names("CSCE_SERV_CELL_S_STATUS_IND")
    val DCH_CELLS = names("MEME_DCH_UMTS_CELL_INFO_IND")
    val HS_SERVING = names("MEME_DCH_H_SERVING_CELL_INFO_IND")
    val GENERAL = names("URR_3G_GENERAL_STATUS_IND")
    val TX_POWER = names("UL1_RFPD_AVG_INFO_IND")
    val MESSAGES: Set<String> = (SERVING + DCH_CELLS + HS_SERVING + GENERAL + TX_POWER).toSet()

    /**
     * How long a message stays valid without a repeat, ms: cell selection measures once per paging cycle (up to 5.12
     * s), connected-mode cells and power about every second; the RRC state is sent on change.
     */
    fun freshMs(name: String): Long = when (name) {
        in SERVING -> 12_000L
        in GENERAL -> Long.MAX_VALUE
        else -> 5_000L
    }

    /** RRC state by this modem's number; 6 means none. */
    private val STATES = listOf("IDLE", "CELL_FACH", "CELL_PCH", "URA_PCH", "CELL_DCH", "IDLE", null, "CELL_FACH", "CELL_PCH", "CELL_PCH", "URA_PCH", "CELL_FACH", "CELL_PCH", "CELL_PCH")

    /** Pilot set types in the active set (A, AS, VA); the others are monitored (M) and detected (D). */
    private val ACTIVE = setOf(0, 1, 2)

    /** A SIM's 3G state: its cell, the connected-mode cells (null when not connected), the statistics' "wcdma". */
    class Told(val serving: RadioCell?, val connection: List<Pair<Int, RadioCell>>?, val hsServing: Pair<Int, Int>?, val wcdma: JSONObject)

    /** [messages]: a SIM's latest of each message, by name (either spelling). */
    fun read(messages: Map<String, Pair<MtkLayout.Message, ByteArray>>): Told? {
        fun first(names: List<String>) = names.firstNotNullOfOrNull { messages[it] }
        val serving = first(SERVING)?.let { (m, b) -> serving(m, b) }
        val connection = first(DCH_CELLS)?.let { (m, b) -> dchCells(m, b) }
        val hs = first(HS_SERVING)?.let { (m, b) ->
            val uarfcn = m.unsigned(b, "HSDSCH_Serving_UARFCN")?.toInt()?.takeIf { it in 1..16383 }
            val psc = m.unsigned(b, "HSDSCH_Serving_PSC")?.toInt()?.takeIf { it in 0..511 }
            if (uarfcn != null && psc != null) uarfcn to psc else null
        }
        val wcdma = JSONObject()
        first(GENERAL)?.let { (m, b) -> m.unsigned(b, "uas_3g_general_status.umts_rrc_state")?.toInt()?.let(STATES::getOrNull)?.let { wcdma.put("rrc", it) } }
        first(TX_POWER)?.let { (m, b) -> m.int(b, "Avg_TX_power")?.takeIf { it in -50..33 }?.let { wcdma.put("tx", it.toDouble()) } }
        if (serving == null && connection == null && wcdma.length() == 0) return null
        return Told(serving, connection, hs, wcdma)
    }

    /**
     * The SIM's 3G cells ([primary] is Android's). Serving cell: when connected, the pilot set's HS-DSCH serving cell,
     * else its strongest active one; otherwise the camped cell. Its identity comes from cell selection if it is the
     * same cell, else from Android's. When connected, the rest of the pilot set replaces Android's neighbours (it lists
     * none then); otherwise Android's are kept.
     */
    fun cells(cells: List<RadioCell>, primary: RadioCell, told: Told): List<RadioCell> {
        val set = told.connection
        fun same(a: RadioCell?, uarfcn: Int?, psc: Int?) = a != null && a.arfcn == uarfcn && a.pci == psc
        val chosen = set?.let { list ->
            list.firstOrNull { (_, c) -> told.hsServing?.let { (u, p) -> c.arfcn == u && c.pci == p } == true }
                ?: list.filter { it.first in ACTIVE }.maxByOrNull { it.second.rsrp ?: -999.0 }
        }?.second
        val measured = chosen ?: told.serving ?: return cells
        val named = told.serving?.takeIf { same(it, measured.arfcn, measured.pci) }
        val android = primary.takeIf { same(it, measured.arfcn, measured.pci) }
        val made = measured.copy(
            role = CellRole.PRIMARY,
            mcc = named?.mcc ?: android?.mcc, mnc = named?.mnc ?: android?.mnc, tac = named?.tac ?: measured.tac ?: android?.tac,
            cellId = named?.cellId ?: measured.cellId ?: android?.cellId, band = measured.band ?: named?.band ?: android?.band,
            rssi = measured.rssi ?: named?.rssi ?: android?.rssi, rsrp = measured.rsrp ?: named?.rsrp, rsrq = measured.rsrq ?: named?.rsrq,
        )
        val others = set?.map { it.second }?.filter { !same(it, made.arfcn, made.pci) }?.map { it.copy(role = CellRole.NEIGHBOUR, mcc = null, mnc = null) }
        val kept = cells.filter { cell ->
            when {
                cell === primary -> false
                others != null && cell.rat == Rat.WCDMA && cell.role == CellRole.NEIGHBOUR -> false
                else -> true
            }
        }
        return listOf(made) + kept + others.orEmpty()
    }

    /** A little-endian field of [bytes], [shift] bytes past its layout offset (for array elements). */
    private fun MtkLayout.Message.at(bytes: ByteArray, field: String, shift: Int = 0, signed: Boolean = false): Long? {
        val f = fields[field] ?: return null
        val o = f.offset + shift
        if (f.size !in 1..4 || o < 0 || o + f.size > bytes.size) return null
        var v = 0L
        for (k in f.size - 1 downTo 0) v = (v shl 8) or (bytes[o + k].toLong() and 0xFF)
        return if (signed && v >= 1L shl (f.size * 8 - 1)) v - (1L shl (f.size * 8)) else v
    }

    /** A level in whole dB(m) if within [range], else in 1/4096 dB (as cell selection reports it). */
    private fun level(value: Long?, range: ClosedFloatingPointRange<Double>): Double? {
        value ?: return null
        if (value.toDouble() in range) return value.toDouble()
        return (value / 4096.0).takeIf { it in range }?.let { Math.round(it * 10) / 10.0 }
    }

    private val RSCP = -125.0..-20.0
    private val ECNO = -25.0..0.0
    private val RSSI = -115.0..-20.0

    private fun serving(m: MtkLayout.Message, b: ByteArray): RadioCell? {
        val p = "serv_cell."
        val uarfcn = m.at(b, "${p}uarfcn_DL")?.toInt()?.takeIf { it in 1..16383 } ?: return null
        val psc = m.at(b, "${p}psc")?.toInt()?.takeIf { it in 0..511 } ?: return null
        fun digit(name: String) = m.at(b, "${p}multi_plmn_id[0].$name")?.toInt()
        val plmns = m.at(b, "${p}multi_plmn_count")?.toInt() ?: 0
        val mcc = listOf(digit("mcc1"), digit("mcc2"), digit("mcc3")).takeIf { plmns > 0 && it.all { d -> d != null && d in 0..9 } }?.joinToString("")
        val mnc = listOf(digit("mnc1"), digit("mnc2"), digit("mnc3")).let { d ->
            if (mcc == null || d[0] !in 0..9 || d[1] !in 0..9) null else "${d[0]}${d[1]}" + (d[2]?.takeIf { it in 0..9 }?.toString() ?: "")
        }
        return RadioCell(
            rat = Rat.WCDMA, role = CellRole.PRIMARY, mcc = mcc, mnc = mnc,
            tac = m.at(b, "${p}lac")?.toInt()?.takeIf { m.at(b, "${p}lac_valid") == 1L && it in 1..0xFFFD },
            cellId = m.at(b, "${p}cell_identity")?.takeIf { it in 1..0x0FFF_FFFF }, pci = psc, arfcn = uarfcn,
            band = m.at(b, "${p}band")?.toInt()?.takeIf { it in 1..32 },
            rsrp = level(m.at(b, "${p}rscp", signed = true), RSCP), rsrq = level(m.at(b, "${p}ec_no", signed = true), ECNO),
            rssi = level(m.at(b, "${p}rssi", signed = true), RSSI),
        )
    }

    /** The connected-mode pilot set, each cell with its modem type; empty if the modem gives none. */
    private fun dchCells(m: MtkLayout.Message, b: ByteArray): List<Pair<Int, RadioCell>> {
        val stride = m.fields["umts_cell_list[0]"]?.size ?: return emptyList()
        val count = m.at(b, "num_cells")?.toInt()?.coerceAtMost(32) ?: return emptyList()
        return (0 until count).mapNotNull { k ->
            val s = k * stride
            fun field(name: String, signed: Boolean = false) = m.at(b, "umts_cell_list[0].$name", s, signed)
            val uarfcn = field("UARFCN")?.toInt()?.takeIf { it in 1..16383 } ?: return@mapNotNull null
            val psc = field("PSC")?.toInt()?.takeIf { it in 0..511 } ?: return@mapNotNull null
            val type = field("cell_type")?.toInt()?.takeIf { it in 0..4 } ?: return@mapNotNull null
            type to RadioCell(
                rat = Rat.WCDMA, role = CellRole.NEIGHBOUR, pci = psc, arfcn = uarfcn,
                tac = field("lac")?.toInt()?.takeIf { (field("validity") ?: 0L) and 1L == 1L && it in 1..0xFFFD },
                cellId = field("Cell_identity")?.takeIf { it in 1..0x0FFF_FFFF }, band = field("Band")?.toInt()?.takeIf { it in 1..32 },
                rsrp = level(field("RSCP", true), RSCP), rsrq = level(field("ECN0", true), ECNO), rssi = level(field("RSSI", true), RSSI),
            )
        }
    }
}
