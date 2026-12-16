package com.efira.app.modem

/**
 * A dedicated NR bandwidth part as configured by RRC: its id, the downlink locationAndBandwidth and subcarrier spacing
 * (kHz), and the same for the uplink BWP with this id. The location is the RIV RRC sends (start RB and width over 275
 * RBs, TS 38.214 5.1.2.2.2 per TS 38.331): 14025 is 52 RBs from the carrier's first.
 */
data class NrBwp(val id: Int, val location: Int?, val scsKhz: Int?, val upLocation: Int?, val upScsKhz: Int?) {
    /** Downlink width in RBs; null while the location is unknown. */
    val blocks: Int? get() = location?.let(::bwpBlocks)

    /** Uplink width in RBs; null without an uplink BWP of this id. */
    val upBlocks: Int? get() = upLocation?.let(::bwpBlocks)
}

/** RBs a locationAndBandwidth spans (TS 38.214 5.1.2.2.2, N = 275); null outside 0..37949. */
fun bwpBlocks(location: Int): Int? {
    if (location !in 0..37949) return null
    val high = location / 275
    val low = location % 275
    // RIV = 275 (L − 1) + start while L − 1 ≤ 137, else 275 (275 − L + 1) + (274 − start).
    return if (high + low < 275) high + 1 else 276 - high
}
