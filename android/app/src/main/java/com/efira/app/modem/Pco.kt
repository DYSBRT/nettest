package com.efira.app.modem

import com.efira.app.modem.asn1.AsnNode

/**
 * Protocol configuration options (TS 24.008 10.5.6.3) sent with a default bearer or PDU session (the extended IEs of
 * TS 24.301 9.9.4.26 and 24.501 hold the same containers), read for P-CSCF addresses. The element's field tree is
 * asn1/ConfigurationOptions.
 */
internal object Pco {
    /** P-CSCF addresses in an IE's raw [contents], in order; IPv6 in short form (RFC 5952). */
    fun pcscf(contents: ByteArray?): List<String> {
        if (contents == null || contents.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        // After the configuration protocol octet: containers of identifier, length and contents.
        var at = 1
        while (at + 3 <= contents.size) {
            val id = ((contents[at].toInt() and 0xFF) shl 8) or (contents[at + 1].toInt() and 0xFF)
            val head = if (wide(id, uplink = false)) 4 else 3
            if (at + head > contents.size) break
            val length = if (head == 4) ((contents[at + 2].toInt() and 0xFF) shl 8) or (contents[at + 3].toInt() and 0xFF) else contents[at + 2].toInt() and 0xFF
            val end = at + head + length
            if (end > contents.size) break
            val value = contents.copyOfRange(at + head, end)
            when {
                id == PCSCF_IPV6 && length == 16 -> out += ipv6(value)
                id == PCSCF_IPV4 && length == 4 -> out += value.joinToString(".") { (it.toInt() and 0xFF).toString() }
            }
            at = end
        }
        return out.distinct()
    }

    /** Formats IPv6 in short form: no leading zeros, the longest run of two or more zero groups as "::". */
    fun ipv6(bytes: ByteArray): String {
        val groups = IntArray(8) { ((bytes[it * 2].toInt() and 0xFF) shl 8) or (bytes[it * 2 + 1].toInt() and 0xFF) }
        var best = -1
        var bestLength = 1
        var index = 0
        while (index < 8) {
            if (groups[index] != 0) {
                index++
                continue
            }
            var end = index
            while (end < 8 && groups[end] == 0) end++
            if (end - index > bestLength) {
                best = index
                bestLength = end - index
            }
            index = end
        }
        fun write(range: IntRange) = range.joinToString(":") { Integer.toHexString(groups[it]) }
        return if (best < 0) write(0..7) else write(0 until best) + "::" + write(best + bestLength until 8)
    }

    /**
     * P-CSCF addresses of a decoded ConfigurationOptions element: its pcscfIpv6Address and pcscfIpv4Address fields, or
     * the bytes if the decoder kept it raw.
     */
    fun pcscf(element: AsnNode?): List<String> = when {
        element == null -> emptyList()
        element.value != null -> pcscf(bytes(element.value))
        else -> element.children.filter { it.name == "pcscfIpv6Address" || it.name == "pcscfIpv4Address" }.mapNotNull { it.value }.distinct()
    }

    /**
     * Whether container [id] has a two-octet length (24.008 §10.5.6.3): network-to-UE QoS rules and flows, ATSSS, DNS
     * security and ECS; in both directions service-level-AA, EAP and UE policy.
     */
    fun wide(id: Int, uplink: Boolean): Boolean = id == 0x0041 || id == 0x0051 || id == 0x0056 || !uplink && id in 0x0030..0x0032 || !uplink && (id == 0x0023 || id == 0x0024)

    /** Parses the hex string the NAS tree writes for a raw element. */
    fun bytes(hex: String?): ByteArray? = hex?.takeIf { it.length % 2 == 0 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }
        ?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()

    private const val PCSCF_IPV6 = 0x0001
    private const val PCSCF_IPV4 = 0x000C
}
