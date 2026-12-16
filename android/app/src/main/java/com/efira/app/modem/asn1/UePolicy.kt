package com.efira.app.modem.asn1

/**
 * Decodes a UE policy container (payload container type 5 of a 5G NAS transport): a UE policy delivery service
 * message (TS 24.501 Annex D), i.e. the network's MANAGE UE POLICY COMMAND with policy sections, the phone's
 * responses, and its UE STATE INDICATION of the sections it holds.
 *
 * URSP rules (TS 24.526 §5.2) are decoded in full: which traffic a rule matches (all, an app by OS and app ID, a DNN,
 * an address, a port…) and its routes in order (slice, DNN, SSC mode, session type, access). This is how an operator
 * routes an app's traffic to its own slice; Android requests one by capability ("PRIORITIZE_LATENCY" with the Android
 * OS Id), not by app. ANDSP and other policy types stay bytes, as does anything from the first element that doesn't
 * fit; the rest is still decoded.
 *
 * A [trace] gets each value's position under its displayed name (for the anonymised copy, NasMask); type IDs and
 * lengths are structure and not reported.
 */
internal object UePolicy {
    fun decode(b: ByteArray, trace: NasTrace? = null): List<AsnNode>? {
        if (b.size < 2) return null
        val c = Cursor(b, 0, b.size, trace)
        val out = ArrayList<AsnNode>()
        out += leaf("procedureTransactionIdentity", c.u8("procedureTransactionIdentity").toString())
        val type = c.u8()
        out += leaf("messageType", "0x%02x".format(type) + (TYPES[type]?.let { " ($it)" } ?: ""))
        guarded(c, out) {
            when (type) {
                1 -> {
                    out += sections(c.lve())
                    optional(c, out)
                }
                3 -> out += results(c.lve())
                4 -> {
                    out += upsis(c.lve())
                    out += leaf("uePolicyClassmark", classmark(c.lv("uePolicyClassmark")))
                    optional(c, out)
                }
                5 -> out += leaf("requestedUePolicies", AsnSchema.hex(c.lv("requestedUePolicies")))
                6 -> out += leaf("updsCause", cause(c.u8("updsCause")))
            }
        }
        if (c.left > 0) out += leaf("undecoded", AsnSchema.hex(c.field("undecoded", c.left)))
        trace?.end(c.at)
        trace?.done()
        return out
    }

    /** Optional elements after the mandatory ones: UE OS Id (0x41), UE policy classmark (0x42). */
    private fun optional(c: Cursor, out: MutableList<AsnNode>) {
        out += items(c) { item ->
            listOf(
                when (val iei = item.u8()) {
                    0x41 -> leaf("ueOsId", item.lv("ueOsId").toList().chunked(16).joinToString(", ") { osId(it.toByteArray()) })
                    0x42 -> leaf("uePolicyNetworkClassmark", item.lv("uePolicyNetworkClassmark").let { value ->
                        if (value.isNotEmpty() && u8(value, 0) and 1 != 0) "URSP of non-subscribed SNPNs not accepted" else "URSP of non-subscribed SNPNs accepted"
                    })
                    else -> "element 0x%02x".format(iei).let { name -> leaf(name, AsnSchema.hex(item.lv(name))) }
                },
            )
        }
    }

    // ── Sections (D.6.2) ──────────────────────────────────────────────

    /**
     * UE policy section management list: per PLMN, instructions that each replace a section (by UPSC) with new policy
     * parts; an instruction without content deletes the section.
     */
    private fun sections(c: Cursor): List<AsnNode> = items(c) { item ->
        val sublist = item.lve()
        val plmn = NasLte.plmn(sublist.field("plmn", 3), 0)
        items(sublist) { one ->
            val instruction = one.lve()
            val parts = arrayListOf(leaf("plmn", plmn), leaf("upsc", instruction.u16("upsc").toString()))
            if (instruction.left == 0) parts += leaf("contents", "none: the section is deleted")
            parts += items(instruction, ::policyPart)
            listOf(AsnNode("uePolicySection", null, parts))
        }
    }

    /** A UE policy part: URSP decoded, other types as bytes. */
    private fun policyPart(c: Cursor): List<AsnNode> {
        val part = c.lve()
        val type = part.u8() and 0x0F
        if (type == 1) return items(part, ::ursp)
        val name = PART_TYPES.getOrElse(type) { "uePolicyPart $type" }
        return listOf(leaf(name, AsnSchema.hex(part.field(name, part.left))))
    }

    // ── URSP (TS 24.526 §5.2) ─────────────────────────────────────────

    private fun ursp(c: Cursor): List<AsnNode> {
        val rule = c.lve()
        val parts = arrayListOf(leaf("precedence", rule.u8("precedence").toString()))
        val traffic = rule.lve()
        parts += AsnNode("trafficDescriptor", null, items(traffic, ::trafficComponent))
        parts += items(rule.lve(), ::routeSelectionDescriptor)
        if (rule.left > 0) parts += leaf("more", AsnSchema.hex(rule.field("more", rule.left)))
        return listOf(AsnNode("urspRule", null, parts))
    }

    /** One traffic descriptor component (Table 5.2.1); all components of a descriptor must match. */
    private fun trafficComponent(c: Cursor): List<AsnNode> = when (val type = c.u8()) {
        0x01 -> listOf(leaf("matchAll", "all traffic"))
        0x08 -> listOf(leaf("osId", osId(c.field("osId", 16))), leaf("osAppId", text(c.lv("osAppId"))))
        0x10 -> listOf(leaf("ipv4RemoteAddress", ipv4Mask(c.field("ipv4RemoteAddress", 8))))
        0x21 -> listOf(leaf("ipv6RemoteAddress", ipv6Prefix(c.field("ipv6RemoteAddress", 17))))
        0x30 -> listOf(leaf("protocolIdentifier", protocol(c.u8("protocolIdentifier"))))
        0x50 -> listOf(leaf("remotePort", c.u16("remotePort").toString()))
        0x51 -> listOf(leaf("remotePortRange", portRange(c.field("remotePortRange", 4))))
        0x52 -> {
            val bitmap = c.u8()
            val parts = ArrayList<AsnNode>()
            if (bitmap and 0x01 != 0) parts += leaf("ipv4RemoteAddress", ipv4Mask(c.field("ipv4RemoteAddress", 8)))
            if (bitmap and 0x02 != 0) parts += leaf("ipv6RemoteAddress", ipv6Prefix(c.field("ipv6RemoteAddress", 17)))
            if (bitmap and 0x04 != 0) parts += leaf("protocolIdentifier", protocol(c.u8("protocolIdentifier")))
            if (bitmap and 0x08 != 0) parts += leaf("remotePort", c.u16("remotePort").toString())
            if (bitmap and 0x10 != 0) parts += leaf("remotePortRange", portRange(c.field("remotePortRange", 4)))
            listOf(AsnNode("ip3Tuple", null, parts))
        }
        0x60 -> listOf(leaf("securityParameterIndex", AsnSchema.hex(c.field("securityParameterIndex", 4))))
        0x70 -> listOf(leaf("typeOfService", c.field("typeOfService", 2).let { "0x%02x mask 0x%02x".format(u8(it, 0), u8(it, 1)) }))
        0x80 -> listOf(leaf("flowLabel", c.field("flowLabel", 3).let { "0x%05x".format(((u8(it, 0) and 0x0F) shl 16) or (u8(it, 1) shl 8) or u8(it, 2)) }))
        0x81 -> listOf(leaf("destinationMacAddress", mac(c.field("destinationMacAddress", 6))))
        0x83 -> listOf(leaf("cTagVid", (c.u16("cTagVid") and 0x0FFF).toString()))
        0x84 -> listOf(leaf("sTagVid", (c.u16("sTagVid") and 0x0FFF).toString()))
        0x85, 0x86 -> (if (type == 0x85) "cTagPcpDei" else "sTagPcpDei").let { name -> c.u8(name).let { listOf(leaf(name, "PCP ${(it shr 1) and 7}, DEI ${it and 1}")) } }
        0x87 -> listOf(leaf("ethertype", "0x%04x".format(c.u16("ethertype"))))
        0x88 -> listOf(leaf("dnn", NasNr.dnn(c.lv("dnn"))))
        0x90 -> {
            val count = c.u8()
            listOf(leaf("connectionCapabilities", c.field("connectionCapabilities", count).joinToString(", ") { capability(it.toInt() and 0xFF) }))
        }
        0x91 -> listOf(leaf("destinationFqdn", NasNr.dnn(c.lv("destinationFqdn"))))
        0x92 -> listOf(leaf("regularExpression", text(c.lv("regularExpression"))))
        0xA0 -> listOf(leaf("osAppId", text(c.lv("osAppId"))))
        0xA1 -> listOf(leaf("destinationMacAddressRange", c.field("destinationMacAddressRange", 12).let { "${mac(it.copyOfRange(0, 6))} – ${mac(it.copyOfRange(6, 12))}" }))
        0xA2 -> listOf(leaf("pinId", text(c.lv("pinId"))))
        0xA3 -> listOf(leaf("connectivityGroupId", text(c.lv("connectivityGroupId"))))
        // Unknown length: the rest of the descriptor is its value.
        else -> "component 0x%02x".format(type).let { name -> listOf(leaf(name, AsnSchema.hex(c.field(name, c.left)))) }
    }

    private fun routeSelectionDescriptor(c: Cursor): List<AsnNode> {
        val descriptor = c.lve()
        val parts = arrayListOf(leaf("precedence", descriptor.u8("precedence").toString()))
        parts += items(descriptor.lve(), ::routeComponent)
        if (descriptor.left > 0) parts += leaf("more", AsnSchema.hex(descriptor.field("more", descriptor.left)))
        return listOf(AsnNode("routeSelectionDescriptor", null, parts))
    }

    /** One route selection descriptor component (Table 5.2.2): a property of the session the traffic must use. */
    private fun routeComponent(c: Cursor): List<AsnNode> = when (val type = c.u8()) {
        0x01 -> listOf(leaf("sscMode", "SSC mode ${c.u8("sscMode") and 7}"))
        0x02 -> listOf(leaf("sNssai", NasNr.slice(c.lv("sNssai"))))
        0x04 -> listOf(leaf("dnn", NasNr.dnn(c.lv("dnn"))))
        0x08 -> listOf(leaf("pduSessionType", NasNr.sessionType(c.u8("pduSessionType") and 7)))
        0x10 -> listOf(leaf("preferredAccessType", listOf("?", "3GPP", "non-3GPP").getOrElse(c.u8("preferredAccessType") and 3) { "?" }))
        0x11 -> listOf(leaf("multiAccessPreference", "yes"))
        0x20 -> listOf(leaf("nonSeamlessNon3gppOffload", "yes"))
        0x40 -> listOf(leaf("locationCriteria", AsnSchema.hex(c.lv("locationCriteria"))))
        0x80 -> listOf(leaf("timeWindow", c.field("timeWindow", 16).let { "${time(it, 0)} – ${time(it, 8)}" }))
        0x82 -> listOf(leaf("pduSessionPairId", c.u8("pduSessionPairId").toString()))
        0x83 -> listOf(leaf("rsn", c.u8("rsn").toString()))
        else -> "component 0x%02x".format(type).let { name -> listOf(leaf(name, AsnSchema.hex(c.field(name, c.left)))) }
    }

    // ── UE responses ──────────────────────────────────────────────────

    /** UE policy section management result (D.6.3): per PLMN, sections whose instruction failed, and the cause. */
    private fun results(c: Cursor): List<AsnNode> = items(c) { item ->
        val count = item.u8()
        val plmn = NasLte.plmn(item.field("plmn", 3), 0)
        (0 until count).map {
            AsnNode(
                "failedInstruction", null,
                listOf(
                    leaf("plmn", plmn), leaf("upsc", item.u16("upsc").toString()), leaf("instructionOrder", item.u16("instructionOrder").toString()),
                    leaf("updsCause", cause(item.u8("updsCause"))),
                ),
            )
        }
    }

    /** UPSI list (D.6.4): per PLMN, sections the phone holds. */
    private fun upsis(c: Cursor): List<AsnNode> = items(c) { item ->
        val sublist = item.lve()
        val plmn = NasLte.plmn(sublist.field("plmn", 3), 0)
        val codes = ArrayList<Int>()
        while (sublist.left > 0) codes += sublist.u16("upsc")
        listOf(AsnNode("upsiSublist", null, listOf(leaf("plmn", plmn), leaf("upscs", codes.joinToString(", ").ifEmpty { "none" }))))
    }

    /** UE policy classmark (D.6.5): support beyond URSP. */
    private fun classmark(b: ByteArray): String {
        val octet = if (b.isNotEmpty()) u8(b, 0) else 0
        val supported = CLASSMARK.filter { (bit, _) -> octet and bit != 0 }.map { it.second }
        return supported.joinToString(", ").ifEmpty { "nothing beyond URSP" }
    }

    // ── Parsing ───────────────────────────────────────────────────────

    /**
     * Octets from [at] to [end]; reading past the end throws like a ByteArray. Named reads go to the trace; unnamed
     * ones (types, lengths) are structure.
     */
    private class Cursor(val b: ByteArray, var at: Int, val end: Int, val trace: NasTrace?) {
        val left get() = end - at
        fun u8(): Int {
            if (at >= end) throw IndexOutOfBoundsException()
            return b[at++].toInt() and 0xFF
        }
        fun u16(): Int = (u8() shl 8) or u8()
        fun part(count: Int): Cursor {
            if (count < 0 || at + count > end) throw IndexOutOfBoundsException()
            return Cursor(b, at, at + count, trace).also { at += count }
        }
        fun lv(): Cursor = part(u8())
        fun lve(): Cursor = part(u16())
        fun rest(): ByteArray = b.copyOfRange(at, end).also { at = end }

        /** [count] octets of the value [name]. */
        fun field(name: String, count: Int): ByteArray {
            val from = at
            return part(count).rest().also { trace?.element(name, from, count) }
        }
        fun u8(name: String): Int = field(name, 1)[0].toInt() and 0xFF
        fun u16(name: String): Int = field(name, 2).let { ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF) }

        /** A value preceded by a one-octet length. */
        fun lv(name: String): ByteArray = field(name, u8())
    }

    /** Consecutive items to the end of [c]; one that doesn't fit stays bytes from its start. */
    private fun items(c: Cursor, item: (Cursor) -> List<AsnNode>): List<AsnNode> {
        val out = ArrayList<AsnNode>()
        while (c.left > 0) {
            val start = c.at
            try {
                out += item(c)
            } catch (_: IndexOutOfBoundsException) {
                c.at = start
                out += leaf("undecoded", AsnSchema.hex(c.field("undecoded", c.left)))
            }
        }
        return out
    }

    /** A message's mandatory elements; whatever doesn't fit is left to the caller to show as bytes. */
    private inline fun guarded(c: Cursor, out: MutableList<AsnNode>, read: () -> Unit) {
        val start = c.at
        val size = out.size
        try {
            read()
        } catch (_: IndexOutOfBoundsException) {
            while (out.size > size) out.removeAt(out.size - 1)
            c.at = start
        }
    }

    // ── Values ────────────────────────────────────────────────────────

    /** An OS Id is a UUID; Android's is shown by name. */
    private fun osId(b: ByteArray): String {
        val hex = AsnSchema.hex(b)
        if (hex.length != 32) return hex
        val uuid = "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
        return OS_IDS[uuid]?.let { "$it ($uuid)" } ?: uuid
    }

    /** Text if printable ASCII, else hex. */
    private fun text(b: ByteArray): String =
        if (b.isNotEmpty() && b.all { it in 0x20..0x7E }) String(b, Charsets.US_ASCII) else AsnSchema.hex(b)

    private fun ipv4(b: ByteArray) = b.joinToString(".") { (it.toInt() and 0xFF).toString() }
    private fun ipv4Mask(b: ByteArray) = "${ipv4(b.copyOfRange(0, 4))} mask ${ipv4(b.copyOfRange(4, 8))}"
    private fun ipv6Prefix(b: ByteArray) =
        b.copyOfRange(0, 16).toList().chunked(2).joinToString(":") { "%x".format(((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF)) } + "/${u8(b, 16)}"
    private fun portRange(b: ByteArray) = "${(u8(b, 0) shl 8) or u8(b, 1)}–${(u8(b, 2) shl 8) or u8(b, 3)}"
    private fun mac(b: ByteArray) = b.joinToString(":") { "%02x".format(it.toInt() and 0xFF) }

    /** NTP-like: UNIX epoch seconds, then a fraction (dropped). */
    private fun time(b: ByteArray, at: Int): String {
        val seconds = (u8(b, at).toLong() shl 24) or (u8(b, at + 1).toLong() shl 16) or (u8(b, at + 2).toLong() shl 8) or u8(b, at + 3).toLong()
        return java.time.Instant.ofEpochSecond(seconds).toString()
    }

    internal fun protocol(value: Int): String = PROTOCOLS[value]?.let { "$value ($it)" } ?: value.toString()

    private fun capability(value: Int): String = when (value) {
        in CAPABILITIES -> CAPABILITIES.getValue(value)
        in 0x20..0xA0 -> "operator specific 0x%02x".format(value)
        else -> "0x%02x".format(value)
    }

    private fun cause(value: Int): String = CAUSES[value]?.let { "$value ($it)" } ?: value.toString()

    private val TYPES = mapOf(
        1 to "manage UE policy command", 2 to "manage UE policy complete", 3 to "manage UE policy command reject",
        4 to "UE state indication", 5 to "UE policy provisioning request", 6 to "UE policy provisioning reject",
    )
    private val PART_TYPES = listOf("uePolicyPart 0", "ursp", "andsp", "v2xp", "prosep")
    internal const val ANDROID_OS_ID = "97a498e3-fc92-5c94-8986-0333d06e4e47"
    private val OS_IDS = mapOf(ANDROID_OS_ID to "Android")
    private val PROTOCOLS = mapOf(1 to "ICMP", 6 to "TCP", 17 to "UDP", 50 to "ESP", 58 to "ICMPv6")
    private val CAPABILITIES = mapOf(
        0x01 to "IMS", 0x02 to "MMS", 0x04 to "SUPL", 0x08 to "Internet", 0x10 to "LCS user plane positioning",
        0xA1 to "IoT delay-tolerant", 0xA2 to "IoT non-delay-tolerant", 0xA3 to "downlink streaming", 0xA4 to "uplink streaming",
        0xA5 to "vehicular communications", 0xA6 to "real time interactive", 0xA7 to "unified communications", 0xA8 to "background",
        0xA9 to "mission critical communications", 0xAA to "time critical communications", 0xAB to "low latency loss tolerant communications",
    )
    private val CLASSMARK = listOf(
        0x01 to "ANDSP", 0x02 to "URSP provisioning in EPS", 0x04 to "VPS URSP", 0x08 to "reporting URSP rule enforcement",
        0x10 to "extended 802.1Q C-TAG/S-TAG PCP/DEI",
    )

    /** UPDS causes (TS 24.587 §8.3.1), also used for failed instructions. */
    private val CAUSES = mapOf(
        31 to "request rejected, unspecified", 32 to "service option not supported", 34 to "service option temporarily out of order",
        35 to "PTI already in use", 95 to "semantically incorrect message", 96 to "invalid mandatory information",
        97 to "message type non-existent or not implemented", 98 to "message type not compatible with the protocol state",
        99 to "information element non-existent or not implemented", 100 to "conditional IE error", 111 to "protocol error, unspecified",
    )

    /**
     * The only app IDs Android sends with its OS Id (TrafficDescriptor.OsAppId): requested capabilities, never the app
     * itself; a trailing number distinguishes rules of the same capability.
     */
    internal val ANDROID_APP_IDS = Regex("(ENTERPRISE|PRIORITIZE_LATENCY|PRIORITIZE_BANDWIDTH|CBS|PRIORITIZE_UNIFIED_COMMUNICATIONS)\\d*")

    private fun u8(b: ByteArray, at: Int) = b[at].toInt() and 0xFF

    private fun leaf(name: String, value: String) = AsnNode(name, value, emptyList())
}
