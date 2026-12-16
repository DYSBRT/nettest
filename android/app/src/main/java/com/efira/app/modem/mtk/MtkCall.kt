package com.efira.app.modem.mtk

import org.json.JSONArray
import org.json.JSONObject

/**
 * A SIM's call from what a Dimensity reports about its speech: IMS calls (the SIP comes from the signalling) and 2G/3G
 * calls (codec from the frames alone, "speech" while [SPEECH] says such a call is on):
 * - 0x2222 "IMS RTP Jitter Event", once a second: SSRC received, packets received and lost, jitter in ticks of the
 *   codec clock (16 kHz, AMR 8 kHz): 272 as the record's first call ended, when its statistics said 16 ms;
 * - 0x2225 "IMS RTP Call Statistics Event", as the call's media end: packets and bytes each way;
 * - 0x2220 "IMS RTP Codec Update Event": the negotiated codecs;
 * - the engineering message [SPEECH], on every change of a frame's codec: the codecs of sent and received frames;
 * - the helper's own count of the call's packets ([counted]; record 0x2300, each IP packet of the IMS bearers): bytes
 *   and payload type per stream during the call, which the modem's events report only at its end. Used while the
 *   modem's events say a call is on; the stream with the SSRC they name is the received one, the other the sent one.
 * The first two are laid out from a u32 version on, 0x2220 from a byte (v3, v4 and v5 seen).
 */
class MtkCall {
    private class Received(val ssrc: Long, val jitter: Long, val lost: Long, val total: Long?, val at: Long) {
        /** Since the previous event: ms and packets. */
        var span = 0L
        var packets = 0L
        var lately = 0L
    }

    private class Sum(val durationMs: Long, val packets: Long, val bytes: Long)

    /** A stream as the helper counted it since it began: packets, payload bytes, and missing sequence numbers. */
    class Counted(val ssrc: Long, val type: Int, val packets: Long, val bytes: Long, val lost: Long)

    /** A counted stream between two reads: [span] ms with [packets] and [bytes]. */
    private class Flow(var total: Counted, var at: Long) {
        var span = 0L
        var packets = 0L
        var bytes = 0L
        var lost = 0L
    }

    private val flows = HashMap<Long, Flow>()

    /** Reported once as a call's media end: the helper's count next to the modem's sums, to cross-check them. */
    var note: ((String) -> Unit)? = null

    /**
     * The helper's streams now ([streams]: the fresh ones). A span is used once it is [SPAN_MS] long, so it holds a
     * second's packets.
     */
    fun counted(streams: List<Counted>, now: Long) {
        for (stream in streams) {
            val flow = flows[stream.ssrc]
            if (flow == null || stream.packets < flow.total.packets) {
                flows[stream.ssrc] = Flow(stream, now)
                continue
            }
            if (now - flow.at < SPAN_MS) continue
            flow.span = now - flow.at
            flow.packets = stream.packets - flow.total.packets
            flow.bytes = stream.bytes - flow.total.bytes
            flow.lost = (stream.lost - flow.total.lost).coerceAtLeast(0)
            flow.total = stream
            flow.at = now
        }
        flows.keys.retainAll(streams.map { it.ssrc }.toSet())
    }

    private var received: Received? = null
    private var down: Sum? = null
    private var up: Sum? = null
    private var endedAt = 0L

    /** The codec in use: from the last speech frames (pauses excluded), else as negotiated. */
    private var spokenDown: String? = null
    private var spokenUp: String? = null
    private var agreedDown: String? = null
    private var agreedUp: String? = null
    private var narrow = false
    private var circuit = false

    fun on(code: Int, body: ByteArray, at: Long) {
        fun u8(from: Int): Int? = body.getOrNull(from)?.toInt()?.and(0xFF)
        fun u32(from: Int): Long? = if (from + 4 > body.size) null else (3 downTo 0).fold(0L) { sum, k -> (sum shl 8) or (body[from + k].toLong() and 0xFF) }
        val version = u8(0) ?: return
        when (code) {
            CODEC -> {
                if (version !in 1..6) return
                val type = u8(1) ?: return
                val both = if (version >= 4) u8(3) else null
                agreedUp = agreed(type, u8(2))
                agreedDown = agreed(both ?: type, if (version >= 6) u8(15) else if (both == null || both == type) u8(2) else null)
                narrow = (both ?: type) == 0
                // The frames after it are more accurate.
                spokenDown = null
                spokenUp = null
            }
            JITTER -> {
                // v1 has the jitter after the SSRC; v2 no loss of the interval; v3 no count of the packets received.
                val ssrc = u32(4) ?: return
                val event = when (version) {
                    1 -> Received(ssrc, u32(8) ?: return, 0, null, at)
                    2 -> Received(ssrc, u32(24) ?: return, u32(8) ?: return, null, at)
                    3 -> Received(ssrc, u32(28) ?: return, u32(8) ?: return, null, at)
                    4, 5 -> Received(ssrc, u32(28) ?: return, u32(8) ?: return, u32(48) ?: return, at)
                    else -> return
                }
                val before = received?.takeIf { it.ssrc == ssrc && it.at <= at }
                if (before != null) {
                    event.span = at - before.at
                    event.packets = ((event.total ?: 0) - (before.total ?: 0)).coerceAtLeast(0)
                    event.lately = (event.lost - before.lost).coerceAtLeast(0)
                } else {
                    // Another stream: the sums are the previous call's.
                    down = null
                    up = null
                }
                received = event
            }
            STATISTICS -> {
                if (version !in 1..3) return
                // After the two addresses (16 bytes each) and the two ports.
                val duration = u32(40) ?: return
                val sent = Sum(duration, u32(44) ?: return, u32(52) ?: return)
                val got = Sum(duration, u32(48) ?: return, u32(56) ?: return)
                up = sent
                down = got
                endedAt = at
                if (flows.isNotEmpty()) {
                    val mine = received?.ssrc
                    val counts = flows.values.joinToString("; ") { "${if (it.total.ssrc == mine) "received" else "another"}: ${it.total.packets} packets, ${it.total.bytes} bytes" }
                    note?.invoke("the call's packets counted — $counts — the modem's sums: received ${got.packets} / ${got.bytes}, sent ${sent.packets} / ${sent.bytes}")
                }
            }
        }
    }

    /** A [SPEECH] message from the modem, or a saved record of one. */
    fun speech(message: MtkLayout.Message, record: ByteArray) {
        val network = message.unsigned(record, "sphNetwork")?.toInt()
        // A 2G or 3G (or CDMA) call: no RTP, only the frames show it is on.
        circuit = network in CIRCUIT
        // No call on any network: the last codec stays with the ended call.
        if (network == 0) return
        message.unsigned(record, "dlSphCodec")?.let { spoken(it.toInt()) }?.let { spokenDown = it }
        message.unsigned(record, "ulSphCodec")?.let { spoken(it.toInt()) }?.let { spokenUp = it }
    }

    /** The streams ("rtp_down", "rtp_up") and codecs ("speech": received, sent) at [now], for the statistics JSON. */
    fun put(json: JSONObject, now: Long) {
        val stream = received?.takeIf { now - it.at in -CLOCK_MS..FRESH_MS || down != null && now - endedAt in -CLOCK_MS..ENDED_MS }
        val ended = endedAt.takeIf { down != null && now - it in -CLOCK_MS..ENDED_MS }
        val codecs = listOf(spokenDown ?: agreedDown, spokenUp ?: agreedUp)
        if (stream == null && ended == null) {
            if (circuit && codecs.any { it != null }) json.put("speech", JSONArray().also { list -> for (codec in codecs) list.put(codec ?: JSONObject.NULL) })
            return
        }
        val sum = down?.takeIf { ended != null }
        val clock = if (narrow) 8_000 else 16_000
        // During the call: the helper's packet counts where available, the received stream by its SSRC, the other sent.
        fun fresh(flow: Flow) = flow.span > 0 && now - flow.at in -CLOCK_MS..FRESH_MS
        val got = stream?.takeIf { sum == null }?.let { flows[it.ssrc] }?.takeIf(::fresh)
        val sent = stream?.takeIf { sum == null }?.let { s -> flows.values.filter { it.total.ssrc != s.ssrc && fresh(it) }.maxByOrNull { it.at } }
        json.put(
            "rtp_down",
            stream(
                sum, got?.span ?: stream?.span ?: 0, got?.packets ?: stream?.packets ?: 0, stream?.lately ?: 0, stream?.jitter?.let { it * 1000.0 / clock } ?: 0.0, clock,
                sum?.packets ?: stream?.total, stream?.lost ?: 0, stream?.ssrc ?: 0, got?.bytes, got?.total?.type ?: NO_TYPE,
            ),
        )
        val ending = up?.takeIf { ended != null }
        if (ending != null) {
            json.put("rtp_up", stream(ending, 0, 0, 0, 0.0, clock, ending.packets, 0, 0))
        } else if (sent != null) {
            json.put("rtp_up", stream(null, sent.span, sent.packets, sent.lost, 0.0, clock, sent.total.packets, sent.total.lost, sent.total.ssrc, sent.bytes, sent.total.type))
        }
        if (codecs.any { it != null }) json.put("speech", JSONArray().also { list -> for (codec in codecs) list.put(codec ?: JSONObject.NULL) })
    }

    /**
     * DiagStats' array for a stream. During the call the modem reports no bytes: they are the helper's count ([bytes],
     * with the payload [type]) where it has one, otherwise unknown.
     */
    private fun stream(
        sum: Sum?, span: Long, packets: Long, lost: Long, jitterMs: Double, clock: Int, total: Long?, totalLost: Long, ssrc: Long,
        bytes: Long? = null, type: Int = NO_TYPE,
    ): JSONArray {
        val size = sum?.takeIf { it.packets > 0 }?.let { it.bytes / it.packets } ?: bytes?.takeIf { packets > 0 }?.let { it / packets } ?: 0
        return JSONArray().put(sum?.durationMs ?: span).put(sum?.packets ?: packets).put(sum?.bytes ?: bytes ?: JSONObject.NULL).put(lost)
            .put(size).put(type).put(jitterMs).put(clock)
            .put(total ?: JSONObject.NULL).put(totalLost).put(JSONObject.NULL).put(JSONObject.NULL).put(ssrc)
    }

    companion object {
        const val SPEECH = "MSG_ID_EM_SPEECH_INFO_SPH_CODEC_IND"

        /** The speech network ("sphNetwork") of a CS call: 2G, 3G and its 324M, 3G closing, CDMA and its closing. */
        private val CIRCUIT = setOf(1, 2, 3, 4, 7, 8)
        private const val CODEC = 0x2220
        private const val JITTER = 0x2222
        private const val STATISTICS = 0x2225
        val CODES = listOf(CODEC, JITTER, STATISTICS)

        /** Payload type unknown. */
        private const val NO_TYPE = -1

        /** How long a stream event stays valid (they come every second), and the call's sums after it ended. */
        private const val FRESH_MS = 3_500L
        private const val ENDED_MS = 20_000L
        private const val CLOCK_MS = 5_000L

        /** Minimum span a counted stream's rate is computed over. */
        private const val SPAN_MS = 900L

        /** The helper's "rtp" answer as [counted] takes it, per stack: streams with a packet in the last seconds. */
        fun countedOf(reply: JSONObject): Map<Int, List<Counted>> {
            val streams = reply.optJSONArray("streams") ?: return emptyMap()
            val out = HashMap<Int, ArrayList<Counted>>()
            for (k in 0 until streams.length()) {
                val s = streams.optJSONObject(k) ?: continue
                if (s.optLong("age", Long.MAX_VALUE) > FRESH_MS) continue
                val packets = s.optLong("n")
                // By sequence number: from first to last, counting each wrap past 65535.
                val expected = s.optLong("cycles") * 65_536 + s.optLong("last") - s.optLong("first") + 1
                out.getOrPut(s.optInt("stack")) { ArrayList() } += Counted(s.optLong("ssrc"), s.optInt("pt"), packets, s.optLong("bytes"), (expected - packets).coerceAtLeast(0))
            }
            return out
        }

        private val AMR = listOf("4.75", "5.15", "5.90", "6.70", "7.40", "7.95", "10.20", "12.20")
        private val WIDE = listOf("6.60", "8.85", "12.65", "14.25", "15.85", "18.25", "19.85", "23.05", "23.85")
        private val EVS = listOf("5.9", "7.2", "8.0", "9.6", "13.2", "16.4", "24.4", "32.0", "48.0", "64.0", "96.0", "128.0")

        /** "IMS RTP Codec Update Event": the codec type and its rate index. */
        private fun agreed(type: Int, rate: Int?): String? {
            val (name, rates) = when (type) {
                0 -> "AMR" to AMR
                1 -> "AMR-WB" to WIDE
                2 -> "EVS IO" to WIDE
                3 -> "EVS-NB" to EVS
                4 -> "EVS-WB" to EVS
                5 -> "EVS-SWB" to EVS
                6 -> "EVS-FB" to EVS
                else -> return null
            }
            return listOfNotNull(name, rate?.let(rates::getOrNull)).joinToString(" ")
        }

        /** A frame's codec by the modem's number; null for frames without speech (silence, unsent, lost) or unknown. */
        internal fun spoken(codec: Int): String? = when (codec) {
            0 -> "FR"
            1 -> "HR"
            2 -> "EFR"
            in 3..10 -> "AMR " + AMR[10 - codec]
            in 32..40 -> "AMR-WB " + WIDE[codec - 32]
            in 128..191 -> EVS.getOrNull(codec and 0xF)?.let { "EVS-" + listOf("NB", "WB", "SWB", "FB")[(codec - 128) shr 4] + " " + it }
            in 208..216 -> "EVS IO " + WIDE[codec - 208]
            else -> null
        }
    }
}
