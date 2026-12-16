package com.efira.app.modem.asn1

import com.efira.app.modem.asn1.NasLte.half
import com.efira.app.modem.asn1.NasLte.leaf

/**
 * SMS transfer layer PDUs (TS 23.040 §9.2): SMS-DELIVER, -SUBMIT, -STATUS-REPORT, -COMMAND and the two reports, with
 * addresses, times, data coding (TS 23.038 §4), the user data header and the text. The type bits name different
 * messages in each direction (§9.2.3.1) and a report has a failure cause only inside RP-ERROR, so the caller says both.
 * A message cut short keeps what was read; the rest is shown as bytes.
 */
internal object SmsTpdu {
    private class Cut : Exception()

    private class Reader(val b: ByteArray) {
        var at = 0
        val left get() = b.size - at
        fun u8(): Int = if (at < b.size) b[at++].toInt() and 0xFF else throw Cut()
        fun take(count: Int): ByteArray = if (count <= left) b.copyOfRange(at, at + count).also { at += count } else throw Cut()
    }

    fun decode(name: String, b: ByteArray, fromPhone: Boolean, error: Boolean): AsnNode {
        if (b.isEmpty()) return leaf(name, "empty")
        val r = Reader(b)
        val parts = ArrayList<AsnNode>()
        try {
            read(r, parts, fromPhone, error)
        } catch (_: Cut) {
            // Fields read so far stay.
        }
        if (r.at < b.size) parts += leaf("rest", AsnSchema.hex(b.copyOfRange(r.at, b.size)))
        return AsnNode(name, null, parts)
    }

    private fun read(r: Reader, parts: MutableList<AsnNode>, fromPhone: Boolean, error: Boolean) {
        val first = r.u8()
        val type = first and 0x03
        val udhi = first and 0x40 != 0
        fun flag(name: String, bit: Int, on: String, off: String) {
            parts += leaf(name, if (first and bit != 0) on else off)
        }
        parts += leaf("tpMessageType", "$type (${(if (fromPhone) TYPES_FROM_PHONE else TYPES_TO_PHONE)[type]})")
        when {
            // SMS-SUBMIT (§9.2.2.2).
            fromPhone && type == 1 -> {
                val validity = (first shr 3) and 0x03
                flag("tpRejectDuplicates", 0x04, "yes", "no")
                parts += leaf("tpValidityPeriodFormat", listOf("not present", "enhanced", "relative", "absolute")[validity])
                flag("tpStatusReportRequest", 0x20, "requested", "not requested")
                flag("tpReplyPath", 0x80, "set", "not set")
                parts += leaf("tpMessageReference", r.u8().toString())
                parts += address("tpDestinationAddress", r)
                parts += leaf("tpProtocolIdentifier", protocol(r.u8()))
                val coding = Coding(r.u8())
                parts += leaf("tpDataCodingScheme", coding.text)
                when (validity) {
                    1 -> parts += leaf("tpValidityPeriod", AsnSchema.hex(r.take(7)))
                    2 -> parts += leaf("tpValidityPeriod", relative(r.u8()))
                    3 -> parts += NasLte.timeAndZone("tpValidityPeriod", r.take(7))
                }
                userData(r, parts, coding, udhi)
            }
            // SMS-DELIVER (§9.2.2.1).
            !fromPhone && type == 0 -> {
                flag("tpMoreMessagesToSend", 0x04, "no", "yes")
                flag("tpStatusReportIndication", 0x20, "report will be returned", "no report")
                flag("tpReplyPath", 0x80, "set", "not set")
                parts += address("tpOriginatingAddress", r)
                parts += leaf("tpProtocolIdentifier", protocol(r.u8()))
                val coding = Coding(r.u8())
                parts += leaf("tpDataCodingScheme", coding.text)
                parts += NasLte.timeAndZone("tpServiceCentreTimeStamp", r.take(7))
                userData(r, parts, coding, udhi)
            }
            // SMS-STATUS-REPORT (§9.2.2.3).
            !fromPhone && type == 2 -> {
                flag("tpMoreMessagesToSend", 0x04, "no", "yes")
                flag("tpStatusReportQualifier", 0x20, "of a command", "of a submit")
                parts += leaf("tpMessageReference", r.u8().toString())
                parts += address("tpRecipientAddress", r)
                parts += NasLte.timeAndZone("tpServiceCentreTimeStamp", r.take(7))
                parts += NasLte.timeAndZone("tpDischargeTime", r.take(7))
                parts += leaf("tpStatus", status(r.u8()))
                if (r.left > 0) optional(r, parts, udhi)
            }
            // SMS-DELIVER-REPORT and SMS-SUBMIT-REPORT (§9.2.2.1a, §9.2.2.2a): the submit report adds the time stamp.
            fromPhone && type == 0 || !fromPhone && type == 1 -> {
                if (error) parts += leaf("tpFailureCause", failure(r.u8()))
                val indicator = indicator(r)
                if (!fromPhone) parts += NasLte.timeAndZone("tpServiceCentreTimeStamp", r.take(7))
                optional(r, parts, udhi, indicator)
            }
            // SMS-COMMAND (§9.2.2.4).
            fromPhone && type == 2 -> {
                flag("tpStatusReportRequest", 0x20, "requested", "not requested")
                parts += leaf("tpMessageReference", r.u8().toString())
                parts += leaf("tpProtocolIdentifier", protocol(r.u8()))
                parts += leaf("tpCommandType", r.u8().let { half(listOf("enquiry", "cancel status report request", "delete", "enable status report request"))(it) })
                parts += leaf("tpMessageNumber", r.u8().toString())
                parts += address("tpDestinationAddress", r)
                val length = r.u8()
                if (length > 0) parts += leaf("tpCommandData", AsnSchema.hex(r.take(minOf(length, r.left))))
            }
        }
    }

    // ── Fields ────────────────────────────────────────────────────────────

    /** Report parameters by TP-PI (§9.2.3.27): protocol identifier, coding scheme, user data, each only if flagged. */
    private fun optional(r: Reader, parts: MutableList<AsnNode>, udhi: Boolean, given: Int? = null) {
        val indicator = given ?: indicator(r)
        if (indicator and 0x01 != 0) parts += leaf("tpProtocolIdentifier", protocol(r.u8()))
        val coding = Coding(if (indicator and 0x02 != 0) r.u8() else 0)
        if (indicator and 0x02 != 0) parts += leaf("tpDataCodingScheme", coding.text)
        if (indicator and 0x04 != 0) userData(r, parts, coding, udhi)
    }

    /** TP-PI's first octet; further ones (extension bit 7) carry no parameter yet and are skipped. */
    private fun indicator(r: Reader): Int {
        if (r.left == 0) return 0
        val first = r.u8()
        var octet = first
        while (octet and 0x80 != 0 && r.left > 0) octet = r.u8()
        return first
    }

    /**
     * An address (§9.1.2.5): digit count (for a name, the count of 4-bit halves it fills), type, then two digits per
     * octet, low half first. An alphanumeric one is packed GSM 7-bit.
     */
    private fun address(name: String, r: Reader): AsnNode {
        val count = r.u8()
        val kind = r.u8()
        val value = r.take((count + 1) / 2)
        val ton = (kind shr 4) and 0x07
        val parts = arrayListOf(
            leaf("typeOfNumber", half(listOf("unknown", "international", "national", "network specific", "subscriber", "alphanumeric", "abbreviated"))(ton)),
            leaf("numberingPlan", half(listOf("unknown", "ISDN/telephony", "", "data", "telex", "service centre specific 1", "service centre specific 2", "", "national", "private", "ERMES"))(kind and 0x0F)),
        )
        if (ton == 5) {
            parts += leaf("name", Gsm7.unpack(value, 0, count * 4 / 7).trim())
        } else {
            parts += leaf("digits", buildString {
                for (octet in value) for (digit in intArrayOf(octet.toInt() and 0x0F, (octet.toInt() shr 4) and 0x0F)) {
                    if (length < count && digit != 0x0F) append("0123456789*#abc"[digit])
                }
            })
        }
        return AsnNode(name, null, parts)
    }

    /** TP-PID (§9.2.3.9): plain SMS, telematic interworking, or a message type (type 0 is the silent one). */
    private fun protocol(value: Int): String {
        val words = when (value shr 6) {
            0 -> when {
                value == 0 -> "default"
                value and 0x20 != 0 -> "telematic interworking" + (DEVICES[value and 0x1F]?.let { ": $it" } ?: "")
                else -> "SME-to-SME protocol ${value and 0x1F}"
            }
            1 -> MESSAGE_TYPES[value and 0x3F] ?: "message type ${value and 0x3F}"
            2 -> "reserved"
            else -> "service centre specific"
        }
        return "0x%02x ($words)".format(value)
    }

    /** TP-VP relative (§9.2.3.12.1). */
    private fun relative(value: Int): String = when {
        value <= 143 -> duration((value + 1) * 5)
        value <= 167 -> duration(12 * 60 + (value - 143) * 30)
        value <= 196 -> "${value - 166} days"
        else -> "${value - 192} weeks"
    }

    private fun duration(minutes: Int): String = when {
        minutes < 60 -> "$minutes min"
        minutes % 60 == 0 -> "${minutes / 60} h"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }

    /** TP-ST (§9.2.3.15): class in bits 6–5, reason in bits 4–0. */
    private fun status(value: Int): String {
        val reason = value and 0x1F
        val reasons = when ((value shr 5) and 0x03) {
            0 -> listOf("received by the recipient", "forwarded, delivery not confirmed", "replaced by the service centre")
            2 -> listOf(
                "remote procedure error", "incompatible destination", "connection rejected by the recipient", "not obtainable",
                "quality of service not available", "no interworking available", "validity period expired", "deleted by the sender",
                "deleted by the service centre", "message does not exist",
            )
            else -> listOf("congestion", "recipient busy", "no response from the recipient", "service rejected", "quality of service not available", "error in the recipient")
        }
        val kind = listOf("completed", "temporary error, still trying", "permanent error", "temporary error, no longer trying")[(value shr 5) and 0x03]
        return "0x%02x ($kind: ${reasons.getOrNull(reason) ?: if (reason >= 0x10) "service centre specific" else "reserved"})".format(value)
    }

    private fun failure(value: Int): String = "0x%02x (${FAILURES[value] ?: if (value in 0xE0..0xFE) "application specific" else "reserved"})".format(value)

    /**
     * TP-DCS (TS 23.038 §4): the alphabet, whether compressed, the class, and the message waiting groups. Reserved
     * groups are read as GSM 7-bit, as §4 tells a receiver to.
     */
    private class Coding(value: Int) {
        /** 0 GSM 7-bit, 1 8-bit data, 2 UCS-2. */
        val alphabet: Int
        val compressed: Boolean
        val text: String

        init {
            var alphabet = 0
            var compressed = false
            val words = ArrayList<String>()
            var messageClass: Int? = null
            when (value shr 4) {
                in 0x0..0x7 -> {
                    compressed = value and 0x20 != 0
                    alphabet = (value shr 2) and 0x03
                    if (value and 0x10 != 0) messageClass = value and 0x03
                    if (value shr 6 == 1) words += "marked for deletion"
                }
                0xC, 0xD, 0xE -> {
                    if (value shr 4 == 0xE) alphabet = 2
                    words += listOf("voicemail", "fax", "e-mail", "other")[value and 0x03] + " waiting " + (if (value and 0x08 != 0) "on" else "off")
                    if (value shr 4 == 0xC) words += "discard"
                }
                0xF -> {
                    if (value and 0x04 != 0) alphabet = 1
                    messageClass = value and 0x03
                }
                else -> words += "reserved"
            }
            if (alphabet == 3) {
                alphabet = 0
                words += "reserved alphabet"
            }
            val head = listOf("GSM 7-bit", "8-bit data", "UCS-2")[alphabet] + if (compressed) ", compressed" else ""
            messageClass?.let { words += listOf("class 0: flash", "class 1: phone", "class 2: SIM", "class 3: terminal")[it] }
            this.alphabet = alphabet
            this.compressed = compressed
            text = "0x%02x (".format(value) + (listOf(head) + words).joinToString(", ") + ")"
        }
    }

    /**
     * TP-UDL and TP-UD (§9.2.3.16, §9.2.3.24): the length counts septets in GSM 7-bit, else octets, header included.
     * After a header GSM 7-bit text starts on the next septet boundary.
     */
    private fun userData(r: Reader, parts: MutableList<AsnNode>, coding: Coding, udhi: Boolean) {
        val length = r.u8()
        val septets = coding.alphabet == 0 && !coding.compressed
        parts += leaf("tpUserDataLength", "$length " + if (septets) "septets" else "octets")
        if (length == 0) return
        val data = r.take(minOf(if (septets) (length * 7 + 7) / 8 else length, r.left))
        var start = 0
        if (udhi && data.isNotEmpty()) {
            val headerLength = data[0].toInt() and 0xFF
            start = minOf(1 + headerLength, data.size)
            parts += header(data.copyOfRange(1, start))
        }
        when {
            start >= data.size -> Unit
            coding.compressed -> parts += leaf("data", AsnSchema.hex(data.copyOfRange(start, data.size)))
            // 8-bit data that is plain ASCII (a visual voicemail command, say) reads as text.
            coding.alphabet == 1 -> parts += data.copyOfRange(start, data.size).let { octets ->
                if (octets.all { it in 0x20..0x7E || it == 0x0A.toByte() || it == 0x0D.toByte() }) leaf("text", shown(String(octets, Charsets.US_ASCII)))
                else leaf("data", AsnSchema.hex(octets))
            }
            coding.alphabet == 2 -> {
                val end = start + (data.size - start) / 2 * 2
                parts += leaf("text", shown(String(data, start, end - start, Charsets.UTF_16BE)))
            }
            else -> {
                // The header and its fill bits take whole septets.
                val skipped = (start * 8 + 6) / 7
                parts += leaf("text", shown(Gsm7.unpack(data, skipped * 7, length - skipped)))
            }
        }
    }

    /** Line breaks shown as ⏎, so the text stays on its field's line. */
    private fun shown(text: String) = text.replace("\r\n", " ⏎ ").replace('\n', '⏎').replace('\r', '⏎')

    /** User data header (§9.2.3.24): information elements, each type, length and value. */
    private fun header(b: ByteArray): AsnNode {
        val parts = ArrayList<AsnNode>()
        var at = 0
        while (at + 2 <= b.size) {
            val id = b[at].toInt() and 0xFF
            val size = b[at + 1].toInt() and 0xFF
            if (at + 2 + size > b.size) break
            val v = b.copyOfRange(at + 2, at + 2 + size)
            fun u8(index: Int) = v[index].toInt() and 0xFF
            parts += when {
                id == 0x00 && size == 3 -> leaf("concatenated", "part ${u8(2)} of ${u8(1)}, reference ${u8(0)}")
                id == 0x08 && size == 4 -> leaf("concatenated", "part ${u8(3)} of ${u8(2)}, reference ${(u8(0) shl 8) or u8(1)}")
                id == 0x04 && size == 2 -> leaf("applicationPorts", "destination ${port(u8(0))}, origin ${u8(1)}")
                id == 0x05 && size == 4 -> leaf("applicationPorts", "destination ${port((u8(0) shl 8) or u8(1))}, origin ${(u8(2) shl 8) or u8(3)}")
                id == 0x01 && size == 2 -> leaf(
                    "specialMessageIndication",
                    listOf("voicemail", "fax", "e-mail", "other")[u8(0) and 0x03] + ": ${u8(1)} waiting" + if (u8(0) and 0x80 != 0) ", store" else "",
                )
                id == 0x24 && size == 1 -> leaf("nationalLanguageSingleShift", language(u8(0)))
                id == 0x25 && size == 1 -> leaf("nationalLanguageLockingShift", language(u8(0)))
                else -> leaf("element 0x%02x".format(id), AsnSchema.hex(v))
            }
            at += 2 + size
        }
        if (at < b.size) parts += leaf("rest", AsnSchema.hex(b.copyOfRange(at, b.size)))
        return AsnNode("userDataHeader", null, parts)
    }

    /** Port 2948 carries WAP Push (MMS notifications among them). */
    private fun port(value: Int) = if (value == 2948) "2948 (WAP Push)" else value.toString()

    /** TS 23.038 §6.2.1.2.4: the national language tables. */
    private fun language(value: Int) = half(
        listOf("", "Turkish", "Spanish", "Portuguese", "Bengali", "Gujarati", "Hindi", "Kannada", "Malayalam", "Oriya", "Punjabi", "Tamil", "Telugu", "Urdu"),
    )(value)

    private val TYPES_FROM_PHONE = listOf("SMS-DELIVER-REPORT", "SMS-SUBMIT", "SMS-COMMAND", "reserved")
    private val TYPES_TO_PHONE = listOf("SMS-DELIVER", "SMS-SUBMIT-REPORT", "SMS-STATUS-REPORT", "reserved")

    /** §9.2.3.9 with bits 7–6 = 01: the message type. */
    private val MESSAGE_TYPES = mapOf(
        0x00 to "short message type 0", 0x01 to "replace short message type 1", 0x02 to "replace short message type 2",
        0x03 to "replace short message type 3", 0x04 to "replace short message type 4", 0x05 to "replace short message type 5",
        0x06 to "replace short message type 6", 0x07 to "replace short message type 7", 0x08 to "device triggering",
        0x1E to "enhanced message service (obsolete)", 0x1F to "return call message", 0x3C to "ANSI-136 R-DATA",
        0x3D to "ME data download", 0x3E to "ME de-personalization", 0x3F to "(U)SIM data download",
    )

    /** §9.2.3.9 with bit 5 set: the device the service centre interworks with. */
    private val DEVICES = mapOf(
        0x01 to "telex", 0x02 to "group 3 telefax", 0x03 to "group 4 telefax", 0x04 to "voice telephone", 0x05 to "ERMES",
        0x06 to "National Paging system", 0x07 to "Videotex", 0x11 to "X.400", 0x12 to "Internet e-mail", 0x1F to "GSM/UMTS mobile station",
    )

    /** TP-FCS (§9.2.3.22). */
    private val FAILURES = mapOf(
        0x80 to "telematic interworking not supported", 0x81 to "short message type 0 not supported", 0x82 to "cannot replace short message",
        0x8F to "unspecified TP-PID error", 0x90 to "data coding scheme (alphabet) not supported", 0x91 to "message class not supported",
        0x9F to "unspecified TP-DCS error", 0xA0 to "command cannot be actioned", 0xA1 to "command unsupported", 0xAF to "unspecified TP-Command error",
        0xB0 to "TPDU not supported", 0xC0 to "SC busy", 0xC1 to "no SC subscription", 0xC2 to "SC system failure", 0xC3 to "invalid SME address",
        0xC4 to "destination SME barred", 0xC5 to "SM rejected, duplicate SM", 0xC6 to "TP-VPF not supported", 0xC7 to "TP-VP not supported",
        0xD0 to "(U)SIM SMS storage full", 0xD1 to "no SMS storage capability in (U)SIM", 0xD2 to "error in MS", 0xD3 to "memory capacity exceeded",
        0xD4 to "(U)SIM Application Toolkit busy", 0xD5 to "(U)SIM data download error", 0xFF to "unspecified error cause",
    )
}

/** The GSM 7-bit default alphabet and its extension table (TS 23.038 §6.2.1). */
internal object Gsm7 {
    private const val BASIC = "@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞ\u001bÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà"
    private val EXTENSION = mapOf(0x0A to '\u000c', 0x14 to '^', 0x28 to '{', 0x29 to '}', 0x2F to '\\', 0x3C to '[', 0x3D to '~', 0x3E to ']', 0x40 to '|', 0x65 to '€')

    /** The basic table's character for [septet] (bit 8 ignored). */
    fun char(septet: Int): Char = BASIC[septet and 0x7F]

    /** One character a byte with bit 8 clear, as in SIM alpha identifiers (TS 31.101 / 102 221 Annex A); FF ends the text. */
    fun unpacked(b: ByteArray): String = buildString {
        var escaped = false
        for (byte in b) {
            val value = byte.toInt() and 0xFF
            if (value == 0xFF) break
            val septet = value and 0x7F
            when {
                escaped -> {
                    append(EXTENSION[septet] ?: BASIC[septet])
                    escaped = false
                }
                septet == 0x1B -> escaped = true
                else -> append(BASIC[septet])
            }
        }
    }

    /** [count] septets packed from bit [fromBit] on, low bits first; escape 0x1B takes the next septet from the extension table. */
    fun unpack(b: ByteArray, fromBit: Int, count: Int): String = buildString {
        var escaped = false
        for (index in 0 until count) {
            val bit = fromBit + index * 7
            if (bit / 8 >= b.size) break
            val low = b[bit / 8].toInt() and 0xFF
            val high = if (bit / 8 + 1 < b.size) b[bit / 8 + 1].toInt() and 0xFF else 0
            val septet = ((low or (high shl 8)) shr (bit % 8)) and 0x7F
            when {
                escaped -> {
                    append(EXTENSION[septet] ?: BASIC[septet])
                    escaped = false
                }
                septet == 0x1B -> escaped = true
                else -> append(BASIC[septet])
            }
        }
    }
}
