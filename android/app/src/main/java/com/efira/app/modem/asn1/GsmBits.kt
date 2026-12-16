package com.efira.app.modem.asn1

/**
 * Shared by the GSM decoders (RR, TS 44.018; RLC/MAC, TS 44.060): an MSB-first bit reader for walking CSN.1
 * descriptions, and a builder for the field tree.
 *
 * A truncated message, or one whose later part is not described here, keeps what was read: the reader throws [Short]
 * past the end, the builder's groups close themselves while unwinding, and the decoders catch it at the top.
 */
internal class GsmBits(private val p: ByteArray, octet: Int = 0, private val trace: GsmTrace? = null) {
    class Short : RuntimeException()

    var at = octet * 8
        private set

    /** Bits not read yet. */
    val left: Int get() = p.size * 8 - at

    /** Whether field positions are being traced (for the anonymised copy). */
    val traced: Boolean get() = trace != null

    fun bit(): Int {
        if (at >= p.size * 8) throw Short()
        val byte = p[at shr 3].toInt()
        trace?.end(at + 1)
        return (byte shr (7 - (at++ and 7))) and 1
    }

    fun flag(): Boolean = bit() == 1

    /** A structural number: a length, a count, or a choice. */
    fun head(n: Int): Int {
        var value = 0
        repeat(n) { value = (value shl 1) or bit() }
        return value
    }

    fun bits(n: Int): Int = head(n).also { trace?.value(at - n, n) }

    /** The next [n] bits (at most 31) without consuming them. */
    fun peek(n: Int): Int {
        var value = 0
        for (index in at until at + n) value = (value shl 1) or ((p.getOrElse(index shr 3) { 0 }.toInt() shr (7 - (index and 7))) and 1)
        return value
    }

    fun long(n: Int): Long {
        var value = 0L
        repeat(n) { value = (value shl 1) or bit().toLong() }
        trace?.value(at - n, n)
        return value
    }

    fun skip(n: Int) {
        if (n > left) throw Short()
        at += n
        trace?.skipped(at - n, n)
    }

    /** The next [n] bits as hex, the last digit zero-padded. */
    fun hex(n: Int): String {
        val out = StringBuilder()
        var remaining = n
        while (remaining > 0) {
            val take = minOf(4, remaining)
            out.append((bits(take) shl (4 - take)).toString(16))
            remaining -= take
        }
        return out.toString()
    }

    /**
     * An L/H bit of rest octets: H (true) when it differs from the 0x2B padding bit at that position. Past the end
     * everything is padding, so L.
     */
    fun lh(): Boolean {
        if (at >= p.size * 8) return false
        val padding = (0x2B shr (7 - (at and 7))) and 1
        return bit() != padding
    }

    /**
     * Start of the padding at or after the current position: a tail of repeated 0x2B (from any bit of it, since a
     * sender doesn't always start it on an octet boundary), with or without the zero octet a Qualcomm log appends to
     * uplink messages. The message end if there is no such tail.
     */
    fun paddingStart(): Int {
        var end = p.size * 8
        if (end >= 8 && end > at && p[p.size - 1].toInt() == 0) end -= 8
        fun bitAt(index: Int) = (p[index shr 3].toInt() shr (7 - (index and 7))) and 1
        var start = end
        // Walk back while each bit equals the one 8 later and the octet window is a rotation of 0x2B.
        while (start > at) {
            val candidate = start - 1
            if (candidate + 8 < end && bitAt(candidate) != bitAt(candidate + 8)) break
            start = candidate
        }
        // At least two octets: a single one may be the message's own bits.
        if (end - start < 16) return p.size * 8
        var window = 0
        for (index in start until start + 8) window = (window shl 1) or bitAt(index)
        val turned = (0..7).any { ((0x2B shl it) or (0x2B shr (8 - it))) and 0xFF == window }
        return if (turned) start else p.size * 8
    }

    /** The bytes from the next octet boundary to the end. */
    fun rest(): ByteArray = p.copyOfRange(minOf((at + 7) / 8, p.size), p.size)
}

/**
 * Records a message's values as read, with their bit positions, for code that edits them in place. Bits read before
 * a field is named belong to that field; flags and lengths are structure and not recorded.
 */
internal class GsmTrace {
    /** [name] is the field's; empty for skipped bits or bits read without a name. */
    class Value(val name: String, val at: Int, val bits: Int)

    val values = ArrayList<Value>()

    /** Bits read so far; nothing is known about the rest. */
    var end = 0
        private set
    private val read = ArrayList<Value>()

    fun value(at: Int, bits: Int) {
        end(at + bits)
        if (bits == 0) return
        val last = read.lastOrNull()
        if (last != null && last.at + last.bits == at) read[read.lastIndex] = Value("", last.at, last.bits + bits) else read += Value("", at, bits)
    }

    fun skipped(at: Int, bits: Int) {
        end(at + bits)
        values += Value("", at, bits)
    }

    fun end(at: Int) {
        end = maxOf(end, at)
    }

    fun named(name: String) {
        read.mapTo(values) { Value(name, it.at, it.bits) }
        read.clear()
    }

    /** Ends the trace, recording any unnamed bits. */
    fun close() = named("")
}

/** The fields of a message or of one of its groups, in the order read. */
internal class GsmFields(private val trace: GsmTrace? = null) {
    val nodes = ArrayList<AsnNode>()

    fun leaf(name: String, value: Any?) {
        trace?.named(name)
        nodes += AsnNode(name, value?.toString() ?: "–", emptyList())
    }

    /** A group of fields under [name]; what was read is kept if the message ends inside it. */
    inline fun group(name: String, block: GsmFields.() -> Unit) {
        val inner = inner()
        try {
            inner.block()
        } finally {
            nodes += AsnNode(name, null, inner.nodes)
        }
    }

    fun inner() = GsmFields(trace)

    fun add(node: AsnNode) {
        trace?.named(node.name)
        nodes += node
    }
}

/** Value formatting shared by both decoders. */
internal object GsmWords {
    fun hex(bytes: ByteArray): String = AsnSchema.hex(bytes)

    fun u8(b: ByteArray, at: Int): Int = b.getOrNull(at)?.toInt()?.and(0xFF) ?: throw GsmBits.Short()

    /** GPRS coding scheme CS-1 … CS-4 from CHANNEL_CODING_COMMAND. */
    fun cs(command: Int): String = "CS-${command + 1}"

    /** EGPRS scheme by channel coding command (TS 44.060 §12.10d): MCS-1 … MCS-9, then 8PSK schemes with padding. */
    fun mcs(command: Int): String = when (command) {
        in 0..8 -> "MCS-${command + 1}"
        9 -> "MCS-5-7"
        10 -> "MCS-6-9"
        else -> "reserved ($command)"
    }

    /** EGPRS window size from its five bits (§12.5.2): 64 … 1024 in steps of 32. */
    fun window(coded: Int): Int = 64 + 32 * coded

    /** Timeslots of a TIMESLOT_ALLOCATION bitmap; the top bit is TN 0. */
    fun timeslots(map: Int): String = (0..7).filter { map and (0x80 shr it) != 0 }.joinToString(", ").ifEmpty { "none" }

    /** GAMMA: power control target in 2 dB steps. */
    fun gamma(coded: Int): String = "${coded * 2} dB"

    /** ALPHA: 0.0 … 1.0 in tenths. */
    fun alpha(coded: Int): String = if (coded <= 10) "%.1f".format(java.util.Locale.US, coded / 10.0) else "reserved ($coded)"

    fun plmn(b: ByteArray, at: Int): String {
        fun digit(v: Int) = if (v in 0..9) ('0' + v).toString() else ""
        val mcc = digit(u8(b, at) and 0xF) + digit(u8(b, at) shr 4) + digit(u8(b, at + 1) and 0xF)
        val mnc = digit(u8(b, at + 2) and 0xF) + digit(u8(b, at + 2) shr 4) + digit(u8(b, at + 1) shr 4)
        return "$mcc-$mnc"
    }

    /** A Mobile Identity value (TS 24.008 §10.5.1.4), from its first octet (the one with the type). */
    fun mobileIdentity(name: String, b: ByteArray): AsnNode {
        fun leaf(n: String, v: String) = AsnNode(n, v, emptyList())
        if (b.isEmpty()) return leaf(name, "–")
        fun digits(): String = buildString {
            append((u8(b, 0) shr 4).toString(16))
            for (index in 1 until b.size) {
                append((u8(b, index) and 0xF).toString(16))
                val upper = u8(b, index) shr 4
                if (upper != 0xF) append(upper.toString(16))
            }
        }
        return when (u8(b, 0) and 0x07) {
            0 -> leaf(name, "no identity")
            1 -> AsnNode(name, null, listOf(leaf("type", "IMSI"), leaf("digits", digits())))
            2 -> AsnNode(name, null, listOf(leaf("type", "IMEI"), leaf("digits", digits())))
            3 -> AsnNode(name, null, listOf(leaf("type", "IMEISV"), leaf("digits", digits())))
            4 -> AsnNode(name, null, listOf(leaf("type", "TMSI/P-TMSI"), leaf("tmsi", hex(b.copyOfRange(1, b.size)))))
            else -> leaf(name, hex(b))
        }
    }
}
