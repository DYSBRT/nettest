package com.efira.app.modem.sec

/** A transmit band: its element (RF slot) in the TX0 table [tx0] and in TX1 [tx1] (null: one transmitter). */
class TxBand(val band: Int, val tx0: Int, val tx1: Int?)

/**
 * One radio's per-band transmit power limit: [tx0] has one element per RF slot of the band table (u16, 0.01 dB; 0 for
 * slots that don't transmit, such as downlink-only bands), [tx1] one per band of the second transmitter, in the order
 * of [dualTx] (band numbers). Slot bands come from [slotBands] (see ShannonTxPower.slotBands); [offered] says which
 * band numbers belong to this radio (a slot may stand for a range that is only the other radio's band).
 */
class TxPowerTables(val tx0: String, val tx1: String, val slotBands: String, val dualTx: String, private val offered: (Int) -> Boolean) {
    val names: List<String> get() = listOf(tx0, tx1, slotBands, dualTx)

    /** Bands that can be raised, ascending; null when the NV items are missing or don't parse as expected. */
    fun bands(values: Map<String, NvValue?>): List<TxBand>? {
        val first = values[tx0]?.elements ?: return null
        val second = values[tx1]?.elements ?: return null
        val supers = values[slotBands]?.elements?.map { ShannonNv.numberOf(it).toInt() } ?: return null
        val dual = values[dualTx]?.elements?.map { ShannonNv.numberOf(it).toInt() } ?: return null
        if (first.size != supers.size || first.any { it.size != 2 } || second.any { it.size != 2 }) return null
        val slots = ShannonTxPower.slotBands(supers) ?: return null
        val paired = dual.withIndex().filter { (index, band) -> band != 0 && index < second.size }
        if (paired.any { (_, band) -> band !in slots }) return null
        return slots.withIndex()
            .filter { (slot, band) -> band != 0 && band < ShannonTxPower.SATELLITE && offered(band) && ShannonNv.numberOf(first[slot]) != 0L }
            .map { (slot, band) ->
                val index = paired.firstOrNull { it.value == band }?.index?.takeIf { ShannonNv.numberOf(second[it]) != 0L }
                TxBand(band, slot, index)
            }
            .sortedBy { it.band }
    }

    /** True if each of [band]'s elements holds the mod's value. */
    fun raised(values: Map<String, NvValue?>, band: TxBand): Boolean {
        val first = values[tx0]?.elements?.getOrNull(band.tx0) ?: return false
        val second = band.tx1?.let { values[tx1]?.elements?.getOrNull(it) ?: return false }
        return first.contentEquals(ShannonTxPower.RAISED) && (second == null || second.contentEquals(ShannonTxPower.RAISED))
    }

    /** The NV writes that raise [band]. */
    fun raise(band: TxBand): List<NvWrite> = elements(band).map { (name, index) -> NvWrite(name, index, ShannonTxPower.RAISED) }

    /**
     * The NV writes that put [band] back to its values from before the app's first write ([original]). Elements without
     * a saved value (journal lost, or written by another tool) are left as they are.
     */
    fun restore(band: TxBand, original: (String, Int) -> ByteArray?): List<NvWrite> =
        elements(band).mapNotNull { (name, index) -> original(name, index)?.let { NvWrite(name, index, it) } }

    private fun elements(band: TxBand): List<Pair<String, Int>> = listOfNotNull(tx0 to band.tx0, band.tx1?.let { tx1 to it })
}

/**
 * Per-band transmit power limit of a Shannon modem: the `CONDUCTION OFFSET TX0/TX1` tables of LTE and NR sub-6, a
 * band's elements set to 6000 ("70,17").
 *
 * On an Exynos 5400 (g5400c, Telekom.de) LTE B3 under load never passes 23 dBm with the stock 1000; with 6000 it
 * reaches 24 dBm, B3's SAR limit (once 26), only after a modem restart. SAR limits (`…SAR.<band>.TXn_MTPL`, 0.1 dBm per
 * SAR state the phone sets) stay above that and are not touched. NR n78 stays at 23 either way: its SAR limit is 23.3.
 *
 * Slots are not band numbers and differ by modem (slot 17 is B28 on an Exynos 5300, B26 on an Exynos 5400). A slot's
 * band comes from the radio's `SUPER_RF_BAND` table (the band whose calibration the slot uses: its own or one that
 * contains it, e.g. B2 → 25, B17 → 12, B38 → 41, B42/B48 and n78 → 77, n76 → 75) and the table's ascending order.
 * Satellite slots (250 and up, anywhere in the table) are skipped. The second transmitter's list names its bands
 * directly; each must match a slot, or the table isn't read as the modem means it and nothing is offered.
 */
object ShannonTxPower {
    /** The mod's value: 60 dB, past anything the power amplifier gives. */
    val RAISED: ByteArray = ShannonNv.bytesOf(6000, 2)

    /** Satellite bands (B/n255, 256, …) start here: outside the ascending order, never offered. */
    const val SATELLITE = 250

    private val NR_FR1 = setOf(
        1, 2, 3, 5, 7, 8, 12, 13, 14, 18, 20, 24, 25, 26, 28, 29, 30, 34, 38, 39, 40, 41, 46, 47, 48, 50, 51, 53, 54, 65, 66, 67, 70,
        71, 74, 75, 76, 77, 78, 79, 80, 81, 82, 83, 84, 85, 86, 89, 90, 91, 92, 93, 94, 95, 96, 97, 98, 99, 100, 101, 102, 104, 105, 106, 109,
    )

    val LTE = TxPowerTables(
        "!LTERF.TX.CONDUCTION OFFSET TX0", "!LTERF.TX.CONDUCTION OFFSET TX1", "CAL.LTE.SUPER_RF_BAND", "CAL.LTE.USED_DUALTX_RF_BAND",
    ) { it in 1..88 }

    val NR = TxPowerTables(
        "!NR_SUB6RF.TX.CONDUCTION OFFSET TX0", "!NR_SUB6RF.TX.CONDUCTION OFFSET TX1", "CAL.NR_SUB6.SUPER_RF_BAND", "CAL.NR_SUB6.USED_DUALTX_RF_BAND",
    ) { it in NR_FR1 }

    /** All NV items read. */
    val names: List<String> get() = LTE.names + NR.names

    /** Bands within another (by UL and DL, or adjacent in one calibration): a slot may calibrate them as that band. */
    private val INSIDE = mapOf(
        25 to listOf(2), 66 to listOf(4, 10), 26 to listOf(5, 18, 19), 12 to listOf(17), 85 to listOf(12, 17), 41 to listOf(38),
        77 to listOf(42, 43, 48, 78), 75 to listOf(32, 76), 74 to listOf(11, 21), 3 to listOf(9), 39 to listOf(33), 65 to listOf(1),
    )

    /**
     * The band of each slot: [supers] in order, each slot a higher band than the one before, either its super band or
     * one inside it, the lowest that still lets the rest fit. 0 (unused) stays 0; [SATELLITE] and up stay as they are,
     * outside the order. Null when no assignment fits.
     */
    internal fun slotBands(supers: List<Int>): List<Int>? {
        val out = IntArray(supers.size)
        fun place(slot: Int, previous: Int): Boolean {
            if (slot == supers.size) return true
            val calibrated = supers[slot]
            if (calibrated == 0 || calibrated >= SATELLITE) {
                out[slot] = calibrated
                return place(slot + 1, previous)
            }
            for (band in (INSIDE[calibrated].orEmpty() + calibrated).sorted()) {
                if (band <= previous) continue
                out[slot] = band
                if (place(slot + 1, band)) return true
            }
            return false
        }
        return if (place(0, 0)) out.toList() else null
    }
}
