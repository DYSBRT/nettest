package com.efira.app.modem.log

import com.efira.app.modem.Rat
import java.util.Calendar
import java.util.TimeZone

/** How a message field is treated in an anonymous log. [rat] and [codes]: the PCI (PSC) space it belongs to. */
internal enum class Rule(val rat: Rat? = null, val codes: Long = 0) {
    KEEP, ZERO,

    /** A cell identity, typed by width: NCI (36 bits), ECI (28), GSM CI (16). */
    CELL,

    /** A UMTS cell identity (28 bits), and an RNC id alone. */
    CELL_3G, RNC,

    /** A TAC (16 or 24 bits), and a LAC. */
    AREA, LOCATION_AREA,

    /** A connection or phone number (TMSI etc.), replaced consistently throughout the log. */
    TMSI,

    /** A 5G-S-TMSI (or its last 39 bits), its first 9 bits, and an AMF id, whole (24) or without the region (16). */
    AMF_TMSI, AMF_PART_2, AMF,
    LTE_CODE(Rat.LTE, 504), NR_CODE(Rat.NR, 1008), UMTS_CODE(Rat.WCDMA, 512),

    /** A BSIC: network and base station colour codes, three bits each. */
    BSIC,

    /** An APN: labels not known to be generic are overwritten. */
    APN,

    /** A NAS time (TS 24.008 §10.5.3.9): shifted like the log's times, the time zone cleared. */
    TIME,

    /** 2G message padding. */
    PADDING,
}

/** A pass over a message's fields in order: [Masking], [Learning] or [Looking]. */
internal abstract class Work(val data: ByteArray) {
    abstract fun integer(rule: Rule, at: Int, bits: Int, minimum: Long?, value: Long)
    abstract fun bits(rule: Rule, at: Int, bits: Int)
    open fun digit(name: String, value: Long) = Unit

    /** An identity's digits (IMSI, IMEI, phone number), reported before it is zeroed. */
    open fun identity(digits: String) = Unit

    /** A network-assigned address (PDN, PDU session) as octets, reported before it is zeroed. */
    open fun address(octets: ByteArray) = Unit

    /** Zeroes [bits] that nothing is known about. */
    fun nothing(at: Int, bits: Int) {
        if (bits > 0) bits(Rule.ZERO, at, bits)
    }
}

/** Replaces the fields in place. */
internal class Masking(data: ByteArray, private val mask: IdMask) : Work(data) {
    override fun integer(rule: Rule, at: Int, bits: Int, minimum: Long?, value: Long) {
        if (rule == Rule.KEEP) return
        val low = minimum ?: 0
        // Without a stand-in, the field's minimum.
        val masked = rule.rat?.takeIf { value in 0 until rule.codes }?.let { mask.code(it, value.toInt()).toLong() } ?: low
        Octets.put(data, at, bits, (masked - low).coerceAtLeast(0))
    }

    override fun bits(rule: Rule, at: Int, bits: Int) {
        when (rule) {
            Rule.KEEP -> return
            Rule.ZERO -> return Octets.zero(data, at, bits)
            Rule.PADDING -> return Octets.pad(data, at, bits)
            Rule.APN -> return Octets.write(data, at, AccessPoints.masked(Octets.read(data, at, bits)))
            Rule.TIME -> return Octets.write(data, at, NetworkTime.moved(Octets.read(data, at, bits), mask.shift))
            else -> if (bits > 64) return Octets.zero(data, at, bits)
        }
        Octets.put(data, at, bits, masked(rule, Octets.get(data, at, bits), bits))
    }

    private fun masked(rule: Rule, value: Long, bits: Int): Long = when (rule) {
        Rule.CELL -> when (bits) {
            36 -> mask.cell(Rat.NR, value)
            28 -> mask.cell(Rat.LTE, value)
            16 -> mask.cell(Rat.GSM, value)
            else -> 0
        }
        Rule.CELL_3G -> if (bits == 28) mask.cell(Rat.WCDMA, value) else 0
        Rule.RNC -> mask.rnc(value)
        Rule.AREA -> when (bits) {
            24 -> mask.area(Rat.NR, value.toInt()).toLong()
            16 -> mask.area(Rat.LTE, value.toInt()).toLong()
            else -> 0
        }
        Rule.LOCATION_AREA -> if (bits == 16) mask.area(Rat.WCDMA, value.toInt()).toLong() else 0
        Rule.TMSI -> mask.temporary(value, bits)
        Rule.AMF_TMSI -> mask.amfTmsi(value, bits)
        Rule.AMF_PART_2 -> mask.amf(value shl 7, 16) ushr 7
        Rule.AMF -> mask.amf(value, bits)
        Rule.BSIC -> if (bits == 6) mask.code(Rat.GSM, value.toInt()).toLong() else 0
        Rule.LTE_CODE, Rule.NR_CODE, Rule.UMTS_CODE -> if (value < rule.codes) mask.code(rule.rat!!, value.toInt()).toLong() else 0
        else -> 0
    }
}

/**
 * Collects the identities a message names into [known]. [own]: the message is about the phone itself, unlike a paging,
 * which names other phones too. Those are masked all the same, but only the phone's own are searched for in the copy:
 * a paging's thousands would reject messages that happen to contain one.
 */
internal class Learning(data: ByteArray, private val known: KnownIds, private val own: Boolean = true) : Work(data) {
    private val mcc = StringBuilder()
    private val mnc = StringBuilder()
    private var last = ""

    override fun integer(rule: Rule, at: Int, bits: Int, minimum: Long?, value: Long) = Unit

    override fun digit(name: String, value: Long) {
        val digits = if (name == "mcc") mcc else mnc
        if (last != name) digits.setLength(0)
        last = name
        digits.append(value)
    }

    override fun identity(digits: String) {
        if (own) known.identity(digits)
    }

    override fun address(octets: ByteArray) {
        if (own) known.address(octets)
    }

    override fun bits(rule: Rule, at: Int, bits: Int) {
        last = ""
        if (bits > 64) return
        when (rule) {
            Rule.CELL -> known.cell(if (bits == 36) Rat.NR else Rat.LTE, Octets.get(data, at, bits), "$mcc-$mnc")
            Rule.CELL_3G -> known.cell(Rat.WCDMA, Octets.get(data, at, bits), "")
            Rule.AREA, Rule.LOCATION_AREA -> known.areas += Octets.get(data, at, bits).toInt()
            // A TMSI, P-TMSI, M-TMSI or 5G-TMSI: 32 bits (a 5G-S-TMSI's last 32).
            Rule.TMSI -> if (own && bits == 32) known.temporary += Octets.get(data, at, bits)
            Rule.AMF_TMSI -> if (own && bits >= 39) known.temporary += Octets.get(data, at, bits) and 0xFFFFFFFFL
            else -> Unit
        }
    }
}

/** Digit encodings used in messages. */
internal object Digits {
    /**
     * Octets [from] to [until] of [data] as BCD: low nibble first, ending at a filler (F); [first] is a leading digit
     * (an identity's first, next to its type).
     */
    fun bcd(data: ByteArray, from: Int, until: Int, first: Int? = null): String = buildString {
        if (first != null) {
            if (first > 9) return@buildString
            append(first)
        }
        for (at in from until minOf(until, data.size)) {
            val octet = data[at].toInt() and 0xFF
            if (octet and 0x0F > 9) return@buildString
            append(octet and 0x0F)
            if (octet shr 4 > 9) return@buildString
            append(octet shr 4)
        }
    }

    /** A PLMN from its three octets (MCC, MNC): "26201", "310260". */
    fun plmn(data: ByteArray, at: Int): String {
        if (at + 3 > data.size) return ""
        fun digit(octet: Int, upper: Boolean) = (data[at + octet].toInt() shr (if (upper) 4 else 0)) and 0x0F
        val mnc3 = digit(1, true)
        return "${digit(0, false)}${digit(0, true)}${digit(1, false)}${digit(2, false)}${digit(2, true)}" + if (mnc3 <= 9) "$mnc3" else ""
    }

    /**
     * Bit patterns of a number in a message, by width (up to 64): one digit per nibble (ASN.1); BCD, two digits per
     * octet with the later one high (NAS, SMS), starting from the first or second digit (an identity's first sits next
     * to its type); and an IMSI's MSIN without the PLMN (SUCI).
     */
    fun patterns(number: String, add: (Int, Long) -> Unit) {
        if (number.length < KnownIds.LEAST_DIGITS || number.any { it !in '0'..'9' }) return
        val digits = number.map { it - '0' }
        val nibbles = digits.take(16)
        add(4 * nibbles.size, nibbles.fold(0L) { value, digit -> (value shl 4) or digit.toLong() })
        fun bcd(from: List<Int>) {
            val octets = (from.indices step 2).map { i -> ((from.getOrNull(i + 1) ?: 0x0F) shl 4) or from[i] }.take(8)
            if (octets.size >= 4) add(8 * octets.size, octets.fold(0L) { value, octet -> (value shl 8) or octet.toLong() })
        }
        bcd(digits)
        bcd(digits.drop(1))
        if (digits.size >= 14) {
            bcd(digits.drop(5))
            bcd(digits.drop(6))
        }
    }
}

/** Checks a masked message for anything it must no longer contain ([found]). */
internal class Looking(data: ByteArray, private val known: KnownIds) : Work(data) {
    var found: String? = null
        private set

    override fun integer(rule: Rule, at: Int, bits: Int, minimum: Long?, value: Long) {
        if (rule == Rule.ZERO && value != (minimum ?: 0)) found = "a number that was to be empty"
    }

    override fun bits(rule: Rule, at: Int, bits: Int) {
        when (rule) {
            Rule.ZERO -> for (bit in at until at + bits) if (Octets.get(data, bit, 1) != 0L) {
                found = "bytes that were to be empty"
                return
            }
            Rule.PADDING -> for (bit in at until at + bits) if (Octets.get(data, bit, 1) != Octets.filler(bit)) {
                found = "bytes that were to be filler"
                return
            }
            Rule.CELL, Rule.CELL_3G -> if (bits <= 64 && Octets.get(data, at, bits).let { it != 0L && it in known.cells }) found = "a cell's identity"
            Rule.AREA, Rule.LOCATION_AREA -> if (bits <= 32 && Octets.get(data, at, bits).let { it != 0L && it.toInt() in known.areas }) found = "an area's identity"
            Rule.APN -> if (!AccessPoints.known(Octets.read(data, at, bits))) found = "an access point's name"
            Rule.TIME -> if (!NetworkTime.early(Octets.read(data, at, bits))) found = "a date"
            else -> Unit
        }
    }
}

/** Bit access to a message, MSB first. */
internal object Octets {
    fun get(data: ByteArray, at: Int, bits: Int): Long {
        var value = 0L
        for (bit in at until at + bits) value = (value shl 1) or (data[bit ushr 3].toInt() shr (7 - (bit and 7)) and 1).toLong()
        return value
    }

    fun put(data: ByteArray, at: Int, bits: Int, value: Long) {
        for (index in 0 until bits) set(data, at + index, (value ushr (bits - 1 - index)) and 1L)
    }

    private fun set(data: ByteArray, bit: Int, value: Long) {
        val place = 0x80 ushr (bit and 7)
        data[bit ushr 3] = (if (value == 1L) data[bit ushr 3].toInt() or place else data[bit ushr 3].toInt() and place.inv()).toByte()
    }

    fun zero(data: ByteArray, at: Int, bits: Int) {
        for (bit in at until at + bits) set(data, bit, 0)
    }

    /** 2G padding bit at [bit]: 0x2B repeated. */
    fun filler(bit: Int): Long = (0x2B shr (7 - (bit and 7)) and 1).toLong()

    fun pad(data: ByteArray, at: Int, bits: Int) {
        for (bit in at until at + bits) set(data, bit, filler(bit))
    }

    /** [bits] from any bit offset as octets, the last one zero-padded. */
    fun read(data: ByteArray, from: Int, bits: Int): ByteArray =
        if (from and 7 == 0 && bits and 7 == 0) data.copyOfRange(from ushr 3, (from + bits) ushr 3)
        else ByteArray((bits + 7) / 8) { (get(data, from + it * 8, minOf(8, bits - it * 8)) shl (8 - minOf(8, bits - it * 8))).toByte() }

    fun write(data: ByteArray, at: Int, octets: ByteArray) {
        for (index in octets.indices) put(data, at + index * 8, 8, octets[index].toLong() and 0xFF)
    }
}

/** APN handling: length-prefixed labels. */
internal object AccessPoints {
    /** Generic labels of operator APNs; anything else may name a company. */
    private val KNOWN = Regex(
        "(?i)internet|pinternet|ims|sos|emergency|mms|xcap|ut|wap|web|www|data|gprs|epc|epc-ims|lte|umts|3g|4g|5g|nr|net|fast|mobile|default|general|hos|v4|v6|ipv4|ipv6|v4v6|dual|gaming|" +
            "telekom|t-mobile|tmobile|t-d1|vodafone|o2|interkom|e-plus|eplus|orange|kyivstar|ab|jeans|lifecell|umc|mts|3mob|trimob|utel|play|plus|three|ee|" +
            "com|org|3gppnetwork|de|ua|pl|at|ch|uk|fr|it|es|nl|cz|sk|ro|hu|tr|us|mcc\\d{3}|mnc\\d{3}",
    )

    private inline fun labels(name: ByteArray, label: (at: Int, text: String) -> Unit): Boolean {
        var at = 0
        while (at < name.size) {
            val length = name[at].toInt() and 0xFF
            if (length == 0 || at + 1 + length > name.size) return false
            label(at + 1, String(name, at + 1, length, Charsets.US_ASCII))
            at += 1 + length
        }
        return true
    }

    fun masked(name: ByteArray): ByteArray {
        val out = name.copyOf()
        val read = labels(name) { at, text -> if (!KNOWN.matches(text)) out.fill('x'.code.toByte(), at, at + text.length) }
        return if (read) out else ByteArray(name.size)
    }

    fun known(name: ByteArray): Boolean {
        var known = true
        val read = labels(name) { _, text -> if (!KNOWN.matches(text) && text.any { it != 'x' }) known = false }
        return if (read) known else name.all { it.toInt() == 0 }
    }
}

/** NAS network time: year, month, day, hour, minute, second and zone, one swapped-nibble BCD octet each. */
internal object NetworkTime {
    private val UTC = TimeZone.getTimeZone("UTC")

    private fun digits(octet: Byte): Int = (octet.toInt() and 0x0F) * 10 + (octet.toInt() shr 4 and 0x0F)
    private fun octet(value: Int): Byte = ((value % 10 shl 4) or (value / 10)).toByte()

    /** [value] shifted by [shift] ms, with no zone; zeros if it isn't a valid time or lands outside 1990–2009. */
    fun moved(value: ByteArray, shift: Long): ByteArray {
        val out = ByteArray(value.size)
        if (value.size != 7 || value.take(6).any { digits(it) > 99 }) return out
        val time = Calendar.getInstance(UTC).apply {
            clear()
            set(2000 + digits(value[0]), digits(value[1]) - 1, digits(value[2]), digits(value[3]), digits(value[4]), digits(value[5]))
            timeInMillis += shift
        }
        val fields = intArrayOf(Calendar.YEAR, Calendar.MONTH, Calendar.DAY_OF_MONTH, Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND)
        if (time.get(Calendar.YEAR) !in 1990..2009) return out
        fields.forEachIndexed { index, field ->
            out[index] = octet(when (field) {
                Calendar.YEAR -> time.get(field) % 100
                Calendar.MONTH -> time.get(field) + 1
                else -> time.get(field)
            })
        }
        return out
    }

    /** True for an anonymous log's time: zeroed, or in 1990–2009 with no zone. */
    fun early(value: ByteArray): Boolean = value.all { it.toInt() == 0 } || value.size == 7 && value[6].toInt() == 0 && (digits(value[0]) <= 9 || digits(value[0]) in 90..99)
}
