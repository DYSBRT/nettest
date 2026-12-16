package com.efira.app.modem.sec

/**
 * A 3G cell's self-description from its BCH blocks (BCCH-BCH, SystemInformation-BCH of TS 25.331): network (the MIB's
 * PLMN), location area (SIB 1: the CN common GSM-MAP NAS information, whose first two octets are the LAC, TS 24.008
 * §10.5.1.12.1) and cell identity (SIB 3: 28 bits, RNC 12 and CID 16). The PER encoding is read by hand for these few
 * fields, segmented blocks joined. Matches the app's own decoder on 2310 blocks from a Tensor G5 on two
 * networks: every MIB, SIB 3 and complete SIB 1.
 */
object UmtsBch {
    enum class Kind { COMPLETE, FIRST, SUBSEQUENT, LAST }

    /**
     * A system information block or a segment of one: its SIB-Type number ([MIB], [SIB1], [SIB3]…), the segment index
     * (for a [Kind.FIRST] segment, the segment count) and its bits.
     */
    class Part(val kind: Kind, val type: Int, val index: Int, val bits: BooleanArray)

    const val MIB = 0
    const val SIB1 = 1
    const val SIB3 = 3

    /** The blocks and segments a BCH block carries; empty if it doesn't parse. */
    fun parts(pdu: ByteArray): List<Part> = try {
        read(Bits(pdu))
    } catch (_: IndexOutOfBoundsException) {
        emptyList()
    }

    private fun read(b: Bits): List<Part> {
        b.take(11) // sfn-Prime
        val out = ArrayList<Part>()
        // SIB-Data-variable: BIT STRING (SIZE (1..214)); the fixed ones are 222 bits, a complete SIB's 226.
        fun variable() = b.bits(b.take(8) + 1)
        fun firstShort() {
            val type = b.take(5)
            out += Part(Kind.FIRST, type, b.take(4) + 1, variable())
        }
        fun lastShort() {
            val type = b.take(5)
            out += Part(Kind.LAST, type, b.take(4) + 1, variable())
        }
        fun completeList() = repeat(b.take(4) + 1) {
            val type = b.take(5)
            out += Part(Kind.COMPLETE, type, 0, variable())
        }
        when (b.take(4)) {
            1 -> b.take(5).let { type -> out += Part(Kind.FIRST, type, b.take(4) + 1, b.bits(222)) }
            2 -> b.take(5).let { type -> out += Part(Kind.SUBSEQUENT, type, b.take(4) + 1, b.bits(222)) }
            3 -> lastShort()
            4 -> { lastShort(); firstShort() }
            5 -> { lastShort(); completeList() }
            6 -> { lastShort(); completeList(); firstShort() }
            7 -> completeList()
            8 -> { completeList(); firstShort() }
            9 -> b.take(5).let { type -> out += Part(Kind.COMPLETE, type, 0, b.bits(226)) }
            10 -> b.take(5).let { type -> out += Part(Kind.LAST, type, b.take(4) + 1, b.bits(222)) }
            // 0: no segment; the rest are spare.
        }
        return out
    }

    /** The MIB's network (its PLMN type gsm-MAP, or gsm-MAP and ANSI-41): MCC and MNC as their digits. */
    fun mibPlmn(bits: BooleanArray): Pair<String, String>? = try {
        val b = Bits(bits)
        b.take(1) // v690NonCriticalExtensions present
        b.take(3) // mib-ValueTag
        when (b.take(2)) {
            0, 2 -> {
                val mcc = List(3) { b.take(4) }
                val mnc = List(b.take(1) + 2) { b.take(4) }
                if ((mcc + mnc).any { it > 9 }) null else mcc.joinToString("") to mnc.joinToString("")
            }
            else -> null
        }
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    /** SIB 1's LAC: the first two octets of its CN common GSM-MAP NAS information. */
    fun sib1Lac(bits: BooleanArray): Int? = try {
        val b = Bits(bits)
        b.take(3) // ue-ConnTimersAndConstants, ue-IdleTimersAndConstants, v3a0NonCriticalExtensions present
        if (b.take(3) + 1 < 2) null else (b.take(8) shl 8) or b.take(8)
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    /** SIB 3's cell identity: the RNC in its top 12 bits, the CID in the low 16. */
    fun sib3Cell(bits: BooleanArray): Long? = try {
        val b = Bits(bits)
        b.take(1) // v4b0NonCriticalExtensions present
        b.take(1) // sib4indicator
        b.take(28).toLong()
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    private class Bits(private val bits: BooleanArray) {
        constructor(bytes: ByteArray) : this(BooleanArray(bytes.size * 8) { (bytes[it / 8].toInt() shr (7 - it % 8)) and 1 == 1 })

        private var at = 0

        fun take(count: Int): Int {
            var value = 0
            repeat(count) { value = (value shl 1) or (if (bits[at++]) 1 else 0) }
            return value
        }

        fun bits(count: Int): BooleanArray {
            if (at + count > bits.size) throw IndexOutOfBoundsException()
            return bits.copyOfRange(at, at + count).also { at += count }
        }
    }
}

/**
 * The 3G broadcast each SIM's radio heard (ShannonSource), used to identify the 3G serving cell (network, LAC, cell
 * identity) and to tell camping from searching. It is passed to the round as an app-defined item
 * ([SdmDecode.umtsHeardKey]), so a log read back resolves it the same way.
 *
 * Seen on a Tensor G5:
 * - While searching, the modem reports 3G in its basic information with the carrier changing every second (bands 1,
 *   8, 2) and passes on the blocks of every cell it reads, other operators' too. So only the SIM's own network counts,
 *   a SIB 1 or 3 belongs to the MIB heard before it on the same radio, and the MIB must have come since the SIM moved
 *   to its carrier; then it camps there. While camping the phone re-reads the MIB every few seconds.
 * - On a new cell the phone reads SIB 1 and SIB 3 before camping, but not when returning to a known cell (e.g. after
 *   the other SIM's call took the radio for a few seconds), so the LAC and cell are kept per carrier and a later SIB
 *   there names a newer cell. In a call the phone reads no broadcast, so the cell stays the one the connection started
 *   on.
 */
class UmtsBroadcast {
    /** One network's cell as a radio last heard it, each part with its time. */
    private class Heard(val mcc: String, val mnc: String) {
        var lac: Int? = null
        var lacAt = 0L
        var cell: Long? = null
        var cellAt = 0L
        var at = 0L
    }

    /** A segmented block being joined: its SIB-Type and the segments so far. */
    private class Joining(val type: Int, val parts: Array<BooleanArray?>)

    /** By radio (the modem's: SIM slot + 1). */
    private val open = HashMap<Int, Heard>()
    private val networks = HashMap<Int, HashMap<String, Heard>>()
    private val joining = HashMap<Int, Joining>()

    /** LAC and cell heard on each carrier, by radio, network and UARFCN. */
    private val kept = HashMap<Triple<Int, String, Int>, Pair<Int?, Long?>>()

    /** Takes a BCH block (its PDU) heard on [radio] at [at]. */
    @Synchronized
    fun heard(radio: Int, at: Long, pdu: ByteArray) {
        for (part in UmtsBch.parts(pdu)) {
            val whole = when (part.kind) {
                UmtsBch.Kind.COMPLETE -> part.bits
                UmtsBch.Kind.FIRST -> {
                    joining[radio] = Joining(part.type, arrayOfNulls<BooleanArray>(part.index).also { it[0] = part.bits })
                    null
                }
                UmtsBch.Kind.SUBSEQUENT, UmtsBch.Kind.LAST -> {
                    val joined = joining[radio]?.takeIf { it.type == part.type && part.index < it.parts.size }
                    joined?.parts?.set(part.index, part.bits)
                    if (part.kind == UmtsBch.Kind.LAST && joined != null) {
                        joining.remove(radio)
                        joined.parts.takeIf { parts -> parts.all { it != null } }?.let { parts -> parts.fold(BooleanArray(0)) { all, bits -> all + bits!! } }
                    } else {
                        null
                    }
                }
            } ?: continue
            when (part.type) {
                UmtsBch.MIB -> UmtsBch.mibPlmn(whole)?.let { (mcc, mnc) ->
                    open[radio] = networks.getOrPut(radio) { HashMap() }.getOrPut(mcc + mnc) { Heard(mcc, mnc) }.also { it.at = at }
                }
                UmtsBch.SIB1 -> open[radio]?.let { cell -> UmtsBch.sib1Lac(whole)?.let { cell.lac = it; cell.lacAt = at } }
                UmtsBch.SIB3 -> open[radio]?.let { cell -> UmtsBch.sib3Cell(whole)?.let { cell.cell = it; cell.cellAt = at } }
            }
        }
    }

    /**
     * The item for [radio]'s cell on [carrier] (downlink UARFCN, where the SIM has been since [since]) of [network]
     * (MCC+MNC of the network the phone is on, "26202"; null or empty: the network of the last MIB); null while no MIB
     * of that network has come since, i.e. the SIM isn't camping there. What it names is kept for the carrier unless
     * [keep] is false (in a connection the carrier may change under the cell it started on). Layout: flags (1 PLMN,
     * 2 LAC, 4 cell), the PLMN in BCD as TS 24.008 writes it, the LAC big-endian, the cell identity as u32 LE.
     */
    @Synchronized
    fun item(radio: Int, network: String?, carrier: Int, since: Long, now: Long, keep: Boolean = true): SdmItem? {
        val heard = (if (network.isNullOrEmpty()) open[radio] else networks[radio]?.get(network)) ?: return null
        if (heard.at < since) return null
        val key = Triple(radio, heard.mcc + heard.mnc, carrier)
        val before = kept[key]
        val lac = heard.lac?.takeIf { heard.lacAt >= since } ?: before?.first
        val cell = heard.cell?.takeIf { heard.cellAt >= since } ?: before?.second
        if (keep && (lac != null || cell != null)) kept[key] = lac to cell
        val digits = (heard.mcc + heard.mnc).map { it - '0' }
        val mnc3 = if (heard.mnc.length == 3) digits[5] else 0xF
        val bytes = ByteArray(10)
        bytes[0] = (1 or (if (lac != null) 2 else 0) or (if (cell != null) 4 else 0)).toByte()
        bytes[1] = ((digits[1] shl 4) or digits[0]).toByte()
        bytes[2] = ((mnc3 shl 4) or digits[2]).toByte()
        bytes[3] = ((digits[4] shl 4) or digits[3]).toByte()
        if (lac != null) {
            bytes[4] = (lac shr 8).toByte()
            bytes[5] = lac.toByte()
        }
        if (cell != null) for (k in 0 until 4) bytes[6 + k] = (cell shr (8 * k)).toByte()
        return SdmItem((now - heard.at).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), bytes)
    }
}
