package com.efira.app.modem.mtk

import com.efira.app.modem.CellRole
import com.efira.app.modem.RadioCell
import com.efira.app.modem.Rat
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * GSM from a MediaTek modem's engineering messages ("DHL EM Message": "GSM RR Measurement Reports", "GSM RR Radio Link
 * Counter") laid out by the phone's md1_mdmlayout: RR state, serving and neighbour levels (0.25 dBm), C1 and C2 while
 * camped or in a transfer, and in a call RxLev and RxQual full and sub, timing advance, power control level and
 * transmit power, C/I, the radio link counter. Output goes into the statistics' "gsm" object, as from the Qualcomm
 * helper, plus transmit power and timing advance ("tx", "ta"), which this modem also reports in a transfer.
 *
 * Checked on a Dimensity 8400 mdlog of a GPRS transfer and a call (Telekom.de, ARFCN 71): RR states 5 (transfer) and 6
 * (dedicated), 7 neighbours with BSICs, serving C1/C2 190–216 in the transfer; in the call RxLev −50…−58 dBm, RxQual
 * 0, TA 0, power levels 5–9 (25–33 dBm), C/I 25 dB.
 */
object MtkGsm {
    const val MEASUREMENT = "MSG_ID_EM_RRM_MEASUREMENT_REPORT_INFO_IND"
    const val RADIO_LINK = "MSG_ID_EM_RRM_RADIO_LINK_COUNTER_INFO_IND"
    const val LAI = "MSG_ID_EM_RRM_LAI_INFO_IND"
    val MESSAGES = setOf(MEASUREMENT, RADIO_LINK, LAI)

    private const val M = "rr_em_measurement_report_info."
    private const val R = "rr_em_radio_link_counter_info."
    private const val L = "rr_em_lai_info."

    /** The serving cell's network, location area and identity as RR names them ([identity]). */
    class Identity(val mcc: String?, val mnc: String?, val lac: Int?, val cellId: Int?)

    /** Element [k] of the array starting at [field] (the helper's layout names only an array's first element). */
    private fun element(message: MtkLayout.Message, bytes: ByteArray, field: String, k: Int): Int? {
        val f = message.fields[field] ?: return null
        val at = f.offset + k * f.size
        if (f.size !in 1..4 || at + f.size > bytes.size) return null
        var v = 0L
        for (i in f.size - 1 downTo 0) v = (v shl 8) or (bytes[at + i].toLong() and 0xFF)
        return v.toInt()
    }

    /**
     * The serving cell's identity as RR reports it on change ("GSM RR Location Area ID Info"): MCC and MNC a digit per
     * byte (a two-digit MNC ends in 0x0F), the LAC two bytes high first as the LAI carries it over the air, the CI a
     * number. Cross-checked on a Dimensity 8400 in 2G (Telekom.de): MM's registered area 2 6 2 / 0 1 15 / 49 14 and the
     * cell's SI 3 and SI 6 gave 262-01, LAC 0x4914 (18708); none of these records was in those logs.
     */
    fun identity(lai: Pair<MtkLayout.Message, ByteArray>): Identity? {
        val (m, r) = lai
        fun digits(name: String) = (0..2).map { element(m, r, "$L$name[0]", it) }
        val mcc = digits("mcc").takeIf { d -> d.all { it != null && it in 0..9 } }?.joinToString("")
        val mnc = digits("mnc").let { d ->
            if (d[0] !in 0..9 || d[1] !in 0..9) null else "${d[0]}${d[1]}" + (d[2]?.takeIf { it in 0..9 }?.toString() ?: "")
        }
        val lac = element(m, r, "${L}lac[0]", 0)?.let { high -> element(m, r, "${L}lac[0]", 1)?.let { low -> (high shl 8) or low } }?.takeIf { it in 1..0xFFFD }
        val cellId = m.unsigned(r, "${L}cell_id")?.toInt()?.takeIf { it in 0..0xFFFE }
        if (mcc == null && lac == null && cellId == null) return null
        return Identity(mcc, mnc?.takeIf { mcc != null }, lac, cellId)
    }

    /** RR's states: a call's channel is held in [DEDICATED], a GPRS transfer is [TRANSFER]. */
    private const val IDLE = 3
    private const val ACCESS = 4
    private const val TRANSFER = 5
    private const val DEDICATED = 6
    private const val RESELECTION = 7

    /** What the modem reports about the serving and surrounding cells, beside the statistics. */
    class Told(val gsm: JSONObject, val arfcn: Int, val bsic: Int?, val rxDbm: Double?, val neighbours: List<RadioCell>)

    /** A level in 0.25 dBm; the modem's "none" is −250 dBm. */
    private fun dbm(quarters: Int?): Double? = quarters?.takeIf { it > -800 && it < 0 }?.let { it / 4.0 }

    /** RxLev (0–63) of a level in dBm (TS 45.008 §8.1.4). */
    private fun rxLev(dbm: Double): Int = (dbm + 110).roundToInt().coerceIn(0, 63)

    /**
     * The [measurement] report (message and record) and the [link] counter, both as last sent; null where the report
     * says nothing about a cell (RR not camped).
     */
    fun read(measurement: Pair<MtkLayout.Message, ByteArray>, link: Pair<MtkLayout.Message, ByteArray>?): Told? {
        val (m, r) = measurement
        fun int(name: String) = m.int(r, M + name)
        fun unsigned(name: String) = m.unsigned(r, M + name)?.toInt()
        fun element(name: String, k: Int, signed: Boolean): Int? {
            val f = m.fields["$M$name[0]"] ?: return null
            val at = f.offset + k * f.size
            if (f.size !in 1..4 || at + f.size > r.size) return null
            var v = 0L
            for (i in f.size - 1 downTo 0) v = (v shl 8) or (r[at + i].toLong() and 0xFF)
            val bits = f.size * 8
            return (if (signed && v >= 1L shl (bits - 1)) v - (1L shl bits) else v).toInt()
        }
        val state = unsigned("rr_state") ?: return null
        if (state !in IDLE..RESELECTION) return null
        val arfcn = unsigned("serving_arfcn")?.takeIf { it in 0..1023 } ?: return null
        val bsic = unsigned("serving_bsic")?.takeIf { it < 64 }
        val level = dbm(int("serv_rla_in_quarter_dbm"))
        val gsm = JSONObject()
        val neighbours = ArrayList<RadioCell>()
        val reselection = JSONArray()
        val dedicated = state == DEDICATED
        fun c(value: Int?) = value?.takeIf { it != -1 && it in -500..500 }
        if (!dedicated) {
            val c1 = c(int("c1_serv_cell"))
            val c2 = c(int("c2_serv_cell"))
            if (level != null && c1 != null && c2 != null) reselection.put(JSONArray().put(arfcn).put(rxLev(level)).put(c1).put(c2))
        }
        val count = unsigned("num_of_carriers")?.coerceAtMost(32) ?: 0
        for (k in 0 until count) {
            val channel = element("nc_arfcn", k, false)?.takeIf { it in 0..1023 } ?: continue
            val heard = dbm(element("rla_in_quarter_dbm", k, true)) ?: continue
            val code = element("nc_bsic", k, false)?.takeIf { it < 64 }
            neighbours += RadioCell(rat = Rat.GSM, role = CellRole.NEIGHBOUR, arfcn = channel, pci = code, rssi = heard)
            if (!dedicated) {
                val c1 = c(element("c1", k, true))
                val c2 = c(element("c2", k, true))
                if (c1 != null && c2 != null) reselection.put(JSONArray().put(channel).put(rxLev(heard)).put(c1).put(c2))
            }
        }
        if (reselection.length() > 0) gsm.put("resel", reselection)
        val advance = unsigned("timing_advance")?.takeIf { it <= 63 && (state == TRANSFER || dedicated) }
        // Transmit power: in a transfer the phone's own (not its full-power access bursts), in a call as ordered.
        val sent = int("using_tx_power_in_dbm")?.takeIf { it in -10..40 && (state == TRANSFER || dedicated) }
        advance?.let { gsm.put("ta", it) }
        sent?.let { gsm.put("tx", it) }
        if (dedicated) {
            val channel = JSONObject()
            unsigned("tx_power_level")?.takeIf { it <= 31 }?.let { channel.put("txlev", it) }
            advance?.let { channel.put("ta", it) }
            val full = dbm(int("serv_rla_full_value_in_quater_dbm"))
            if (full != null && level != null) channel.put("rxlev", JSONArray().put(rxLev(full)).put(rxLev(level)))
            val qualityFull = unsigned("rxqual_full")?.takeIf { it <= 7 }
            val qualitySub = unsigned("rxqual_sub")?.takeIf { it <= 7 }
            if (qualityFull != null && qualitySub != null) channel.put("rxqual", JSONArray().put(qualityFull).put(qualitySub))
            link?.let { (l, b) -> l.unsigned(b, R + "current_value")?.toInt()?.takeIf { it in 0..64 }?.let { channel.put("rlt", it) } }
            gsm.put("ded", channel)
            // C/I from the bursts: 0 until the call's first measurements.
            unsigned("c_i")?.takeIf { it in 1..63 }?.let { gsm.put("ci", it) }
        }
        return Told(gsm, arfcn, bsic, level, neighbours)
    }
}
