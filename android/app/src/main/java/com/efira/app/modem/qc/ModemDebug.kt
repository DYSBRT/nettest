package com.efira.app.modem.qc

import org.json.JSONArray
import org.json.JSONObject

/**
 * Modem details beyond the standard statistics, so far only from a MediaTek modem with the logging agent
 * ([com.efira.app.modem.mtk.MtkDebug]). Stored as "dbg" in the statistics JSON, present even when empty for modems
 * that report it.
 */
data class ModemDebug(
    val carriers: List<DebugCarrier> = emptyList(),
    /** Uplink data waiting to be sent, bytes. */
    val upBuffer: Long? = null,
    /** Power amplifier mode: 0 high, 1 middle, 2 low power. */
    val paMode: Int? = null,
    /** Transmitter temperature, °C. */
    val rfTemperature: Int? = null,
    val drx: DebugDrx? = null,
    val ims: DebugIms? = null,
) {
    /** Safe for anonymous logs: leaves out the network's address ([DebugIms.proxy]). */
    internal fun toJson(): JSONObject {
        val out = JSONObject()
        if (carriers.isNotEmpty()) out.put("cc", JSONArray().also { list -> for (c in carriers) list.put(json(c)) })
        upBuffer?.let { out.put("buf", it) }
        paMode?.let { out.put("pa", it) }
        rfTemperature?.let { out.put("rf", it) }
        drx?.let { out.put("drx", json(it)) }
        ims?.let { out.put("ims", JSONObject().apply { it.state?.let { s -> put("state", s) }; it.leftSeconds?.let { s -> put("left", s) } }) }
        return out
    }

    companion object {
        fun parse(o: JSONObject): ModemDebug = ModemDebug(
            carriers = o.optJSONArray("cc")?.let { list -> (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(::carrier) } }.orEmpty(),
            upBuffer = if (o.has("buf")) o.optLong("buf") else null,
            paMode = whole(o, "pa"), rfTemperature = whole(o, "rf"),
            drx = o.optJSONObject("drx")?.let { d ->
                val t = d.optJSONObject("t")
                DebugDrx(
                    active = if (d.has("active")) d.optBoolean("active") else null, awake = number(d, "awake"),
                    onDurationMs = t?.let { number(it, "on") }, inactivityMs = t?.let { whole(it, "idle") }, longCycleMs = t?.let { whole(it, "long") },
                    shortCycleMs = t?.let { whole(it, "short") }, shortCycles = t?.let { whole(it, "shorts") },
                    retransmissionDown = t?.let { whole(it, "rtx_dl") }, retransmissionUp = t?.let { whole(it, "rtx_ul") },
                )
            },
            ims = o.optJSONObject("ims")?.let { i -> DebugIms(i.optString("state").ifEmpty { null }, if (i.has("left")) i.optLong("left") else null, i.optString("proxy").ifEmpty { null }) },
        )

        private fun carrier(o: JSONObject) = DebugCarrier(
            cc = o.optInt("cc"),
            levels = counts(o, "al"), formats = counts(o, "dci"), antennas = counts(o, "ant"),
            frequencyError = if (o.has("fe")) o.optLong("fe") else null,
            timingOffset = wholes(o, "to"), timingError = wholes(o, "te"),
            snr = o.optJSONArray("snr")?.let { list -> List(list.length()) { if (list.isNull(it)) null else list.optDouble(it) } },
        )

        private fun whole(o: JSONObject, key: String): Int? = if (o.isNull(key)) null else o.optInt(key)
        private fun whole(list: JSONArray, at: Int): Int? = if (list.isNull(at)) null else list.optInt(at)
        private fun number(o: JSONObject, key: String): Double? = if (o.isNull(key)) null else o.optDouble(key)
        private fun counts(o: JSONObject, key: String): List<Int>? = o.optJSONArray(key)?.let { list -> List(list.length()) { list.optInt(it) } }
        private fun wholes(o: JSONObject, key: String): List<Int?>? = o.optJSONArray(key)?.let { list -> List(list.length()) { whole(list, it) } }

        private fun json(c: DebugCarrier): JSONObject = JSONObject().put("cc", c.cc).apply {
            fun list(key: String, values: List<Any?>?) { if (values != null && values.any { it != null }) put(key, JSONArray().also { a -> for (v in values) a.put(v ?: JSONObject.NULL) }) }
            list("al", c.levels)
            list("dci", c.formats)
            list("ant", c.antennas)
            c.frequencyError?.let { put("fe", it) }
            list("to", c.timingOffset)
            list("te", c.timingError)
            list("snr", c.snr)
        }

        private fun json(d: DebugDrx): JSONObject = JSONObject().apply {
            d.active?.let { put("active", it) }
            d.awake?.let { put("awake", it) }
            val t = JSONObject()
            d.onDurationMs?.let { t.put("on", it) }
            d.inactivityMs?.let { t.put("idle", it) }
            d.longCycleMs?.let { t.put("long", it) }
            d.shortCycleMs?.let { t.put("short", it) }
            d.shortCycles?.let { t.put("shorts", it) }
            d.retransmissionDown?.let { t.put("rtx_dl", it) }
            d.retransmissionUp?.let { t.put("rtx_ul", it) }
            if (t.length() > 0) put("t", t)
        }
    }
}

/** Details of one NR carrier, by its index ([DiagNrCarrier.cc]). */
data class DebugCarrier(
    val cc: Int,
    /** Recent PDCCH counts by aggregation level (1, 2, 4, 8, 16) and by DCI format (0_0, 0_1, 1_0, 1_1, 2_0 … 2_3). */
    val levels: List<Int>? = null, val formats: List<Int>? = null,
    /** The antennas it is sent from, in the modem's numbering. */
    val antennas: List<Int>? = null,
    /** In the modem's own (unnamed) units: frequency error; timing offset and error per receive antenna. */
    val frequencyError: Long? = null, val timingOffset: List<Int?>? = null, val timingError: List<Int?>? = null,
    /** PDSCH SNR on DMRS per receive antenna, dB; null for an antenna not in use. */
    val snr: List<Double?>? = null,
)

/**
 * Connected-mode DRX: whether the UE listens now, the share of recent seconds it did (%), and the network's timers
 * (ms; retransmission timers in slots).
 */
data class DebugDrx(
    val active: Boolean? = null, val awake: Double? = null,
    val onDurationMs: Double? = null, val inactivityMs: Int? = null, val longCycleMs: Int? = null,
    /** The short cycle, and how many of them precede the long one. */
    val shortCycleMs: Int? = null, val shortCycles: Int? = null,
    val retransmissionDown: Int? = null, val retransmissionUp: Int? = null,
)

/** IMS registration: state as text, time left (s), and the P-CSCF it goes through. */
data class DebugIms(val state: String? = null, val leftSeconds: Long? = null, val proxy: String? = null)
