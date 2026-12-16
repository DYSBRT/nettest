package com.efira.app.modem

import com.efira.app.core.CellFiles
import com.efira.app.core.CellTech
import com.efira.app.core.FileCell
import com.efira.app.core.FileSite
import kotlin.math.max

/**
 * A reported cell matched in an imported cell file (docs/cell-file.md): the file's site and cell, its position
 * ([fileId], [siteIndex]) and distance from the phone (or the serving site). [exact] means matched by cell identity,
 * otherwise by channel and code near the phone; [ambiguous] means another site with the same channel and code is not
 * much farther.
 */
class FileMatch(
    val fileId: String,
    val fileName: String,
    val siteIndex: Int,
    val site: FileSite,
    val cell: FileCell,
    val distanceM: Double?,
    val exact: Boolean,
    val ambiguous: Boolean,
)

/**
 * Lookup index over the cells of all enabled files, for every technology. Matches by identity (CI with LAC, UMTS RNC
 * and C-Id, ECI, NCI) or, for cells that report only channel and code (neighbours: BSIC, PSC or PCI), the nearest file
 * cell with both. Sorted keys with binary search keep a whole country (150 000 cells) within a few MB.
 */
class FileCellIndex private constructor(
    private val sites: Array<FileSite>,
    private val siteFile: IntArray,
    private val siteInFile: IntArray,
    private val fileIds: Array<String>,
    private val fileNames: Array<String>,
    private val cells: Array<FileCell>,
    private val cellSite: IntArray,
    private val idKeys: LongArray,
    private val idCells: IntArray,
    private val radioKeys: LongArray,
    private val radioCells: IntArray,
) {
    val isEmpty: Boolean get() = cells.isEmpty()

    /**
     * The file's cell for [cell]. [network] (MCC × 1000 + MNC, the SIM's serving network) applies to cells that name
     * none; [reference] is the phone's location, or the serving site while that is unknown.
     */
    fun resolve(cell: RadioCell, network: Int?, reference: LatLon?): FileMatch? {
        if (cells.isEmpty()) return null
        val tech = techOf(cell.rat)
        val own = networkOf(cell.mcc, cell.mnc) ?: network
        val id = cell.cellId?.takeIf { it >= 0 }
        if (id != null) {
            for (net in listOfNotNull(own, ANY_NETWORK).distinct()) {
                byIdentity(tech, net, id, cell.tac, reference)?.let { return it }
            }
        }
        val code = cell.pci ?: return null
        val channel = cell.arfcn ?: return null
        return byRadio(tech, own, channel, code, reference)
    }

    private fun byIdentity(tech: CellTech, net: Int, id: Long, area: Int?, reference: LatLon?): FileMatch? {
        val found = ArrayList<Int>(2)
        collect(idKeys, idCells, idKey(tech, net, WHOLE, id), found)
        // GSM's CI and UMTS's C-Id are told apart only within their LAC.
        if (area != null && area >= 0 && (tech == CellTech.GSM || tech == CellTech.UMTS)) {
            collect(idKeys, idCells, idKey(tech, net, IN_AREA, (area.toLong() shl 16) or (id and 0xFFFF)), found)
        }
        if (found.isEmpty()) return null
        val distinct = found.distinct()
        // The same identity in several places (a CI reused across LACs, a site listed twice): prefer the reported LAC,
        // then the nearest.
        val inArea = if (area != null) distinct.filter { cells[it].area == area }.ifEmpty { distinct } else distinct
        val chosen = inArea.minByOrNull { away(it, reference) ?: Double.MAX_VALUE } ?: return null
        val unsure = inArea.map { cellSite[it] }.distinct().size > 1
        return match(chosen, reference, exact = !unsure, ambiguous = unsure)
    }

    private fun byRadio(tech: CellTech, network: Int?, channel: Int, code: Int, reference: LatLon?): FileMatch? {
        val found = ArrayList<Int>(4)
        collect(radioKeys, radioCells, radioKey(tech, channel, code), found)
        if (found.isEmpty()) return null
        var best = -1
        var bestAway: Double? = null
        var second: Double? = null
        var secondSeen = false
        for (index in found) {
            // Skip other networks' cells; a file without a network matches any.
            val net = netOf(cells[index])
            if (network != null && net != null && net != network) continue
            val away = away(index, reference)
            if (away != null && away > MAX_DISTANCE_M) continue
            when {
                best < 0 -> {
                    best = index
                    bestAway = away
                }
                // Two cells of one site (e.g. a sector listed per band) count as one candidate.
                cellSite[index] == cellSite[best] -> if ((away ?: Double.MAX_VALUE) < (bestAway ?: Double.MAX_VALUE)) {
                    best = index
                    bestAway = away
                }
                (away ?: Double.MAX_VALUE) < (bestAway ?: Double.MAX_VALUE) -> {
                    second = bestAway
                    secondSeen = true
                    best = index
                    bestAway = away
                }
                !secondSeen || (away ?: Double.MAX_VALUE) < (second ?: Double.MAX_VALUE) -> {
                    second = away
                    secondSeen = true
                }
            }
        }
        if (best < 0) return null
        // Without a reference location, only a unique candidate is accepted.
        if (bestAway == null && secondSeen) return null
        val other = second
        val near = bestAway
        val unsure = other != null && near != null && other < max(near * AMBIGUOUS_RATIO, near + AMBIGUOUS_MARGIN_M)
        return match(best, reference, exact = false, ambiguous = unsure)
    }

    private fun match(index: Int, reference: LatLon?, exact: Boolean, ambiguous: Boolean): FileMatch {
        val site = cellSite[index]
        val file = siteFile[site]
        return FileMatch(fileIds[file], fileNames[file], siteInFile[site], sites[site], cells[index], away(index, reference), exact, ambiguous)
    }

    /** Distance from [reference] to the cell's site, in metres. */
    private fun away(index: Int, reference: LatLon?): Double? {
        reference ?: return null
        val site = sites[cellSite[index]]
        return Geo.distance(reference.lat, reference.lon, site.lat, site.lon)
    }

    companion object {
        val EMPTY = FileCellIndex(emptyArray(), IntArray(0), IntArray(0), emptyArray(), emptyArray(), emptyArray(), IntArray(0), LongArray(0), IntArray(0), LongArray(0), IntArray(0))

        /** Candidates beyond this are ignored; ambiguous when the runner-up is within the ratio or margin. */
        private const val MAX_DISTANCE_M = Geo.MAX_DISTANCE_M
        private const val AMBIGUOUS_RATIO = 1.6
        private const val AMBIGUOUS_MARGIN_M = 1_500.0

        /** Network key for files that name none; matches any. */
        private const val ANY_NETWORK = 0xFFFFF

        private const val WHOLE = 0L
        private const val IN_AREA = 1L

        /** Indexes the enabled, loaded files of [entries]. */
        fun build(entries: List<CellFiles.Entry>): FileCellIndex {
            val used = entries.filter { it.enabled && it.data != null }
            if (used.isEmpty()) return EMPTY
            val siteList = ArrayList<FileSite>()
            val siteFileList = ArrayList<Int>()
            val siteInFileList = ArrayList<Int>()
            val cellList = ArrayList<FileCell>()
            val cellSiteList = ArrayList<Int>()
            used.forEachIndexed { fileIndex, entry ->
                entry.data!!.sites.forEachIndexed { siteIndex, site ->
                    val at = siteList.size
                    siteList += site
                    siteFileList += fileIndex
                    siteInFileList += siteIndex
                    for (cell in site.cells) {
                        cellList += cell
                        cellSiteList += at
                    }
                }
            }
            val ids = KeyList(cellList.size * 2)
            val radios = KeyList(cellList.size)
            cellList.forEachIndexed { index, cell ->
                val net = netOf(cell) ?: ANY_NETWORK
                val whole = cell.id
                if (whole >= 0 && (cell.tech != CellTech.UMTS || cell.node >= 0)) ids.add(idKey(cell.tech, net, WHOLE, whole), index)
                if ((cell.tech == CellTech.GSM || cell.tech == CellTech.UMTS) && cell.area >= 0 && cell.cell >= 0) {
                    ids.add(idKey(cell.tech, net, IN_AREA, (cell.area.toLong() shl 16) or (cell.cell and 0xFFFF)), index)
                }
                if (cell.code >= 0 && cell.channel >= 0) radios.add(radioKey(cell.tech, cell.channel, cell.code), index)
            }
            val (idKeys, idCells) = ids.sorted()
            val (radioKeys, radioCells) = radios.sorted()
            return FileCellIndex(
                siteList.toTypedArray(), siteFileList.toIntArray(), siteInFileList.toIntArray(),
                used.map { it.id }.toTypedArray(), used.map { it.name }.toTypedArray(),
                cellList.toTypedArray(), cellSiteList.toIntArray(), idKeys, idCells, radioKeys, radioCells,
            )
        }

        fun techOf(rat: Rat): CellTech = when (rat) {
            Rat.GSM -> CellTech.GSM
            Rat.WCDMA -> CellTech.UMTS
            Rat.LTE -> CellTech.LTE
            Rat.NR -> CellTech.NR
        }

        /** MCC × 1000 + MNC from the modem's strings ("255", "03"); null when missing. */
        fun networkOf(mcc: String?, mnc: String?): Int? {
            val country = mcc?.trim()?.toIntOrNull() ?: return null
            val net = mnc?.trim()?.toIntOrNull() ?: return null
            return if (country in 0..999 && net in 0..999) country * 1000 + net else null
        }

        private fun netOf(cell: FileCell): Int? = if (cell.mcc in 0..999 && cell.mnc in 0..999) cell.mcc * 1000 + cell.mnc else null

        /** Technology (2 bits), network (20), whole id or LAC + id (1), the id (41). */
        private fun idKey(tech: CellTech, net: Int, kind: Long, id: Long): Long =
            (tech.ordinal.toLong() shl 62) or ((net.toLong() and 0xFFFFF) shl 42) or (kind shl 41) or (id and 0x1FFFFFFFFFFL)

        /** Technology (2 bits), channel (22), code (10). */
        private fun radioKey(tech: CellTech, channel: Int, code: Int): Long =
            (tech.ordinal.toLong() shl 32) or ((channel.toLong() and 0x3FFFFF) shl 10) or (code.toLong() and 0x3FF)

        /** Adds every value stored under [key] to [out]; [keys] is sorted, [values] parallel to it. */
        private fun collect(keys: LongArray, values: IntArray, key: Long, out: MutableList<Int>) {
            var low = 0
            var high = keys.size
            while (low < high) {
                val middle = (low + high) ushr 1
                if (keys[middle] < key) low = middle + 1 else high = middle
            }
            while (low < keys.size && keys[low] == key) {
                out += values[low]
                low++
            }
        }
    }

    /** Growable key → cell index pairs, sorted by key once complete. */
    private class KeyList(capacity: Int) {
        private var keys = LongArray(maxOf(capacity, 4))
        private var values = IntArray(maxOf(capacity, 4))
        private var size = 0

        fun add(key: Long, value: Int) {
            if (size == keys.size) {
                keys = keys.copyOf(size * 2)
                values = values.copyOf(size * 2)
            }
            keys[size] = key
            values[size] = value
            size++
        }

        fun sorted(): Pair<LongArray, IntArray> {
            val order = (0 until size).sortedWith { a, b -> keys[a].compareTo(keys[b]) }
            return LongArray(size) { keys[order[it]] } to IntArray(size) { values[order[it]] }
        }
    }
}
