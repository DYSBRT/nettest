package com.efira.app.core

import com.efira.app.modem.Geo
import com.efira.app.modem.LatLon

/** A site from the imported cell files that matched a search: its file, its index there, and the matching cells. */
class FileFound(
    val entry: CellFiles.Entry,
    val index: Int,
    val site: FileSite,
    /** The cells that match the query; empty when the site's own name matches. */
    val cells: List<FileCell>,
    /** True when every one of [cells] matched by its node number (eNB, gNB, RNC). */
    val byNode: Boolean,
    /** Distance from the search origin; null while the phone's position is unknown. */
    val distanceM: Double?,
)

/** A search result: the best matches and the total number of matching sites. */
class FileSearchResult(val found: List<FileFound>, val total: Int) {
    companion object {
        val NONE = FileSearchResult(emptyList(), 0)
    }
}

/**
 * Searches sites of the enabled cell files. The query is split into words and a site must match all of them: in its
 * name, or the remaining words in one of its cells. A cell matches by name (substring), band or technology, node or
 * full identity (prefix: "113931", "201134/13"), PCI/PSC/BSIC, channel, LAC/TAC or CI (whole numbers). "PCI 51",
 * "eNB 113931", "TAC 26768" restrict the number to that field, in the technologies that use the term. Closer matches
 * rank first (exact, then prefix, then substring), then nearer ones. An empty query lists the nearest sites.
 */
object CellFileSearch {
    /** Most sites listed; the rest are only counted. */
    const val SHOWN = 60

    /**
     * Matches [query] against enabled files and sites with any of [techs]; distances are measured from [from]. Call off
     * the main thread: a country-wide plan has 150 000 cells. Returns early once [alive] turns false.
     */
    fun find(files: List<CellFiles.Entry>, techs: Int, query: String, from: LatLon?, shown: Int = SHOWN, alive: () -> Boolean = { true }): FileSearchResult {
        val phrase = query.trim().lowercase()
        val words = words(phrase)
        val hits = ArrayList<Hit>()
        for (entry in files) {
            if (!entry.enabled) continue
            val sites = entry.data?.sites ?: continue
            sites.forEachIndexed { index, site ->
                if (index and 1023 == 0 && !alive()) return FileSearchResult.NONE
                if (site.techs and techs == 0) return@forEachIndexed
                match(entry, index, site, phrase, words)?.let { hits += it }
            }
        }
        if (from != null) for (hit in hits) hit.away = Geo.distance(from.lat, from.lon, hit.site.lat, hit.site.lon)
        hits.sortWith(compareBy<Hit> { it.rank }.thenBy { it.away }.thenBy { it.site.name })
        return FileSearchResult(
            hits.take(shown).map { FileFound(it.entry, it.index, it.site, it.cells, it.byNode, it.away.takeIf { from != null }) },
            hits.size,
        )
    }

    private class Hit(val entry: CellFiles.Entry, val index: Int, val site: FileSite, val rank: Int, val cells: List<FileCell>, val byNode: Boolean) {
        var away = 0.0
    }

    /** The field a labelled number ("PCI 51") is matched against. */
    private enum class Kind { NODE, CELL, CODE, CHANNEL, AREA }

    /** A lower-cased query word; numbers are parsed too, "201134/13" into node and local cell. */
    private class Word(val text: String, val label: Label?, val number: Long?, val digits: Int, val node: Long? = null, val local: String? = null) {
        val kind: Kind? get() = label?.kind
    }

    /** A label before a number: the field it names and the technologies that use the term. */
    private class Label(val kind: Kind, val techs: Int)

    private val LABELS: Map<String, Label> = buildMap {
        fun add(kind: Kind, techs: Int, vararg names: String) = names.forEach { put(it, Label(kind, techs)) }
        val (gsm, umts, lte, nr) = CellTech.entries.map { it.bit }
        add(Kind.NODE, lte, "enb", "enodeb")
        add(Kind.NODE, nr, "gnb", "gnodeb")
        add(Kind.NODE, umts, "rnc")
        add(Kind.NODE, CellTech.ALL, "node")
        add(Kind.CELL, CellTech.ALL, "ci", "cid", "cell")
        add(Kind.CELL, lte, "eci")
        add(Kind.CELL, nr, "nci")
        add(Kind.CODE, lte or nr, "pci")
        add(Kind.CODE, umts, "psc")
        add(Kind.CODE, gsm, "bsic")
        add(Kind.CHANNEL, lte, "earfcn")
        add(Kind.CHANNEL, umts, "uarfcn")
        add(Kind.CHANNEL, nr, "nrarfcn", "nr-arfcn")
        add(Kind.CHANNEL, CellTech.ALL, "arfcn", "channel")
        add(Kind.AREA, lte or nr, "tac")
        add(Kind.AREA, gsm or umts, "lac")
    }

    private val LABELLED = Regex("""(${LABELS.keys.sortedByDescending { it.length }.joinToString("|")})[:=#]?(\d+)""")
    private val PAIR = Regex("""(\d+)[/\-:](\d*)""")
    private val SPACED_SLASH = Regex("""\s*/\s*""")
    private val SPACES = Regex("""[\s,;]+""")

    private fun words(phrase: String): List<Word> {
        val parts = phrase.replace(SPACED_SLASH, "/").split(SPACES).filter { it.isNotEmpty() }
        val out = ArrayList<Word>(parts.size)
        var at = 0
        while (at < parts.size) {
            val part = parts[at]
            val next = parts.getOrNull(at + 1)
            val label = LABELS[part.trimEnd(':', '=', '#')]
            if (label != null && next != null && (next[0].isDigit())) {
                out += word("$part $next", next, label)
                at += 2
                continue
            }
            val labelled = LABELLED.matchEntire(part)
            out += if (labelled != null) word(part, labelled.groupValues[2], LABELS[labelled.groupValues[1]]) else word(part, part, null)
            at++
        }
        return out
    }

    private fun word(text: String, number: String, label: Label?): Word {
        // Longer than any identity: treat it as a name.
        val whole = number.takeIf { it.length <= 12 && it.all { digit -> digit in '0'..'9' } }?.toLongOrNull()
        val pair = if (whole == null) PAIR.matchEntire(number) else null
        return Word(text, label, whole, number.length, pair?.groupValues?.get(1)?.takeIf { it.length <= 12 }?.toLongOrNull(), pair?.groupValues?.get(2))
    }

    private fun match(entry: CellFiles.Entry, index: Int, site: FileSite, phrase: String, words: List<Word>): Hit? {
        if (words.isEmpty()) return Hit(entry, index, site, 0, emptyList(), false)
        val whole = rankIn(site.name, phrase)
        if (whole >= 0) return Hit(entry, index, site, whole, emptyList(), false)
        // Words found in the name; one cell must match all the others.
        var rank = 0
        var rest: ArrayList<Word>? = null
        for (word in words) {
            val found = if (word.text.isEmpty()) -1 else rankIn(site.name, word.text)
            if (found >= 0) rank = maxOf(rank, found) else (rest ?: ArrayList<Word>(words.size).also { rest = it }) += word
        }
        val left = rest ?: return Hit(entry, index, site, rank, emptyList(), false)
        var best = Int.MAX_VALUE
        var byNode = true
        var found: ArrayList<FileCell>? = null
        for (cell in site.cells) {
            var worst = 0
            var node = true
            for (word in left) {
                val here = rankOf(cell, word)
                if (here < 0) {
                    worst = -1
                    break
                }
                worst = maxOf(worst, here)
                node = node && nodeRank(cell, word) >= 0
            }
            if (worst < 0) continue
            (found ?: ArrayList<FileCell>(4).also { found = it }) += cell
            best = minOf(best, worst)
            byNode = byNode && node
        }
        val cells = found ?: return null
        return Hit(entry, index, site, maxOf(rank, best), cells, byNode)
    }

    // Lower rank = closer match.
    private const val EXACT = 0
    private const val BEGINS = 1
    private const val HOLDS = 2
    private const val KIND = 3

    private fun rankIn(name: String, text: String): Int {
        val at = name.indexOf(text, ignoreCase = true)
        return when {
            at < 0 -> -1
            at > 0 -> HOLDS
            name.length == text.length -> EXACT
            else -> BEGINS
        }
    }

    /** Rank if [word] is the cell's node number or a prefix of it (at least two digits); else −1. */
    private fun nodeRank(cell: FileCell, word: Word): Int {
        val number = word.number ?: return -1
        if (cell.node < 0 || (word.kind != null && word.kind != Kind.NODE)) return -1
        return when {
            cell.node == number -> EXACT
            word.digits >= 2 && beginsWith(cell.node, number, word.digits) -> BEGINS
            else -> -1
        }
    }

    private fun rankOf(cell: FileCell, word: Word): Int {
        val kind = word.kind
        if (word.label != null && word.label.techs and cell.tech.bit == 0) return -1
        val pairNode = word.node
        if (pairNode != null) {
            // "201134/13", and "201134/" while the rest is being typed.
            val local = word.local.orEmpty()
            if (cell.node == pairNode && cell.cell >= 0 && (local.isEmpty() || cell.cell.toString().startsWith(local))) {
                return if (local.isEmpty() || cell.cell.toString() == local) EXACT else BEGINS
            }
        }
        val number = word.number
        if (number != null) {
            var rank = -1
            fun found(at: Int) {
                if (rank < 0 || at < rank) rank = at
            }
            nodeRank(cell, word).let { if (it >= 0) found(it) }
            if (kind == null || kind == Kind.CELL) {
                val id = cell.id
                if (id == number) found(EXACT)
                else if (word.digits >= 4 && beginsWith(id, number, word.digits)) found(HOLDS)
                // GSM CI and UMTS C-Id stand alone; an eNB or gNB local cell ID matches alone only when labelled.
                if (cell.cell == number && (kind != null || cell.tech == CellTech.GSM || cell.tech == CellTech.UMTS)) found(BEGINS)
            }
            if ((kind == null || kind == Kind.CODE) && cell.code.toLong() == number) found(HOLDS)
            if ((kind == null || kind == Kind.CHANNEL) && cell.channel.toLong() == number) found(HOLDS)
            if ((kind == null || kind == Kind.AREA) && cell.area.toLong() == number) found(HOLDS)
            if (rank >= 0 || kind != null) return rank
        }
        if (kind != null) return -1
        if (cell.name.isNotEmpty()) rankIn(cell.name, word.text).let { if (it >= 0) return it }
        if (cell.band?.let { bandIs(it, word.text) } == true) return KIND
        if (word.text == cell.tech.generation.lowercase() || word.text == cell.tech.title.lowercase()) return KIND
        return -1
    }

    /** "b3" matches B3, "gsm900" matches "GSM 900". */
    private fun bandIs(band: String, text: String): Boolean {
        var at = 0
        for (char in band) {
            if (char == ' ') continue
            if (at == text.length || char.lowercaseChar() != text[at]) return false
            at++
        }
        return at == text.length && at > 0
    }

    /** True if [number] in decimal starts with the [digits]-digit [prefix], compared as numbers. */
    private fun beginsWith(number: Long, prefix: Long, digits: Int): Boolean {
        if (number < 0 || digits == 0) return false
        var left = number
        while (left > prefix) left /= 10
        // "0012" is no prefix; 0 is a prefix only of 0.
        return left == prefix && (prefix > 0 || number == 0L) && prefix.toString().length == digits
    }
}
