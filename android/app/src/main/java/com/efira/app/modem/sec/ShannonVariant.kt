package com.efira.app.modem.sec

import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.qc.ComboBand

/**
 * This phone's own combinations in an Exynos 5300's series files ([UeCapConfig.perSeries]). Every combination there
 * names the hardware variants it is for, a bit each ([UeCapConfig.NrFile.variant]), and the modem keeps its own. The bit
 * comes from the model code ([BIT]) and counts only when the phone's last UE Capability Information agrees ([confirms]).
 */
object ShannonVariant {
    /**
     * Hardware bit by model code (ro.boot.hardware.sku), for the models one bit fits: the bands its combinations use in
     * the carrier files are within the model's own bands and use nearly all of them. Models that two bits fit alike are
     * left out.
     */
    val BIT: Map<String, Int> = mapOf(
        "GE2AE" to 0, "GFE4J" to 0, // Pixel 7 Pro, mmWave
        "GO3Z5" to 1, // Pixel 7, Japan
        "G0DZQ" to 2, // Pixel 7a, mmWave
        "GWKK3" to 3, // Pixel 7a
        "GHL1X" to 4, "G82U8" to 4, // Pixel 7a
        "G9FPL" to 5, "GOB96" to 5, // Pixel Fold
        "G1MNW" to 8, // Pixel 8 Pro, mmWave
        "GE9DP" to 10, // Pixel 8 Pro, Japan
        "G8HHN" to 11, // Pixel 8a, mmWave
        "GKV4X" to 12, // Pixel 8a, North America
        "G6GPR" to 13, // Pixel 8a
        "G576D" to 14, // Pixel 8a, Japan
    )

    /** Fewer distinct sent combinations than this say too little about the variant. */
    private const val MIN_SENT = 5

    /**
     * Whether [endc] and [nrca], a UE Capability Information's lists, are what the modem made of [log] with hardware
     * bit [bit]: within the bands the network asked about ([lteBands], [nrBands]; empty = any), every sent combination
     * is in the log with that bit, and every one with that bit that isn't a fallback of another was sent (the modem
     * leaves only fallbacks out). A list the message doesn't carry isn't compared.
     */
    fun confirms(log: UeCapConfig.NrFile, bit: Int, endc: List<CaCombo>, nrca: List<CaCombo>, lteBands: Collection<Int>, nrBands: Collection<Int>): Boolean {
        fun asked(combo: CaCombo) = combo.bands.all { band ->
            val asked = if (band.nr) nrBands else lteBands
            asked.isEmpty() || band.band in asked
        }
        fun fits(mine: List<CaCombo>, sent: List<CaCombo>): Boolean {
            val inLog = mine.filter(::asked)
            val sentKeys = sent.mapTo(HashSet(), ::key)
            return inLog.mapTo(HashSet(), ::key).containsAll(sentKeys) && maximal(inLog).all { key(it) in sentKeys }
        }
        val (logEndc, logNrca) = log.variant(bit)
        val sent = (endc + nrca).mapTo(HashSet(), ::key)
        if (sent.size < MIN_SENT) return false
        return (endc.isEmpty() || fits(logEndc, endc)) && (nrca.isEmpty() || fits(logNrca, nrca))
    }

    /** A combination by its bands and classes; layers and bandwidths are left out, as the two sources give them differently. */
    internal fun key(combo: CaCombo): String = combo.bands.map { "${if (it.nr) "n" else "B"}${it.band}${it.dlClass}${it.ulClass ?: '-'}" }.sorted().joinToString(" ")

    /** The combinations no other in [combos] holds as a fallback. */
    internal fun maximal(combos: List<CaCombo>): List<CaCombo> {
        val distinct = combos.distinctBy(::key)
        return distinct.filter { combo -> distinct.none { other -> other !== combo && within(combo, other) && !within(other, combo) } }
    }

    /** Whether [small] is [big] or a fallback of it: each band of [small] in its own band of [big], with no higher class. */
    internal fun within(small: CaCombo, big: CaCombo): Boolean {
        val left = big.bands.toMutableList()
        for (band in small.bands) {
            val hit = left.firstOrNull { it.nr == band.nr && it.band == band.band && it.dlClass >= band.dlClass && ulRank(it) >= ulRank(band) } ?: return false
            left.remove(hit)
        }
        return true
    }

    private fun ulRank(band: ComboBand): Int = band.ulClass?.let { it - 'A' + 1 } ?: 0
}
