package com.efira.app.modem.asn1

import java.io.ByteArrayOutputStream

/**
 * Writes UE capability containers as one UE Capability Information (UL-DCCH-Message, unaligned PER, X.691): the
 * containers a network asked for in separate enquiries, as one message for decoders that read capabilities from one.
 * The containers' bytes are kept as sent; only the envelope is written, with transaction id 0 and no extensions.
 *
 * - LTE (TS 36.331): message c1 (1 bit), ueCapabilityInformation, the 8th of 16 (4 bits), rrc-TransactionIdentifier (2),
 *   criticalExtensions c1 (1), ueCapabilityInformation-r8 of 8 (3), nonCriticalExtension absent (1), list size 0…8 (4);
 *   per container RAT-Type (extension bit, 3 bits of 8 values) and an octet string.
 * - NR (TS 38.331): message c1 (1), ueCapabilityInformation, the 10th of 16 (4), rrc-TransactionIdentifier (2),
 *   criticalExtensions ueCapabilityInformation (1), the list present and the other two fields absent (3), size 0…8 (4);
 *   per container RAT-Type (extension bit, 2 bits of 4 values) and an octet string.
 */
object CapabilityMessage {
    /** The containers in an LTE message; null if there are more than 8 or a RAT LTE has no value for. */
    fun lte(containers: List<Pair<String, ByteArray>>): ByteArray? {
        if (containers.size > 8) return null
        val out = Bits()
        out.put(0, 1)
        out.put(7, 4)
        out.put(0, 2)
        out.put(0, 1)
        out.put(0, 3)
        out.put(0, 1)
        out.put(containers.size, 4)
        for ((rat, bytes) in containers) {
            out.put(0, 1)
            out.put(LTE_RATS.indexOf(rat).takeIf { it >= 0 } ?: return null, 3)
            out.octets(bytes)
        }
        return out.done()
    }

    /** The containers in an NR message; null if there are more than 8 or a RAT NR has no root value for. */
    fun nr(containers: List<Pair<String, ByteArray>>): ByteArray? {
        if (containers.size > 8) return null
        val out = Bits()
        out.put(0, 1)
        out.put(9, 4)
        out.put(0, 2)
        out.put(0, 1)
        out.put(0b100, 3)
        out.put(containers.size, 4)
        for ((rat, bytes) in containers) {
            out.put(0, 1)
            out.put(NR_RATS.indexOf(rat).takeIf { it >= 0 } ?: return null, 2)
            out.octets(bytes)
        }
        return out.done()
    }

    /** RAT-Type's root values in order (TS 36.331). */
    private val LTE_RATS = listOf("eutra", "utra", "geran-cs", "geran-ps", "cdma2000-1XRTT", "nr", "eutra-nr", "spare1")

    /** RAT-Type's root values in order (TS 38.331). */
    private val NR_RATS = listOf("nr", "eutra-nr", "eutra", "utra-fdd-v1610")

    /** Bits written most significant first; the last octet is padded with zeros. */
    private class Bits {
        private val bytes = ByteArrayOutputStream()
        private var current = 0
        private var used = 0

        fun put(value: Int, width: Int) {
            for (bit in width - 1 downTo 0) {
                current = current shl 1 or (value shr bit and 1)
                if (++used == 8) {
                    bytes.write(current)
                    current = 0
                    used = 0
                }
            }
        }

        /**
         * An unconstrained octet string: one length octet below 128, two below 16384; longer ones in fragments of
         * 16K to 64K octets after an octet naming the multiple, then the rest with a length of its own, 0 included
         * (X.691 §11.9.3.8).
         */
        fun octets(value: ByteArray) {
            var at = 0
            while (true) {
                val left = value.size - at
                if (left >= FRAGMENT) {
                    val sixteens = minOf(4, left / FRAGMENT)
                    put(0b11, 2)
                    put(sixteens, 6)
                    for (index in at until at + sixteens * FRAGMENT) put(value[index].toInt() and 0xFF, 8)
                    at += sixteens * FRAGMENT
                    continue
                }
                if (left < 128) put(left, 8) else {
                    put(0b10, 2)
                    put(left, 14)
                }
                for (index in at until value.size) put(value[index].toInt() and 0xFF, 8)
                return
            }
        }

        fun done(): ByteArray {
            if (used > 0) {
                bytes.write(current shl (8 - used))
                current = 0
                used = 0
            }
            return bytes.toByteArray()
        }
    }

    private const val FRAGMENT = 16_384
}
