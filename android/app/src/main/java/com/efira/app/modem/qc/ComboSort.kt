package com.efira.app.modem.qc

/**
 * Sort keys for the CA combination list. DOWN sorts by DL carriers, then layer bandwidth in MHz; LAYERS by DL streams,
 * then peak rate; UP by UL peak rate, then UL carriers. Ties keep the modem's list order.
 */
enum class ComboSort {
    NUMBER, DOWN, LAYERS, PEAK, UP;

    /** Whether the first sort is descending (all but [NUMBER]). */
    val firstDescending: Boolean get() = this != NUMBER

    fun sort(rows: List<IndexedValue<CaCombo>>, descending: Boolean): List<IndexedValue<CaCombo>> {
        val keyed = rows.map { Keyed(it, keys(it)) }
        val byKeys = Comparator<Keyed> { a, b ->
            for (i in a.keys.indices) {
                val c = a.keys[i].compareTo(b.keys[i])
                if (c != 0) return@Comparator c
            }
            0
        }
        val ordered = if (descending) byKeys.reversed() else byKeys
        return keyed.sortedWith(ordered.thenBy { it.row.index }).map { it.row }
    }

    private class Keyed(val row: IndexedValue<CaCombo>, val keys: DoubleArray)

    private fun keys(row: IndexedValue<CaCombo>): DoubleArray {
        val combo = row.value
        return when (this) {
            NUMBER -> doubleArrayOf(row.index.toDouble())
            DOWN -> doubleArrayOf(combo.downBands.sumOf { it.dlLayers.size }.toDouble(), ComboRate.dlCapacity(combo).toDouble())
            LAYERS -> doubleArrayOf(combo.dlStreams.toDouble(), ComboRate.dlMbps(combo))
            PEAK -> doubleArrayOf(ComboRate.dlMbps(combo))
            UP -> doubleArrayOf(ComboRate.ulMbps(combo), combo.ulCarriers.toDouble())
        }
    }
}
