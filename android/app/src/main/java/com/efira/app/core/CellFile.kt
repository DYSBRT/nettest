package com.efira.app.core

import com.efira.app.modem.Geo
import com.efira.app.modem.gsmBand
import com.efira.app.modem.qc.lteBandForEarfcn
import com.efira.app.modem.qc.nrBandLabelForArfcn
import com.efira.app.modem.qc.wcdmaBandForUarfcn
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** A cell's radio technology in an imported cell file (docs/cell-file.md); [bit] is its flag in a technology mask. */
enum class CellTech(val title: String, val generation: String, val bit: Int) {
    GSM("GSM", "2G", 1),
    UMTS("UMTS", "3G", 2),
    LTE("LTE", "4G", 4),
    NR("NR", "5G", 8);

    companion object {
        const val ALL = 15

        /** 2G and 3G; a site with only these is drawn hollow. */
        const val LEGACY = 3

        fun parse(text: String): CellTech? = when (text.trim().uppercase().filter { it.isLetterOrDigit() || it == '+' }) {
            "GSM", "2G", "GERAN", "GPRS", "EDGE", "DCS", "GSM900", "GSM1800", "DCS1800", "EGSM" -> GSM
            "UMTS", "3G", "WCDMA", "UTRAN", "HSPA", "HSPA+", "HSDPA", "UMTS900", "UMTS2100" -> UMTS
            "LTE", "4G", "EUTRAN", "LTEA", "LTE+", "LTEFDD", "LTETDD", "TDLTE", "FDDLTE", "4G+" -> LTE
            "NR", "5G", "NR5G", "5GNR", "NRSA", "NRNSA", "5GSA", "5GNSA" -> NR
            else -> null
        }

        fun of(mask: Int): List<CellTech> = entries.filter { mask and it.bit != 0 }
    }
}

/**
 * A cell from the file: its identities and its site's position. Numbers the file lacks are −1. [node] and [cell] are
 * also derived from a full identity (a CLF CID, a `cid` column).
 */
class FileCell(
    val tech: CellTech,
    val mcc: Int,
    val mnc: Int,
    /** LAC (GSM, UMTS) or TAC (LTE, NR). */
    val area: Int,
    /** RNC (UMTS), eNB (LTE), gNB (NR); −1 for GSM. */
    val node: Long,
    /** CI (GSM), C-Id (UMTS), the cell within the eNB or gNB. */
    val cell: Long,
    /** BSIC, PSC, PCI. */
    val code: Int,
    /** ARFCN, UARFCN, EARFCN, NR-ARFCN of the downlink. */
    val channel: Int,
    val band: String?,
    val azimuth: Int,
    val name: String,
    val lat: Double,
    val lon: Double,
    /** NR: how many of the NCI's 36 bits are the gNB ID. */
    val gnbBits: Int = DEFAULT_GNB_BITS,
) {
    /** The full cell identity as a modem reports it: CI, RNC × 65536 + C-Id, ECI, NCI; −1 if unknown. */
    val id: Long
        get() = when {
            cell < 0 -> -1
            tech == CellTech.GSM -> cell
            node < 0 -> if (tech == CellTech.UMTS) cell else -1
            tech == CellTech.UMTS -> node * 65_536 + cell
            tech == CellTech.LTE -> node * 256 + cell
            else -> (node shl (36 - gnbBits)) or cell
        }

    companion object {
        const val DEFAULT_GNB_BITS = 24
    }
}

/** A site from the file: its cells, positioned at their centroid. */
class FileSite(val name: String, val mcc: Int, val mnc: Int, val lat: Double, val lon: Double, val cells: List<FileCell>) {
    /** Technologies of its cells, as a mask of [CellTech.bit]. */
    val techs: Int = cells.fold(0) { mask, cell -> mask or cell.tech.bit }

    val operator: Operator? get() = CellFiles.operatorOf(mcc, mnc)
}

enum class CellFileFormat { CSV, CLF }

/** What a file column is read as (docs/cell-file.md). */
enum class CellField { TECH, MCC, MNC, PLMN, OPERATOR, SITE, LAT, LON, AREA, NODE, CELL, CID, CODE, CHANNEL, BAND, AZIMUTH, NAME, GNB_BITS }

/** A file column, the field it maps to, and its first row's value. */
class ColumnUse(val field: CellField, val header: String, val sample: String)

/** Why a row was skipped. */
enum class SkipReason { NO_PLACE, NO_TECH }

/**
 * A parsed file: its sites, column mapping, required fields it lacks ([missing]: position or technology), and skipped
 * rows by reason.
 */
class CellFileData(
    val format: CellFileFormat,
    val separator: Char,
    val columns: List<ColumnUse>,
    val missing: List<CellField>,
    /** No network column (MCC/MNC, PLMN or operator): the whole file belongs to the network chosen for it. */
    val noNetwork: Boolean,
    val rows: Int,
    val sites: List<FileSite>,
    val skipped: Map<SkipReason, Int>,
) {
    // Cached: a full plan has 150 000 cells, and these counts are read on every recomposition.
    val cellCount: Int by lazy { sites.sumOf { it.cells.size } }

    private val perTech: IntArray by lazy {
        IntArray(CellTech.entries.size).also { counts -> for (site in sites) for (cell in site.cells) counts[cell.tech.ordinal]++ }
    }

    /** Cells by technology. */
    fun cellsOf(tech: CellTech): Int = perTech[tech.ordinal]

    /** Sites with only 2G and 3G cells. */
    val legacySites: Int by lazy { sites.count { it.techs and CellTech.LEGACY.inv() == 0 } }

    /** Site counts by network (null: unknown to the app), largest first. */
    val networks: List<Pair<Operator?, Int>> by lazy {
        sites.groupingBy { it.operator }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }
    }
}

/** Reads a cell file: the app's CSV (docs/cell-file.md) or a CLF. */
object CellFileParser {
    /** The network for rows that give none (no MCC/MNC, PLMN or operator column). */
    class Network(val mcc: Int, val mnc: Int)

    fun parse(bytes: ByteArray, network: Network? = null): CellFileData = parse(decode(bytes), network)

    fun parse(text: String, network: Network? = null): CellFileData {
        val lines = text.removePrefix("﻿").lineSequence().map { it.trimEnd('\r') }.filter { it.isNotBlank() && !it.trimStart().startsWith("#") }.toList()
        val first = lines.firstOrNull() ?: return CellFileData(CellFileFormat.CSV, ';', emptyList(), listOf(CellField.LAT, CellField.LON), true, 0, emptyList(), emptyMap())
        return if (isClf(first)) parseClf(lines, network) else parseCsv(lines, network)
    }

    /** UTF-8 if valid, else Windows-1251 (Excel CSV on a Cyrillic Windows). */
    fun decode(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        String(bytes, Charset.forName("windows-1251"))
    }

    // ── CSV ─────────────────────────────────────────────────────────────

    private val ALIASES: Map<String, CellField> = buildMap {
        fun add(field: CellField, vararg names: String) = names.forEach { put(it, field) }
        add(CellField.TECH, "tech", "rat", "technology", "system", "radio", "standard", "технологія", "технология", "стандарт")
        add(CellField.MCC, "mcc")
        add(CellField.MNC, "mnc")
        add(CellField.PLMN, "plmn", "mccmnc", "hni", "plmnid")
        add(CellField.OPERATOR, "operator", "carrier", "provider", "оператор")
        add(CellField.SITE, "site", "sitename", "siteid", "sitecode", "bts", "btsname", "nodeb", "nodebname", "station", "stationname", "сайт", "станція", "станция", "бс")
        add(CellField.LAT, "lat", "latitude", "y", "широта")
        add(CellField.LON, "lon", "lng", "long", "longitude", "x", "довгота", "долгота")
        add(CellField.AREA, "area", "lac", "tac", "lactac", "taclac", "lacortac", "la", "ta")
        add(CellField.NODE, "node", "nodeid", "rnc", "rncid", "enb", "enbid", "enodeb", "enodebid", "gnb", "gnbid", "gnodeb", "gnodebid")
        add(CellField.CELL, "cell", "cellid", "ci", "lcid", "localcellid", "lci")
        add(CellField.CID, "cid", "eci", "nci", "ucid", "uccid", "longcid", "longcellid", "fullcellid", "ecgi", "ncgi")
        add(CellField.CODE, "code", "pci", "psc", "bsic", "sc", "scramblingcode", "pcipscbsic", "bsicpscpci", "pscpci", "pcipsc")
        add(CellField.CHANNEL, "channel", "arfcn", "uarfcn", "earfcn", "nrarfcn", "dlarfcn", "dlearfcn", "dluarfcn", "earfcndl", "uarfcndl", "bcch", "ssbarfcn", "nrarfcndl")
        add(CellField.BAND, "band", "freqband", "діапазон", "диапазон")
        add(CellField.AZIMUTH, "azimuth", "az", "azi", "dir", "direction", "bearing", "азимут")
        add(CellField.NAME, "name", "cellname", "label", "description", "desc", "comment", "note", "назва", "название", "коментар", "комментарий")
        add(CellField.GNB_BITS, "gnbbits", "gnblength", "gnbidlength")
    }

    /** Headers that say which technology a file without a `tech` column is. */
    private val TECH_HINTS: Map<String, CellTech> = buildMap {
        listOf("earfcn", "dlearfcn", "earfcndl", "enb", "enbid", "enodeb", "enodebid", "eci", "ecgi").forEach { put(it, CellTech.LTE) }
        listOf("uarfcn", "dluarfcn", "uarfcndl", "psc", "rnc", "rncid", "sc", "scramblingcode", "ucid").forEach { put(it, CellTech.UMTS) }
        listOf("bsic", "bcch").forEach { put(it, CellTech.GSM) }
        listOf("nrarfcn", "nrarfcndl", "ssbarfcn", "gnb", "gnbid", "gnodeb", "gnodebid", "nci", "ncgi").forEach { put(it, CellTech.NR) }
    }

    private fun normalize(header: String): String = header.trim().lowercase().filter { it.isLetterOrDigit() }

    private fun parseCsv(lines: List<String>, network: Network?): CellFileData {
        val headerLine = lines.first()
        val separator = listOf(';', '\t', ',').maxBy { sep -> splitRow(headerLine, sep).size }
        val headers = splitRow(headerLine, separator)
        val index = LinkedHashMap<CellField, Int>()
        headers.forEachIndexed { at, header -> ALIASES[normalize(header)]?.let { field -> index.putIfAbsent(field, at) } }
        val hinted = headers.mapNotNull { TECH_HINTS[normalize(it)] }.distinct()
        val fileTech = if (CellField.TECH !in index) hinted.singleOrNull() else null
        val noNetwork = listOf(CellField.MCC, CellField.PLMN, CellField.OPERATOR).none { it in index }
        val missing = buildList {
            if (CellField.LAT !in index) add(CellField.LAT)
            if (CellField.LON !in index) add(CellField.LON)
            if (CellField.TECH !in index && fileTech == null) add(CellField.TECH)
        }
        val rows = lines.drop(1).map { splitRow(it, separator) }
        val columns = index.map { (field, at) -> ColumnUse(field, headers[at].trim(), rows.firstOrNull()?.getOrNull(at)?.trim().orEmpty()) }
        if (missing.isNotEmpty()) return CellFileData(CellFileFormat.CSV, separator, columns, missing, noNetwork, rows.size, emptyList(), emptyMap())

        val decimalComma = separator != ','
        val cells = ArrayList<Pair<String?, FileCell>>(rows.size)
        val skipped = HashMap<SkipReason, Int>()
        for (row in rows) {
            fun text(field: CellField): String? = index[field]?.let { row.getOrNull(it) }?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() }
            fun long(field: CellField): Long? = text(field)?.let(::parseLong)
            fun double(field: CellField): Double? = text(field)?.let { if (decimalComma) it.replace(',', '.') else it }?.toDoubleOrNull()
            val tech = text(CellField.TECH)?.let(CellTech::parse) ?: fileTech
            if (tech == null) {
                skipped.merge(SkipReason.NO_TECH, 1, Int::plus)
                continue
            }
            val lat = double(CellField.LAT)
            val lon = double(CellField.LON)
            if (lat == null || lon == null || !placeIsReal(lat, lon)) {
                skipped.merge(SkipReason.NO_PLACE, 1, Int::plus)
                continue
            }
            var mcc = long(CellField.MCC)?.toInt() ?: -1
            var mnc = long(CellField.MNC)?.toInt() ?: -1
            if (mcc < 0) text(CellField.PLMN)?.filter { it.isDigit() }?.takeIf { it.length in 5..6 }?.let { plmn ->
                mcc = plmn.take(3).toInt()
                mnc = plmn.drop(3).toInt()
            }
            if (mcc < 0) text(CellField.OPERATOR)?.let(CellFiles::operatorNamed)?.let { operator ->
                mcc = 255
                mnc = CellFiles.mncOf(operator)
            }
            if (mcc < 0 && network != null) {
                mcc = network.mcc
                mnc = network.mnc
            }
            val gnbBits = long(CellField.GNB_BITS)?.toInt()?.takeIf { it in 22..32 } ?: FileCell.DEFAULT_GNB_BITS
            var node = long(CellField.NODE) ?: -1
            var cell = long(CellField.CELL) ?: -1
            val whole = long(CellField.CID)
            if (whole != null && (cell < 0 || (node < 0 && tech != CellTech.GSM))) {
                when (tech) {
                    CellTech.GSM -> cell = whole
                    CellTech.UMTS -> if (whole >= 65_536) {
                        node = whole / 65_536
                        cell = whole % 65_536
                    } else {
                        cell = whole
                    }
                    CellTech.LTE -> if (node >= 0 && whole < 256) cell = whole else {
                        node = whole / 256
                        cell = whole % 256
                    }
                    CellTech.NR -> {
                        node = whole shr (36 - gnbBits)
                        cell = whole and ((1L shl (36 - gnbBits)) - 1)
                    }
                }
            }
            val channel = long(CellField.CHANNEL)?.toInt() ?: -1
            val azimuth = double(CellField.AZIMUTH)?.toInt()?.let { ((it % 360) + 360) % 360 } ?: -1
            val fileCell = FileCell(
                tech = tech, mcc = mcc, mnc = mnc,
                area = long(CellField.AREA)?.toInt() ?: -1,
                node = node, cell = cell,
                code = long(CellField.CODE)?.toInt() ?: -1,
                channel = channel,
                band = text(CellField.BAND) ?: bandOf(tech, channel),
                azimuth = azimuth,
                name = text(CellField.NAME).orEmpty(),
                lat = lat, lon = lon, gnbBits = gnbBits,
            )
            cells += text(CellField.SITE) to fileCell
        }
        return CellFileData(CellFileFormat.CSV, separator, columns, emptyList(), noNetwork, rows.size, group(cells), skipped)
    }

    /** Splits a row at [separator]; a double-quoted field may contain it, and "" is an escaped quote. */
    internal fun splitRow(line: String, separator: Char): List<String> {
        if ('"' !in line) return line.split(separator)
        val out = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var at = 0
        while (at < line.length) {
            val char = line[at]
            when {
                quoted && char == '"' && line.getOrNull(at + 1) == '"' -> {
                    field.append('"')
                    at++
                }
                char == '"' -> quoted = !quoted
                !quoted && char == separator -> {
                    out += field.toString()
                    field.clear()
                }
                else -> field.append(char)
            }
            at++
        }
        out += field.toString()
        return out
    }

    /** Parses a whole number, also when written as a decimal ("12345.0", as Excel does) or in hex ("0x1F"). */
    private fun parseLong(text: String): Long? {
        val clean = text.trim()
        clean.toLongOrNull()?.let { return it }
        if (clean.startsWith("0x", ignoreCase = true)) return clean.drop(2).toLongOrNull(16)
        val number = clean.replace(',', '.').toDoubleOrNull() ?: return null
        return if (number == Math.floor(number) && number >= 0) number.toLong() else null
    }

    private fun placeIsReal(lat: Double, lon: Double): Boolean = lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    // ── CLF ─────────────────────────────────────────────────────────────

    /** `25501;CID;LAC;RNC;lat;lon;…`: no header, PLMN first. */
    private fun isClf(line: String): Boolean {
        val parts = line.split(';')
        return parts.size >= 8 && parts[0].trim().length in 5..6 && parts[0].trim().all { it.isDigit() } && parts[1].trim().all { it.isDigit() }
    }

    private val AZIMUTH = Regex("""AZ:\s*(\d+)""", RegexOption.IGNORE_CASE)

    private fun parseClf(lines: List<String>, network: Network?): CellFileData {
        val cells = ArrayList<Pair<String?, FileCell>>(lines.size)
        val skipped = HashMap<SkipReason, Int>()
        for (line in lines) {
            val parts = line.split(';')
            if (parts.size < 8) {
                skipped.merge(SkipReason.NO_PLACE, 1, Int::plus)
                continue
            }
            val plmn = parts[0].trim()
            val cid = parts[1].trim().toLongOrNull()
            val area = parts[2].trim().toIntOrNull() ?: -1
            val rnc = parts[3].trim().toIntOrNull() ?: 0
            val lat = parts[4].trim().toDoubleOrNull()
            val lon = parts[5].trim().toDoubleOrNull()
            if (cid == null || lat == null || lon == null || !placeIsReal(lat, lon)) {
                skipped.merge(SkipReason.NO_PLACE, 1, Int::plus)
                continue
            }
            val label = parts[7].trim()
            val head = label.substringBefore(',').trim()
            val token = head.substringAfterLast('_', "")
            val labelled = clfTech(token)
            val tech = labelled?.first ?: when {
                rnc > 0 -> CellTech.UMTS
                cid >= 65_536 -> CellTech.LTE
                else -> CellTech.GSM
            }
            val site = if (labelled != null) head.substringBeforeLast('_') else head
            val mcc = plmn.take(3).toIntOrNull() ?: network?.mcc ?: -1
            val mnc = plmn.drop(3).toIntOrNull() ?: network?.mnc ?: -1
            val (node, cell) = when (tech) {
                CellTech.LTE -> (cid / 256) to (cid % 256)
                CellTech.UMTS -> (if (rnc > 0) rnc.toLong() else -1L) to cid
                CellTech.NR -> (cid shr (36 - FileCell.DEFAULT_GNB_BITS)) to (cid and ((1L shl (36 - FileCell.DEFAULT_GNB_BITS)) - 1))
                CellTech.GSM -> -1L to cid
            }
            cells += site.ifEmpty { null } to FileCell(
                tech = tech, mcc = mcc, mnc = mnc, area = area, node = node, cell = cell, code = -1, channel = -1,
                band = labelled?.second, azimuth = AZIMUTH.find(label)?.groupValues?.get(1)?.toIntOrNull()?.let { it % 360 } ?: -1,
                // The label is only site and band, both stored already; keeping a full plan's labels wastes memory.
                name = if (labelled != null) "" else head, lat = lat, lon = lon,
            )
        }
        val columns = listOf(
            ColumnUse(CellField.PLMN, "1", lines.first().substringBefore(';')),
            ColumnUse(CellField.CID, "2", lines.first().split(';').getOrNull(1).orEmpty()),
            ColumnUse(CellField.AREA, "3", lines.first().split(';').getOrNull(2).orEmpty()),
            ColumnUse(CellField.NODE, "4", lines.first().split(';').getOrNull(3).orEmpty()),
            ColumnUse(CellField.LAT, "5", lines.first().split(';').getOrNull(4).orEmpty()),
            ColumnUse(CellField.LON, "6", lines.first().split(';').getOrNull(5).orEmpty()),
            ColumnUse(CellField.NAME, "8", lines.first().split(';').getOrNull(7).orEmpty()),
        )
        return CellFileData(CellFileFormat.CLF, ';', columns, emptyList(), false, lines.size, group(cells), skipped)
    }

    /**
     * A CLF label's technology suffix and the band it implies: `G` GSM 900, `D` DCS 1800, `U` UMTS, `L18`, `L21`… LTE,
     * `N78`. `D` is GSM 1800, not UMTS 900 (31 059 such rows in Vodafone's plan).
     */
    private fun clfTech(token: String): Pair<CellTech, String?>? {
        val upper = token.uppercase()
        return when {
            upper == "G" || upper == "GSM" -> CellTech.GSM to "GSM 900"
            upper == "D" || upper == "DCS" -> CellTech.GSM to "DCS 1800"
            upper == "U" || upper == "UMTS" -> CellTech.UMTS to "B1"
            upper.length == 3 && upper[0] == 'L' && upper.drop(1).all { it.isDigit() } -> CellTech.LTE to LTE_LABELS[upper.drop(1)]
            upper.length in 2..4 && upper[0] == 'N' && upper.drop(1).all { it.isDigit() } -> CellTech.NR to "n${upper.drop(1).trimStart('0')}"
            else -> null
        }
    }

    /** CLF labels by frequency: L18 is 1800 MHz, B3. */
    private val LTE_LABELS = mapOf("08" to "B20", "09" to "B8", "18" to "B3", "21" to "B1", "23" to "B40", "26" to "B7", "38" to "B38", "07" to "B28")

    // ── Sites ───────────────────────────────────────────────────────────

    /** Cells further than this from a site's first cell start a site of their own under the same name. */
    private const val SITE_SPREAD_M = 1_500.0

    /**
     * Groups cells into sites by the row's site name (within its network), else by position. A name reused far apart
     * (two towns numbering sites alike) gives one site per place. A site sits at the centroid of its cells.
     */
    private fun group(cells: List<Pair<String?, FileCell>>): List<FileSite> {
        class Group(val name: String?, val first: FileCell) {
            val cells = ArrayList<FileCell>()
        }
        val groups = LinkedHashMap<String, MutableList<Group>>()
        for ((site, cell) in cells) {
            val key = if (site != null) "${cell.mcc}-${cell.mnc}|$site" else "${cell.mcc}-${cell.mnc}@${Math.round(cell.lat * 10_000)},${Math.round(cell.lon * 10_000)}"
            val list = groups.getOrPut(key) { ArrayList(1) }
            val group = list.firstOrNull { Geo.distance(it.first.lat, it.first.lon, cell.lat, cell.lon) <= SITE_SPREAD_M }
                ?: Group(site, cell).also { list += it }
            group.cells += cell
        }
        return groups.values.flatten().map { group ->
            val ordered = group.cells.sortedWith(compareBy({ it.tech.ordinal }, { it.node }, { it.cell }))
            FileSite(
                name = group.name ?: siteName(ordered),
                mcc = group.first.mcc, mnc = group.first.mnc,
                lat = ordered.sumOf { it.lat } / ordered.size, lon = ordered.sumOf { it.lon } / ordered.size,
                cells = ordered,
            )
        }
    }

    /** Name for a site the file does not name: its cells' name, else its eNB or gNB, else its first cell. */
    private fun siteName(cells: List<FileCell>): String {
        cells.firstOrNull { it.name.isNotEmpty() }?.let { return it.name }
        cells.firstOrNull { it.tech == CellTech.LTE && it.node >= 0 }?.let { return "eNB ${it.node}" }
        cells.firstOrNull { it.tech == CellTech.NR && it.node >= 0 }?.let { return "gNB ${it.node}" }
        val first = cells.first()
        return if (first.cell >= 0) "${first.tech.title} ${first.cell}" else first.tech.title
    }

    /** The band of a channel, named as in the modem code. */
    internal fun bandOf(tech: CellTech, channel: Int): String? {
        if (channel < 0) return null
        return when (tech) {
            CellTech.GSM -> gsmBand(channel, "255")
            CellTech.UMTS -> wcdmaBandForUarfcn(channel)?.let { "B$it" }
            CellTech.LTE -> lteBandForEarfcn(channel)?.let { "B$it" }
            CellTech.NR -> nrBandLabelForArfcn(channel.toLong())
        }
    }
}
