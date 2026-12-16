package com.efira.app.modem.log

import com.efira.app.modem.qc.hexToBytes
import org.json.JSONArray
import org.json.JSONObject

/** A DIAG log payload as the modem wrote it: [length] is its full size, [bytes] what the helper kept of it. */
class RawPacket(val at: Long, val sim: Int, val length: Int, val bytes: ByteArray)

/** A DIAG log by code: how many payloads the helper has seen since it started, and the newest ones. */
class RawLog(val code: Int, val seen: Long, val packets: List<RawPacket>)

/**
 * The Qualcomm diagnostics helper's answer to "raws": the newest payloads of every log it listens to except signalling
 * (that is in the modem log whole), its version, and whatever else it reports about itself ([extra], its JSON as
 * written: how it reads the modem, the first bytes of its streams' packets).
 */
class RawSample(val helper: String, val extra: String, val logs: List<RawLog>) {
    /** The helper's JSON form (the debug archive's `diag-raw.json`), so tools can read either. */
    fun toJson(): JSONObject {
        val out = runCatching { JSONObject(extra) }.getOrDefault(JSONObject()).put("version", helper)
        val list = JSONArray()
        for (log in logs) {
            val last = JSONArray()
            for (packet in log.packets) {
                last.put(JSONObject().put("t", packet.at).put("sim", packet.sim).put("len", packet.length).put("hex", packet.bytes.joinToString("") { "%02x".format(it) }))
            }
            list.put(JSONObject().put("code", "%04X".format(log.code)).put("seen", log.seen).put("last", last))
        }
        return out.put("logs", list)
    }

    companion object {
        /** Parses the helper's answer; null if [line] isn't one. */
        fun parse(line: String): RawSample? = runCatching {
            val json = JSONObject(line)
            val list = json.optJSONArray("logs") ?: return@runCatching null
            val logs = ArrayList<RawLog>(list.length())
            for (index in 0 until list.length()) {
                val item = list.optJSONObject(index) ?: continue
                val code = item.optString("code").toIntOrNull(16) ?: continue
                val last = item.optJSONArray("last")
                val packets = (0 until (last?.length() ?: 0)).mapNotNull { number ->
                    val packet = last?.optJSONObject(number) ?: return@mapNotNull null
                    val bytes = runCatching { hexToBytes(packet.optString("hex")) }.getOrNull() ?: return@mapNotNull null
                    RawPacket(packet.optLong("t"), packet.optInt("sim"), packet.optInt("len", bytes.size), bytes)
                }
                logs += RawLog(code, item.optLong("seen"), packets)
            }
            val extra = JSONObject()
            for (key in json.keys()) if (key !in OWN) extra.put(key, json.get(key))
            RawSample(json.optString("version"), if (extra.length() == 0) "" else extra.toString(), logs)
        }.getOrNull()

        /** Answer keys excluded from [extra]: reply status fields and those the sample holds itself. */
        private val OWN = setOf("ok", "auth", "version", "logs")
    }
}

/**
 * Picks what of a sample a log doesn't have yet, so samples can be requested often at little cost. A log's payloads go
 * in the first time it is seen (one the modem starts writing midway, like a download's counters, makes the next
 * sample), then only new ones, once per [REFRESH_MS] or when the log is saved or ends ([pick]'s `all`).
 */
internal class RawSampler {
    private val written = HashMap<Int, Long>()
    private var refreshedAt = Long.MIN_VALUE

    fun pick(sample: RawSample, at: Long, all: Boolean): List<RawLog> {
        if (refreshedAt == Long.MIN_VALUE) refreshedAt = at
        val due = all || at - refreshedAt >= REFRESH_MS
        if (due) refreshedAt = at
        val out = ArrayList<RawLog>()
        for (log in sample.logs) {
            if (log.packets.isEmpty()) continue
            val before = written[log.code]
            // The count went down: the helper restarted, so everything it has is new.
            val known = before != null && log.seen >= before
            if (known && (!due || log.seen == before)) continue
            val fresh = if (known) log.seen - before!! else Long.MAX_VALUE
            written[log.code] = log.seen
            out += RawLog(log.code, log.seen, log.packets.takeLast(minOf(fresh, log.packets.size.toLong()).toInt()))
        }
        return out
    }

    private companion object {
        const val REFRESH_MS = 10 * 60_000L
    }
}
