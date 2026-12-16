package com.efira.app.modem.asn1

import com.efira.app.modem.Pco

/**
 * Protocol configuration options (TS 24.008 §10.5.6.3) and the extended form (24.301 §9.9.4.26, 24.501 §9.11.4.6), the
 * same containers in a longer element: what the phone requests when setting up a PDP context, PDN connection or PDU
 * session (DNS servers, P-CSCFs, MTU, address allocation, supported features) and what the network answers. Shared by
 * 2G/3G, LTE and 5G and decoded the same way.
 *
 * Each container becomes a field named after it: an empty one is a request or flag ("dnsServerIpv6AddressRequest",
 * "pcscfReselectionSupport"); one with content carries the value ("dnsServerIpv6Address : 2a01:860:0:3::53",
 * "ipv4LinkMtu : 1500"). PPP protocols (IPCP, PAP, CHAP) show their packet: code and options. Some network containers
 * have a two-octet length, so when the direction is unknown ([uplink] null), the parse that ends exactly at the
 * element's end wins.
 */
internal object ConfigurationOptions {
    fun decode(name: String, b: ByteArray, uplink: Boolean?): AsnNode {
        if (b.isEmpty()) return AsnNode(name, null, emptyList())
        val read = when (uplink) {
            null -> listOf(read(b, true), read(b, false)).let { both -> both.firstOrNull { it.at == b.size } ?: both.maxBy { it.at } }
            else -> read(b, uplink)
        }
        val parts = ArrayList<AsnNode>()
        // Bits 1–3 of the first octet: configuration protocol, PPP (0) in every release so far.
        val protocol = u8(b, 0) and 0x07
        if (protocol != 0) parts += leaf("configurationProtocol", protocol.toString())
        parts += read.parts
        if (read.at < b.size) parts += leaf("more", AsnSchema.hex(b.copyOfRange(read.at, b.size)))
        return AsnNode(name, null, parts)
    }

    private class Read(val parts: List<AsnNode>, val at: Int)

    private fun read(b: ByteArray, uplink: Boolean): Read {
        val parts = ArrayList<AsnNode>()
        var at = 1
        while (at + 3 <= b.size) {
            val id = u16(b, at)
            val wide = Pco.wide(id, uplink)
            val head = if (wide) 4 else 3
            if (at + head > b.size) break
            val end = at + head + if (wide) u16(b, at + 2) else u8(b, at + 2)
            if (end > b.size) break
            parts += container(id, b.copyOfRange(at + head, end))
            at = end
        }
        return Read(parts, at)
    }

    private fun container(id: Int, c: ByteArray): AsnNode = when (id) {
        0x0001 -> address("pcscfIpv6Address", c, 16)
        0x0002 -> flag("imCnSubsystemSignallingFlag", c)
        0x0003 -> address("dnsServerIpv6Address", c, 16)
        0x0004 -> if (c.size == 1) leaf("policyControlRejectionCode", u8(c, 0).toString()) else other(id, c)
        0x0005 -> if (c.isEmpty()) flag("networkRequestedBearerControlSupport", c)
        else leaf("selectedBearerControlMode", when (u8(c, 0)) { 1 -> "MS only"; 2 -> "MS/NW"; else -> u8(c, 0).toString() })
        0x0007 -> address("dsmipv6HomeAgentAddress", c, 16)
        0x0008 -> if (c.size == 17) leaf("dsmipv6HomeNetworkPrefix", "${Pco.ipv6(c.copyOfRange(0, 16))}/${u8(c, 16)}") else address("dsmipv6HomeNetworkPrefix", c, 16)
        0x0009 -> address("dsmipv6Ipv4HomeAgentAddress", c, 4)
        0x000A -> flag("ipAddressAllocationViaNasSignalling", c)
        0x000B -> flag("ipv4AddressAllocationViaDhcpv4", c)
        0x000C -> address("pcscfIpv4Address", c, 4)
        0x000D -> address("dnsServerIpv4Address", c, 4)
        0x000E -> if (c.isEmpty()) flag("msisdnRequest", c) else leaf("msisdn", tbcd(c))
        0x000F -> flag("ifomSupport", c)
        0x0010 -> number("ipv4LinkMtu", c)
        0x0011 -> flag("localAddressInTftSupport", c)
        0x0012 -> flag("pcscfReselectionSupport", c)
        0x0013 -> flag("nbifomIndicator", c)
        0x0014 -> if (c.size == 1) leaf("nbifomMode", if (u8(c, 0) == 0) "UE-initiated" else "network-initiated") else other(id, c)
        0x0015 -> number("nonIpLinkMtu", c)
        0x0016 -> if (c.isEmpty()) flag("apnRateControlSupport", c) else leaf("apnRateControlParameters", AsnSchema.hex(c))
        0x0017 -> if (c.isEmpty()) flag("psDataOffSupport", c) else leaf("psDataOffUeStatus", if (u8(c, 0) and 1 == 1) "activated" else "deactivated")
        0x0018 -> flag("reliableDataServiceIndicator", c)
        0x0019 -> if (c.isEmpty()) flag("additionalApnRateControlForExceptionDataSupport", c) else leaf("additionalApnRateControlForExceptionDataParameters", AsnSchema.hex(c))
        0x001A -> if (c.size == 1) leaf("pduSessionIdentity", u8(c, 0).toString()) else other(id, c)
        0x001B -> if (c.size >= 4) leaf("sNssai", "${NasNr.slice(c.copyOfRange(0, c.size - 3))} · ${NasLte.plmn(c, c.size - 3)}") else other(id, c)
        // QoS rules and flows for a session moving between LTE and 5G, decoded as a 5G session's.
        0x001C -> NasNr.qosRules("qosRules", c)
        0x0023 -> if (c.isEmpty()) flag("qosRulesWithTwoOctetLengthSupport", c) else NasNr.qosRules("qosRules", c)
        0x001D -> NasNr.ambr("sessionAmbr", c)
        0x001E -> if (c.size == 2) leaf("pduSessionAddressLifetime", "${u16(c, 0)} s") else other(id, c)
        0x001F -> NasNr.flows("qosFlowDescriptions", c)
        0x0024 -> if (c.isEmpty()) flag("qosFlowDescriptionsWithTwoOctetLengthSupport", c) else NasNr.flows("qosFlowDescriptions", c)
        0x0020 -> number("ethernetFramePayloadMtu", c)
        0x0021 -> number("unstructuredLinkMtu", c)
        0x0022 -> if (c.size == 1) leaf("smCause", NasNr.smCause(u8(c, 0))) else other(id, c)
        0x0027 -> if (c.isEmpty()) flag("acsInformationRequest", c) else leaf("acsInformation", text(c))
        0x0030 -> if (c.isEmpty()) flag("atsssRequest", c) else leaf("atsssResponse", AsnSchema.hex(c))
        0x0031 -> if (c.isEmpty()) flag("dnsServerSecurityInformationIndicator", c) else leaf("dnsServerSecurityInformation", AsnSchema.hex(c))
        0x0032 -> if (c.isEmpty()) flag("ecsConfigurationInformationProvisioningSupport", c) else leaf("ecsAddress", AsnSchema.hex(c))
        IPCP -> ppp("ipcp", c, PPP_CODES, ::ipcp)
        LCP -> ppp("lcp", c, PPP_CODES) { _, d -> if (d.isEmpty()) emptyList() else listOf(leaf("options", AsnSchema.hex(d))) }
        PAP -> ppp("pap", c, PAP_CODES, ::pap)
        CHAP -> ppp("chap", c, CHAP_CODES, ::chap)
        in 0xFF00..0xFFFF -> if (c.isEmpty()) AsnNode("operatorSpecific 0x%04x".format(id), null, emptyList()) else leaf("operatorSpecific 0x%04x".format(id), AsnSchema.hex(c))
        else -> other(id, c)
    }

    /** An address from the network; empty when requested. */
    private fun address(name: String, c: ByteArray, size: Int): AsnNode = when {
        c.isEmpty() -> AsnNode("${name}Request", null, emptyList())
        c.size == size && size == 16 -> leaf(name, Pco.ipv6(c))
        c.size == size -> leaf(name, NasLte.ipv4(c, 0))
        else -> leaf(name, AsnSchema.hex(c))
    }

    /** A size in octets (MTU); empty when requested. */
    private fun number(name: String, c: ByteArray): AsnNode = when (c.size) {
        0 -> AsnNode("${name}Request", null, emptyList())
        2 -> leaf(name, u16(c, 0).toString())
        else -> leaf(name, AsnSchema.hex(c))
    }

    /** A container whose presence is the information. */
    private fun flag(name: String, c: ByteArray): AsnNode = if (c.isEmpty()) AsnNode(name, null, emptyList()) else leaf(name, AsnSchema.hex(c))

    private fun other(id: Int, c: ByteArray): AsnNode =
        if (c.isEmpty()) AsnNode("container 0x%04x".format(id), null, emptyList()) else leaf("container 0x%04x".format(id), AsnSchema.hex(c))

    // ── PPP (RFC 1661, 1332, 1877, 1334, 1994) ────────────────────────

    /** A PPP packet: its code (the field's value), then its content; where [body] returns null it stays as bytes. */
    private fun ppp(name: String, c: ByteArray, codes: List<String>, body: (Int, ByteArray) -> List<AsnNode>?): AsnNode {
        if (c.size < 4) return leaf(name, AsnSchema.hex(c))
        val code = u8(c, 0)
        val length = u16(c, 2)
        if (length < 4 || length > c.size) return leaf(name, AsnSchema.hex(c))
        val data = c.copyOfRange(4, length)
        val parts = ArrayList(body(code, data) ?: listOf(leaf("data", AsnSchema.hex(data))))
        if (length < c.size) parts += leaf("more", AsnSchema.hex(c.copyOfRange(length, c.size)))
        return AsnNode(name, codes.getOrNull(code)?.takeIf { it.isNotEmpty() } ?: "code $code", parts)
    }

    /**
     * IPCP options (RFC 1332, 1877): address, DNS and NBNS servers; zeros in a request, the network's in a Nak or Ack.
     */
    private fun ipcp(code: Int, d: ByteArray): List<AsnNode>? {
        if (code !in 1..4) return if (d.isEmpty()) emptyList() else null
        val out = ArrayList<AsnNode>()
        var at = 0
        while (at < d.size) {
            if (at + 2 > d.size) return null
            val type = u8(d, at)
            val length = u8(d, at + 1)
            if (length < 2 || at + length > d.size) return null
            val value = d.copyOfRange(at + 2, at + length)
            val option = IPCP_OPTIONS[type]
            out += if (option != null && value.size == 4) leaf(option, NasLte.ipv4(value, 0)) else leaf(option ?: "option 0x%02x".format(type), AsnSchema.hex(value))
            at += length
        }
        return out
    }

    /** CHAP (RFC 1994): challenge or response (value and name), or the network's message. */
    private fun chap(code: Int, d: ByteArray): List<AsnNode>? = when (code) {
        1, 2 -> {
            val size = if (d.isEmpty()) d.size else u8(d, 0)
            if (1 + size > d.size) null
            else listOfNotNull(leaf("value", AsnSchema.hex(d.copyOfRange(1, 1 + size))), d.copyOfRange(1 + size, d.size).takeIf { it.isNotEmpty() }?.let { leaf("name", text(it)) })
        }
        3, 4 -> if (d.isEmpty()) emptyList() else listOf(leaf("message", text(d)))
        else -> null
    }

    /** PAP (RFC 1334): the user name and password sent for the APN, or the network's message. */
    private fun pap(code: Int, d: ByteArray): List<AsnNode>? = when (code) {
        1 -> {
            val user = if (d.isEmpty()) d.size else u8(d, 0)
            val password = if (1 + user < d.size) u8(d, 1 + user) else -1
            if (password < 0 || 2 + user + password > d.size) null
            else listOf(leaf("peerId", text(d.copyOfRange(1, 1 + user)).ifEmpty { "none" }), leaf("password", text(d.copyOfRange(2 + user, 2 + user + password)).ifEmpty { "none" }))
        }
        2, 3 -> {
            val size = if (d.isEmpty()) d.size else u8(d, 0)
            if (1 + size > d.size) null else if (size == 0) emptyList() else listOf(leaf("message", text(d.copyOfRange(1, 1 + size))))
        }
        else -> null
    }

    private val PPP_CODES = listOf("", "Configure-Request", "Configure-Ack", "Configure-Nak", "Configure-Reject", "Terminate-Request", "Terminate-Ack", "Code-Reject")
    private val CHAP_CODES = listOf("", "Challenge", "Response", "Success", "Failure")
    private val PAP_CODES = listOf("", "Authenticate-Request", "Authenticate-Ack", "Authenticate-Nak")
    private val IPCP_OPTIONS = mapOf(0x03 to "ipAddress", 0x81 to "primaryDnsAddress", 0x82 to "primaryNbnsAddress", 0x83 to "secondaryDnsAddress", 0x84 to "secondaryNbnsAddress")

    private const val IPCP = 0x8021
    private const val LCP = 0xC021
    private const val PAP = 0xC023
    private const val CHAP = 0xC223

    // ── Values ────────────────────────────────────────────────────────

    /** Text if printable ASCII, else hex. */
    private fun text(b: ByteArray): String = if (b.isNotEmpty() && b.all { it in 0x20..0x7E }) String(b, Charsets.US_ASCII) else AsnSchema.hex(b)

    /** TBCD: two digits per octet, the first in the low nibble; F pads the last. */
    private fun tbcd(b: ByteArray): String = buildString {
        for (octet in b) {
            val low = octet.toInt() and 0x0F
            val high = (octet.toInt() shr 4) and 0x0F
            if (low < 10) append(low)
            if (high < 10) append(high)
        }
    }

    private fun u8(b: ByteArray, at: Int) = b[at].toInt() and 0xFF
    private fun u16(b: ByteArray, at: Int) = (u8(b, at) shl 8) or u8(b, at + 1)
    private fun leaf(name: String, value: String) = AsnNode(name, value, emptyList())
}
