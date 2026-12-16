package com.efira.app.modem.qc

import java.io.ByteArrayOutputStream

/**
 * Joins RRC messages a Qualcomm modem logs in pieces. A message longer than PDCP carries (9000 bytes on NR, 8188 on
 * LTE: UE capabilities with both NR and LTE, a reconfiguration with many carriers) is sent in dedicated message
 * segments, and the modem logs each segment's part separately with a leading byte: bit 0 marks a segment, bit 1 the
 * last, the rest is the segment number from 0 ([L3.RrcFrame.mark]; NR RRC from log version 23, LTE RRC from 30). An
 * X85 writes its NR and LTE capabilities as 1 (8996 bytes) and 7 (2796 bytes).
 *
 * The first segment opens a message, consecutive numbers are appended, and the last yields the first one's header with
 * the whole message after it. An out-of-order number or a late segment drops what was gathered. A segment the helper
 * truncated ([L3.RrcFrame.cut], up to efira-53) ends the message there, kept as far as it got. Held per session, so a
 * log read back is joined the same way.
 */
class L3Segments {
    private class Open(val head: ByteArray, val frame: L3.RrcFrame, var at: Long) {
        val body = ByteArrayOutputStream()
        var last = 0
        var cut = false

        fun add(p: ByteArray, frame: L3.RrcFrame) {
            // The data after a cut is unknown, so later segments add nothing.
            if (!cut) body.write(p, frame.messageAt, frame.length)
            cut = cut || frame.cut
        }
    }

    private val open = HashMap<Int, Open>()

    /** [raw] itself if it is not a piece, the whole message at its last piece, null for earlier pieces. */
    fun whole(raw: QcLogRaw): QcLogRaw? {
        val frame = when (raw.code) {
            L3.NR_RRC -> L3.nrFrame(raw.payload)
            L3.LTE_RRC -> L3.lteFrame(raw.payload)
            else -> null
        } ?: return raw
        if (!frame.piece(raw.payload)) return raw
        val mark = frame.mark(raw.payload)
        val key = (raw.sim shl 16) or raw.code
        if (mark == FIRST) {
            open[key] = Open(raw.payload.copyOf(frame.messageAt), frame, raw.at).also { it.add(raw.payload, frame) }
            return null
        }
        val held = open[key] ?: return null
        if (mark shr 2 != held.last + 1 || raw.at - held.at > WINDOW_MS) {
            open.remove(key)
            return null
        }
        held.add(raw.payload, frame)
        held.last++
        held.at = raw.at
        if (mark and LAST == 0) return null
        open.remove(key)
        // The first piece's header, with the whole message's length and no segment mark.
        val body = held.body.toByteArray()
        val head = held.head
        head[held.frame.segmentAt] = 0
        for (i in 0 until if (held.frame.longLength) 4 else 2) head[held.frame.lengthAt + i] = (body.size ushr (8 * i)).toByte()
        return QcLogRaw(raw.number, raw.at, raw.sim, raw.code, head + body)
    }

    private companion object {
        const val FIRST = 1
        const val LAST = 2
        /** A message whose next piece is this late is dropped; generous because the helper's clock is coarse. */
        const val WINDOW_MS = 1_500L
    }
}

/**
 * State carried from log to log while reading a modem's logs in order: pieces of long RRC messages ([L3Segments]), and
 * the 2G packet-side NAS message that two logs carry, GPRS's own (0x5230) and the 2G/3G NAS one (0x713A); the second
 * copy within a moment repeats the first. Held per session, so a log read back goes the same way.
 *
 * [shannon]: the Shannon decoder state ([com.efira.app.modem.sec.SdmState]); a live session's is the live modem's own,
 * which also decodes its readings.
 */
class L3Stream(val shannon: com.efira.app.modem.sec.SdmState = com.efira.app.modem.sec.SdmState()) {
    private val segments = L3Segments()
    private class Seen(val code: Int, val at: Long, val body: ByteArray)
    private val seen = HashMap<Int, Seen>()

    /** Each SIM's last 3G BCH block from a Shannon modem, with its time. */
    private class Block(val at: Long, val bytes: ByteArray)
    private val blocks = HashMap<Int, Block>()

    /**
     * Whether [raw] is a Shannon 3G BCH block the modem just logged already. A BCH block carries its frame number
     * (SFN′, new every 20 ms), so the same bytes a moment later are one reception logged twice; Shannon logs every
     * block twice, the twin right after or a record or two later. 2G messages are not checked: an empty paging or a
     * dummy block does repeat for real.
     */
    fun repeated(raw: QcLogRaw): Boolean {
        val block = com.efira.app.modem.sec.SdmDecode.umtsBroadcastBlock(raw) ?: return false
        val before = blocks.put(raw.sim, Block(raw.at, block))
        return before != null && raw.at - before.at in 0..TWIN_BCH_MS && before.bytes.contentEquals(block)
    }

    /** The log to read in place of [raw]: itself, a message joined from pieces, or null for nothing to show. */
    fun next(raw: QcLogRaw): QcLogRaw? {
        val whole = segments.whole(raw) ?: return null
        val body = L3.packetNas(whole.code, whole.payload) ?: return whole
        val before = seen.put(whole.sim, Seen(whole.code, whole.at, body))
        val twin = before != null && before.code != whole.code && whole.at - before.at in 0..TWIN_MS && before.body.contentEquals(body)
        return if (twin) null else whole
    }

    private companion object {
        const val TWIN_MS = 2_000L
        const val TWIN_BCH_MS = 500L
    }
}
