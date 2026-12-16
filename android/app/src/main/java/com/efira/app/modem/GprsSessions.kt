package com.efira.app.modem

/** QoS of a PDP context (TS 24.008 §10.5.6.5) as raw IE values; null where absent. */
class PdpQos(
    val delayClass: Int,
    val reliabilityClass: Int,
    /** Peak throughput class: 1000 × 2^(n − 1) octets a second. */
    val peakThroughput: Int,
    val precedenceClass: Int,
    /** Mean throughput class; 31 = best effort. */
    val meanThroughput: Int,
    /** 1 conversational, 2 streaming, 3 interactive, 4 background; 0 subscribed. */
    val trafficClass: Int? = null,
    /** 1 with delivery order, 2 without; 0 subscribed. */
    val deliveryOrder: Int? = null,
    /** Transfer delay in ms. */
    val transferDelayMs: Int? = null,
    /** Maximum and guaranteed bit rates per direction, kbps (3G); null when absent, 0 for 0 kbps. */
    val maxUpKbps: Int? = null,
    val maxDownKbps: Int? = null,
    val guaranteedUpKbps: Int? = null,
    val guaranteedDownKbps: Int? = null,
)

/** One PDP context (2G/3G) built from its SM messages: the request names the APN, the accept the rest. */
class PdpContext(
    /** SM transaction identifier (TI value), pairing the network's replies with the request. */
    val transaction: Int,
    val nsapi: Int?,
    val apn: String?,
    val llcSapi: Int?,
    val radioPriority: Int?,
    val address: String?,
    val qos: PdpQos?,
    /** True once the network accepted it. */
    val active: Boolean,
)

/** GPRS session management (TS 24.008 §9.5), parsed into PDP contexts. */
object GprsSm {
    const val PD = 0x0A
    private const val ACTIVATE_REQUEST = 0x41
    private const val ACTIVATE_ACCEPT = 0x42
    private const val ACTIVATE_REJECT = 0x43
    private const val MODIFY_REQUEST_FROM_NETWORK = 0x48
    private const val MODIFY_ACCEPT_FROM_NETWORK = 0x4B
    private const val DEACTIVATE_REQUEST = 0x46
    private const val DEACTIVATE_ACCEPT = 0x47

    /** Updates [contexts] (by transaction) from SM message [m]; true when they changed. */
    fun on(contexts: MutableMap<Int, PdpContext>, m: ByteArray): Boolean {
        if (m.size < 2 || m[0].toInt() and 0x0F != PD) return false
        // The TI flag (top bit) says which side started the transaction; the value pairs both sides' messages.
        val ti = (m[0].toInt() shr 4) and 0x07
        fun u(i: Int) = m[i].toInt() and 0xFF
        return runCatching {
            when (u(1)) {
                ACTIVATE_REQUEST -> {
                    val nsapi = u(2) and 0x0F
                    val llc = u(3) and 0x0F
                    var at = 4
                    val qos = qos(m, at + 1, u(at))
                    at += 1 + u(at)
                    val requested = address(m, at + 1, u(at))
                    at += 1 + u(at)
                    val apn = options(m, at)[0x28]?.let(::apn)
                    contexts[ti] = PdpContext(ti, nsapi, apn, llc, null, requested, qos, active = false)
                    true
                }
                ACTIVATE_ACCEPT -> {
                    val llc = u(2) and 0x0F
                    var at = 3
                    val qos = qos(m, at + 1, u(at))
                    at += 1 + u(at)
                    val priority = u(at) and 0x07
                    val address = options(m, at + 1)[0x2B]?.let { address(it, 0, it.size) }
                    val asked = contexts[ti]
                    contexts[ti] = PdpContext(ti, asked?.nsapi, asked?.apn, llc, priority, address ?: asked?.address, qos ?: asked?.qos, active = true)
                    true
                }
                MODIFY_REQUEST_FROM_NETWORK, MODIFY_ACCEPT_FROM_NETWORK -> {
                    val old = contexts[ti] ?: return false
                    if (u(1) == MODIFY_ACCEPT_FROM_NETWORK) {
                        val options = options(m, 2)
                        val qos = options[0x30]?.let { qos(it, 0, it.size) }
                        val llc = options[0x32]?.let { it[0].toInt() and 0x0F }
                        contexts[ti] = PdpContext(ti, old.nsapi, old.apn, llc ?: old.llcSapi, old.radioPriority, old.address, qos ?: old.qos, old.active)
                    } else {
                        // Radio priority, LLC SAPI, then the new QoS.
                        val priority = u(2) and 0x07
                        val llc = u(3) and 0x0F
                        val qos = qos(m, 5, u(4))
                        contexts[ti] = PdpContext(ti, old.nsapi, old.apn, llc, priority, old.address, qos ?: old.qos, old.active)
                    }
                    true
                }
                ACTIVATE_REJECT, DEACTIVATE_REQUEST, DEACTIVATE_ACCEPT -> contexts.remove(ti) != null
                else -> false
            }
        }.getOrDefault(false)
    }

    /** Optional IEs from [from] by IEI. Type 1 (half octet) and type 2 are skipped; TLV-E (0x7B) is stepped over. */
    private fun options(m: ByteArray, from: Int): Map<Int, ByteArray> {
        val found = HashMap<Int, ByteArray>()
        var at = from
        while (at < m.size) {
            val iei = m[at].toInt() and 0xFF
            if (iei and 0x80 != 0) { at++; continue }
            if (iei == 0x7B) {
                if (at + 3 > m.size) break
                at += 3 + (((m[at + 1].toInt() and 0xFF) shl 8) or (m[at + 2].toInt() and 0xFF))
                continue
            }
            if (at + 2 > m.size) break
            val length = m[at + 1].toInt() and 0xFF
            if (at + 2 + length > m.size) break
            found.putIfAbsent(iei, m.copyOfRange(at + 2, at + 2 + length))
            at += 2 + length
        }
        return found
    }

    /** An APN's length-prefixed labels joined with dots. */
    private fun apn(v: ByteArray): String? {
        val labels = ArrayList<String>()
        var at = 0
        while (at < v.size) {
            val length = v[at].toInt() and 0xFF
            if (length == 0 || at + 1 + length > v.size) return null
            labels += String(v, at + 1, length, Charsets.US_ASCII)
            at += 1 + length
        }
        return labels.joinToString(".").ifEmpty { null }
    }

    /** A PDP address IE's contents ([length] octets from [at]): IPv4, IPv6 or both; null when empty. */
    private fun address(m: ByteArray, at: Int, length: Int): String? {
        if (length < 2 || at + length > m.size || m[at].toInt() and 0x0F != 1) return null
        val body = m.copyOfRange(at + 2, at + length)
        fun v4(b: ByteArray) = b.joinToString(".") { (it.toInt() and 0xFF).toString() }
        return when (m[at + 1].toInt() and 0xFF) {
            0x21 -> if (body.size == 4) v4(body) else null
            0x57 -> if (body.size == 16) v6(body) else null
            0x8D -> listOfNotNull(
                body.takeIf { it.size >= 4 }?.copyOfRange(0, 4)?.let(::v4),
                body.takeIf { it.size >= 20 }?.copyOfRange(4, 20)?.let(::v6),
            ).joinToString(" ").ifEmpty { null }
            else -> null
        }?.takeUnless { it == "0.0.0.0" || it == "::" }
    }

    /** IPv6 text form, with the longest run of zero groups as "::". */
    private fun v6(b: ByteArray): String {
        val groups = (0 until 8).map { ((b[2 * it].toInt() and 0xFF) shl 8) or (b[2 * it + 1].toInt() and 0xFF) }
        var best = -1
        var bestLength = 1
        var i = 0
        while (i < 8) {
            if (groups[i] != 0) { i++; continue }
            var j = i
            while (j < 8 && groups[j] == 0) j++
            if (j - i > bestLength) { best = i; bestLength = j - i }
            i = j
        }
        val text = groups.map { it.toString(16) }
        return if (best < 0) text.joinToString(":")
        else text.subList(0, best).joinToString(":") + "::" + text.subList(best + bestLength, 8).joinToString(":")
    }

    /** The QoS IE's contents ([length] octets from [at]); octets 6 onward (R99) only when present. */
    private fun qos(m: ByteArray, at: Int, length: Int): PdpQos? {
        if (length < 3 || at + length > m.size) return null
        fun u(i: Int) = m[at + i].toInt() and 0xFF
        // All zeros: the phone requests its subscribed QoS.
        if ((0 until length).all { u(it) == 0 }) return null
        return PdpQos(
            delayClass = (u(0) shr 3) and 7,
            reliabilityClass = u(0) and 7,
            peakThroughput = u(1) shr 4,
            precedenceClass = u(1) and 7,
            meanThroughput = u(2) and 0x1F,
            trafficClass = if (length > 3) u(3) shr 5 else null,
            deliveryOrder = if (length > 3) (u(3) shr 3) and 3 else null,
            transferDelayMs = if (length > 8) transferDelay(u(8) shr 2) else null,
            // Octets 8, 9 and 12, 13 of the IE; past 8640 kbps a value of 0xFE goes on in octets 15–18 (DL, then UL).
            maxUpKbps = if (length > 5) bitrate(u(5), if (length > 14) u(14) else 0) else null,
            maxDownKbps = if (length > 6) bitrate(u(6), if (length > 12) u(12) else 0) else null,
            guaranteedUpKbps = if (length > 9) bitrate(u(9), if (length > 15) u(15) else 0) else null,
            guaranteedDownKbps = if (length > 10) bitrate(u(10), if (length > 13) u(13) else 0) else null,
        )
    }

    /**
     * A QoS bit rate in kbps (TS 24.008 Table 10.5.156): 1–63 by 1, 64–568 by 8, 576–8640 by 64, 0xFF = 0 kbps. 0xFE
     * with an extended octet goes past 8640: 8700–16000 by 100, then to 128 Mbps by 1 Mbps, to 256 Mbps by 2. 0 means
     * subscribed (in the phone's request) and gives null.
     */
    private fun bitrate(code: Int, extended: Int): Int? = when {
        code == 0 -> null
        code == 0xFF -> 0
        code == 0xFE && extended in 0x01..0x4A -> 8600 + extended * 100
        code == 0xFE && extended in 0x4B..0xBA -> 16_000 + (extended - 0x4A) * 1000
        code == 0xFE && extended in 0xBB..0xFA -> 128_000 + (extended - 0xBA) * 2000
        code < 0x40 -> code
        code < 0x80 -> 64 + (code - 0x40) * 8
        else -> 576 + (code - 0x80) * 64
    }

    private fun transferDelay(code: Int): Int? = when (code) {
        in 1..15 -> code * 10
        in 16..31 -> 200 + (code - 16) * 50
        in 32..62 -> 1000 + (code - 32) * 100
        else -> null
    }
}
