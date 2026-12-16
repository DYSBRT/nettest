package com.efira.app.modem

import com.efira.app.modem.qc.lteDownlinkMhz

/**
 * North American band names: the regulators' spectrum names (FCC, ISED) instead of 3GPP numbers ("AWS-3", "PCS",
 * "Lower 700 A", "C-band"). Chosen by where the carrier lies, not by band alone: band 66 spans the AWS-1, AWS-3 and
 * AWS-4 downlink, and a cell moved from band 4 is still on AWS-1. Only for networks of the region (by MCC) and bands
 * named there; null otherwise.
 */
object BandNames {
    /**
     * Name of a [band] carrier on downlink channel [arfcn] (EARFCN; for NR the SSB's NR-ARFCN) on a network of [mcc].
     * An LTE carrier [widthKhz] wide spanning two pieces of one stem gets both ("AWS-1+3", "Lower 700 B+C"); without a
     * width, its centre decides. For NR the SSB's piece decides: the SSB need not sit mid-carrier.
     */
    fun of(rat: Rat, band: Int, arfcn: Int, widthKhz: Int?, mcc: Int): String? {
        val country = Country.of(mcc) ?: return null
        val centre = when (rat) {
            Rat.LTE -> lteDownlinkMhz(arfcn) ?: return null
            Rat.NR -> nrArfcnMhz(arfcn)
            else -> return null
        }
        val half = if (rat == Rat.LTE) (widthKhz ?: 0) / 2000.0 else 0.0
        val low = centre - half
        val high = centre + half
        val touched = PIECES.filter { piece ->
            band in piece.bands && country in piece.where && (piece.rat == null || piece.rat == rat) &&
                (centre >= piece.from && centre < piece.to || minOf(high, piece.to) - maxOf(low, piece.from) > EDGE_MHZ)
        }
        if (touched.size <= 1) return touched.firstOrNull()?.name
        if (touched.all { it.stem == touched[0].stem }) return touched[0].stem + touched.joinToString("+") { it.part }
        return touched.firstOrNull { centre >= it.from && centre < it.to }?.name
    }

    /** Where these names apply: the US (with Puerto Rico, on US bands), Canada, Mexico. */
    private enum class Country {
        US, CANADA, MEXICO;

        companion object {
            fun of(mcc: Int): Country? = when (mcc) {
                in 310..316, 330 -> US
                302 -> CANADA
                334 -> MEXICO
                else -> null
            }
        }
    }

    /**
     * A named downlink range, [from] to [to] MHz, in [bands] (LTE and NR share numbers here). A carrier over two pieces
     * of one [stem] gets both parts. [rat] limits it to one technology (LAA is LTE; NR on band 46 is NR-U).
     */
    private class Piece(
        val bands: Set<Int>, val from: Double, val to: Double, val stem: String, val part: String = "",
        val where: Set<Country> = ALL, val rat: Rat? = null,
    ) {
        val name: String get() = stem + part
    }

    /** Overlap below this is just the carrier's edge, not the piece (100 kHz raster, guard bands). */
    private const val EDGE_MHZ = 1.0

    private val ALL = Country.entries.toSet()
    private val US = setOf(Country.US)
    private val CANADA = setOf(Country.CANADA)
    private val NOT_US = setOf(Country.CANADA, Country.MEXICO)
    private val LOWER_700 = setOf(12, 17, 85)
    private val AWS = setOf(4, 10, 66)
    private val MID = setOf(77, 78)
    private val MMWAVE = setOf(257, 258, 260, 261, 262)

    /** Low to high, the order parts join in ("AWS-1+3"). FCC band plans; ISED's 3500 and 3800 MHz bands. */
    private val PIECES = listOf(
        // Lower 700: blocks A, B, C paired (downlink 728–746), D and E unpaired (716–728, band 29's downlink only).
        Piece(setOf(29), 716.0, 722.0, "Lower 700 ", "D"),
        Piece(setOf(29), 722.0, 728.0, "Lower 700 ", "E"),
        Piece(LOWER_700, 728.0, 734.0, "Lower 700 ", "A"),
        Piece(LOWER_700, 734.0, 740.0, "Lower 700 ", "B"),
        Piece(LOWER_700, 740.0, 746.0, "Lower 700 ", "C"),
        // Upper 700: C block (band 13); D block plus public-safety broadband (band 14), FirstNet in the US.
        Piece(setOf(13), 746.0, 757.0, "Upper 700 ", "C"),
        Piece(setOf(14), 758.0, 768.0, "FirstNet", where = US),
        Piece(setOf(14), 758.0, 768.0, "700 PS", where = NOT_US),
        // 800 MHz SMR (ESMR) below the cellular band: band 26's lower downlink, band 27.
        Piece(setOf(26, 27), 852.0, 869.0, "800 SMR"),
        Piece(setOf(2, 25), 1930.0, 1995.0, "PCS"),
        // Band 70's downlink: the PCS H block, then AWS-4's lower half.
        Piece(setOf(70), 1995.0, 2000.0, "PCS H"),
        Piece(setOf(70), 2000.0, 2020.0, "AWS-", "4"),
        Piece(AWS, 2110.0, 2155.0, "AWS-", "1"),
        Piece(AWS, 2155.0, 2180.0, "AWS-", "3"),
        Piece(AWS, 2180.0, 2200.0, "AWS-", "4"),
        Piece(setOf(30), 2350.0, 2360.0, "WCS"),
        Piece(MID, 3450.0, 3550.0, "3.45 GHz", where = US),
        Piece(MID + 48, 3550.0, 3700.0, "CBRS", where = US),
        Piece(MID, 3700.0, 3980.0, "C-band", where = US),
        Piece(MID, 3450.0, 3650.0, "3500", where = CANADA),
        Piece(MID, 3650.0, 3900.0, "3800", where = CANADA),
        Piece(setOf(46), 5150.0, 5925.0, "LAA", rat = Rat.LTE),
        Piece(MMWAVE, 24250.0, 25250.0, "24 GHz", where = US),
        Piece(MMWAVE, 27500.0, 28350.0, "28 GHz", where = US),
        Piece(MMWAVE, 37000.0, 38600.0, "37 GHz", where = US),
        Piece(MMWAVE, 38600.0, 40000.0, "39 GHz", where = US),
        Piece(MMWAVE, 47200.0, 48200.0, "47 GHz", where = US),
    )
}
