package com.efira.app.modem.sec

import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.qc.ComboBand
import com.efira.app.modem.sec.UeCapWire.bytes
import com.efira.app.modem.sec.UeCapWire.number
import com.efira.app.modem.sec.UeCapWire.packed

/**
 * Turns a combination written as text into an entry of a Shannon modem's combination file ([UeCapConfig]). Notation:
 * `1A4A-3A4-n78A4A2`, per band: the band (LTE bare or with B, NR with n), its downlink class, the MIMO layers of each
 * carrier, then, if the band carries the uplink, the uplink class and its layers (1 if omitted). A missing class is A;
 * missing layers are what the file mostly has for the band.
 *
 * An entry is laid out exactly like the file's own (same fields, same order), and everything not written comes from
 * the file:
 * - LTE band of an EN-DC combination: its feature set from the modem's own table by carriers and layers;
 * - NR band: the per-carrier feature set (subcarrier spacing, bandwidth, modulation) the file mostly uses for the band
 *   with these layers; if none, the band's usual one with the layers changed, added to the file's table (3GPP caps it
 *   at 32);
 * - bandwidth combination sets and the intra-band EN-DC mark: from the file's combinations of the same bands, else of
 *   the same NR and LTE parts (set 0 if neither);
 * - LTE CA carriers ([UeCapConfig]: one bit per carrier): all of them, so the entry holds for any SIM;
 * - EN-DC / NR CA hardware variants: every one the file's combinations are for.
 *
 * Anything that can't be laid out that way is refused ([Problem]): a band the file lacks, a class or layer count with
 * no encoding, an uplink the file never has (EN-DC: one LTE band and one NR band), more bands or carriers than any of
 * the file's combinations. Going beyond the file's own combinations (more layers on a band, an unseen class or band
 * set) is reported as a [Note]; whether the radio can do it the file doesn't say.
 */
object UeCapBuild {
    /** One band as written; [dlLayers] null: the file's usual for the band. */
    data class Band(val band: Int, val nr: Boolean, val dlClass: Char, val dlLayers: Int?, val ulClass: Char?, val ulLayers: Int) {
        /** Combination notation: "3", "n78". */
        val name: String get() = if (nr) "n$band" else "$band"

        /** Standalone name: "B3", "n78". */
        val label: String get() = if (nr) "n$band" else "B$band"
    }

    enum class Kind {
        /** Empty input. */
        EMPTY,
        /** A word that is not a band ([Problem.what]). */
        SYNTAX,
        /** Downlink layers other than 2 or 4; uplink layers with no encoding. */
        LAYERS, UL_LAYERS,
        /** A class with no encoding here. */
        CLASS, UL_CLASS,
        /** A band in none of the file's combinations. */
        BAND,
        /** A mmWave band: its classes and sets aren't supported here. */
        MMWAVE,
        /** An NR band in the LTE file; no NR band in the EN-DC / NR CA file. */
        NR_IN_LTE, NO_NR,
        /** LTE CA of one carrier. */
        FEW_CARRIERS,
        /** No uplink band; EN-DC without exactly one LTE uplink band, or without an NR one; too many uplinks. */
        NO_UPLINK, UPLINK_LTE, UPLINK_NR, UPLINK_MANY,
        /** More bands or carriers than any combination of the file ([Problem.number]). */
        TOO_MANY_BANDS, TOO_MANY_CARRIERS,
        /** The combination is already listed (checked by the editor; the entry is still built). */
        EXISTS,
        /** The band has no uplink anywhere in the file. */
        NO_UL_SET,
        /** LTE and NR in one band, with no combination in the file to copy the intra-band marks from. */
        INTRA,
        /** The file's table of per-carrier feature sets is full. */
        TABLE_FULL,
        /** The entry doesn't read back as written, so it is never saved. */
        INTERNAL,
    }

    class Problem(val kind: Kind, val what: String = "", val number: Int = 0) : Exception("${kind.name} $what".trim())

    enum class NoteKind {
        /** More layers than any combination of the file has on the band ([Note.number]: the most it has). */
        LAYERS_ABOVE, UL_LAYERS_ABOVE,
        /** A class the file never has for the band. */
        CLASS_UNSEEN,
        /** No file combination has these bands and classes: bandwidth combination set 0. */
        SET_UNSEEN,
    }

    data class Note(val kind: NoteKind, val what: String = "", val number: Int = 0)

    /** A built combination: its entry (an LTE file's combination, an EN-DC / NR CA file's group), as it reads back. */
    class Built(val entry: ByteArray, val combo: CaCombo, val bands: List<Band>, val notes: List<Note>)

    /** A per-carrier feature set of an EN-DC / NR CA file: bytes, subcarrier spacing, MIMO and bandwidth. */
    class PerCc(val bytes: ByteArray, val scs: Long, val mimo: Long, val bandwidth: Long)

    /** The file's per-carrier feature sets, followed by those added by the combinations being built. */
    class Tables(val dl: MutableList<PerCc>, val ul: MutableList<PerCc>, private val baseDl: Int, private val baseUl: Int) {
        val addedDl: List<ByteArray> get() = dl.drop(baseDl).map { it.bytes }
        val addedUl: List<ByteArray> get() = ul.drop(baseUl).map { it.bytes }
    }

    /** What a file says about building combinations for it. */
    interface Catalog {
        val lte: Boolean

        /** The file's feature set tables, shared by several builds ([build] adds to them). */
        fun tables(): Tables

        /** Builds the entry for [bands]; throws [Problem]. */
        fun build(bands: List<Band>, tables: Tables = tables()): Built

        /** True if [entry] can go into the file as is: an NR group whose bands point at the file's own feature sets. */
        fun fits(entry: ByteArray): Boolean
    }

    /** The catalog of [file] (an LTE file when [lte]); throws if the file isn't laid out as expected. */
    fun catalog(file: ByteArray, lte: Boolean): Catalog = if (lte) LteCatalog(file) else NrCatalog(file)

    /** Parses a written combination; throws [Problem] ([Kind.EMPTY], [Kind.SYNTAX], [Kind.LAYERS]…). */
    fun parse(text: String): List<Band> {
        val words = text.split(SEPARATOR).filter { it.isNotEmpty() }
        if (words.isEmpty()) throw Problem(Kind.EMPTY)
        return words.map { word ->
            val match = WORD.matchEntire(word) ?: throw Problem(Kind.SYNTAX, word)
            val (prefix, number, dlClass, dlLayers, ulClass, ulLayers) = match.destructured
            val band = number.toInt()
            if (band == 0) throw Problem(Kind.SYNTAX, word)
            Band(
                band = band,
                nr = prefix.equals("n", ignoreCase = true),
                dlClass = dlClass.firstOrNull()?.uppercaseChar() ?: 'A',
                dlLayers = dlLayers.toIntOrNull(),
                ulClass = ulClass.firstOrNull()?.uppercaseChar(),
                ulLayers = ulLayers.toIntOrNull() ?: 1,
            )
        }
    }

    /** Normalises letter case as combinations write it: "3c4a-N78a" → "3C4A-n78A". */
    fun tidy(text: String): String = text.uppercase().replace(NR_PREFIX, "n")

    /** A file's combination in [parse] notation: "1A4A-3A4-n78A4A2". */
    fun notation(combo: CaCombo): String = notation(bands(combo))

    fun notation(bands: List<Band>): String = bands.joinToString("-") { band ->
        band.name + band.dlClass + (band.dlLayers ?: "") + (band.ulClass?.let { "$it" + if (band.ulLayers > 1) band.ulLayers else "" } ?: "")
    }

    /** A file combination's bands, each with the most layers among its carriers. */
    fun bands(combo: CaCombo): List<Band> = combo.bands.map {
        Band(it.band, it.nr, it.dlClass, it.dlLayers.maxOrNull(), it.ulClass, it.ulLayers.maxOrNull() ?: 1)
    }

    private val NR_PREFIX = Regex("""(?<![A-Z0-9])N(?=\d)""")
    private val SEPARATOR = Regex("""[\s+\-–—_,;/]+""")
    private val WORD = Regex("""([bBnN])?(\d{1,3})([a-zA-Z])?(\d)?(?:([a-zA-Z])(\d)?)?""")

    /** Bandwidth combination set 0: the first bit of the bit string. */
    private const val BCS0 = 0x80000000L
    private const val NR_OFFSET = 10000
    private const val MAX_PER_CC = 32

    private fun lteCarriers(cls: Char): Int = when (cls) {
        'A' -> 1
        'B', 'C' -> 2
        'D' -> 3
        'E' -> 4
        'F' -> 5
        else -> 0
    }

    /** Carriers of a sub-6 GHz NR class; wider classes aren't supported here. */
    private fun nrCarriers(cls: Char): Int = when (cls) {
        'A' -> 1
        'B', 'C' -> 2
        else -> 0
    }

    private fun letter(index: Int): Char = if (index in 1..26) 'A' + (index - 1) else '?'

    private fun <K> HashMap<K, Int>.count(key: K) {
        this[key] = (this[key] ?: 0) + 1
    }

    /** A band's layer counts: how often 2 and 4 occur, and the maximum. */
    private class Layers {
        var two = 0
        var four = 0
        var most = 0

        fun add(layers: Int) {
            if (layers == 2) two++ else if (layers == 4) four++
            if (layers > most) most = layers
        }

        val usual: Int get() = if (four >= two && four > 0) 4 else 2
    }

    private fun expected(bands: List<Resolved>): CaCombo = CaCombo(
        bands.map { b ->
            ComboBand(
                band = b.band, nr = b.nr, dlClass = b.dlClass, dlLayers = List(b.carriers) { b.layers },
                ulClass = b.ulClass, ulLayers = if (b.ulClass == null) emptyList() else List(b.ulCarriers) { b.ulLayers },
            )
        },
    )

    private class Resolved(val band: Int, val nr: Boolean, val dlClass: Char, val carriers: Int, val layers: Int, val ulClass: Char?, val ulCarriers: Int, val ulLayers: Int) {
        val label: String get() = if (nr) "n$band" else "B$band"
        val raw: Int get() = if (nr) band + NR_OFFSET else band
        fun written() = Band(band, nr, dlClass, layers, ulClass, ulLayers)
    }

    // --- LTE CA ---

    private class LteCatalog(file: ByteArray) : Catalog {
        override val lte = true

        private val bcsOf = HashMap<String, Long>()
        private val layers = HashMap<Int, Layers>()
        private val classes = HashMap<Int, HashSet<Char>>()
        private var maxBands = 0
        private var maxCarriers = 0
        private var carriers2 = 0L

        init {
            var combos = 0
            for (field in UeCapWire.fields(file)) {
                if (field.field != 2 || field.wire != 2) continue
                combos++
                val shape = ArrayList<String>()
                var bcs = 0L
                var count = 0
                for (inner in UeCapWire.fields(file, field.from, field.to)) {
                    if (inner.wire == 0) when (inner.field) {
                        2 -> bcs = inner.value
                        4 -> carriers2 = carriers2 or inner.value
                    }
                    if (inner.field != 1 || inner.wire != 2) continue
                    var band = 0
                    var dl = 0
                    for (part in UeCapWire.fields(file, inner.from, inner.to)) if (part.wire == 0) when (part.field) {
                        1 -> band = part.value.toInt()
                        2 -> dl = part.value.toInt()
                    }
                    val cls = letter(lteClass(dl))
                    shape += "$band$cls"
                    count += lteCarriers(cls)
                    layers.getOrPut(band) { Layers() }.add(((dl and 0xF) + 1) * 2)
                    classes.getOrPut(band) { HashSet() } += cls
                }
                bcsOf.putIfAbsent(shape.sorted().joinToString("-"), bcs)
                if (shape.size > maxBands) maxBands = shape.size
                if (count > maxCarriers) maxCarriers = count
            }
            require(combos > 0) { "no LTE combinations" }
        }

        override fun tables() = Tables(ArrayList(), ArrayList(), 0, 0)

        /** An LTE combination is self-contained. */
        override fun fits(entry: ByteArray) = true

        override fun build(bands: List<Band>, tables: Tables): Built {
            bands.firstOrNull { it.nr }?.let { throw Problem(Kind.NR_IN_LTE, it.label) }
            val notes = ArrayList<Note>()
            val resolved = bands.map { band ->
                val known = layers[band.band] ?: throw Problem(Kind.BAND, band.label)
                val carriers = lteCarriers(band.dlClass)
                if (carriers == 0) throw Problem(Kind.CLASS, band.name + band.dlClass)
                val count = band.dlLayers ?: known.usual
                if (count != 2 && count != 4) throw Problem(Kind.LAYERS, band.label)
                // Uplink class: the band's own, one carrier of it, or two contiguous ones of a wider band.
                val ulCarriers = band.ulClass?.let { ul ->
                    val fits = ul == 'A' || (ul == band.dlClass && ul in "BC") || (ul == 'C' && band.dlClass in "DEF")
                    if (!fits) throw Problem(Kind.UL_CLASS, band.name + ul)
                    if (band.ulLayers != 1) throw Problem(Kind.UL_LAYERS, band.label)
                    lteCarriers(ul)
                } ?: 0
                if (known.most in 1 until count) notes += Note(NoteKind.LAYERS_ABOVE, band.label, known.most)
                if (band.dlClass !in classes[band.band].orEmpty()) notes += Note(NoteKind.CLASS_UNSEEN, band.name + band.dlClass)
                Resolved(band.band, false, band.dlClass, carriers, count, band.ulClass, ulCarriers, 1)
            }.sortedBy { it.band }
            val total = resolved.sumOf { it.carriers }
            if (total < 2) throw Problem(Kind.FEW_CARRIERS)
            if (resolved.size > maxBands) throw Problem(Kind.TOO_MANY_BANDS, number = maxBands)
            if (total > maxCarriers) throw Problem(Kind.TOO_MANY_CARRIERS, number = maxCarriers)
            val uplinks = resolved.count { it.ulClass != null }
            if (uplinks == 0) throw Problem(Kind.NO_UPLINK)
            if (uplinks > 2) throw Problem(Kind.UPLINK_MANY)

            val shape = resolved.map { "${it.band}${it.dlClass}" }.sorted().joinToString("-")
            val bcs = bcsOf[shape] ?: BCS0.also { notes += Note(NoteKind.SET_UNSEEN) }
            val body = UeCapWire.message {
                for (band in resolved) bytes(1, UeCapWire.message {
                    number(1, band.band.toLong())
                    number(2, (lteClassBits(band.dlClass) or (band.layers / 2 - 1)).toLong())
                    number(3, (band.ulClass?.let { lteClassBits(it) } ?: 0).toLong())
                })
                number(2, bcs)
            }
            // All carriers: the first 64, and as many more as the file's own combinations use.
            val rest = if (carriers2 == 0L) 0L else (java.lang.Long.highestOneBit(carriers2) shl 1) - 1
            val entry = body + UeCapWire.message {
                number(3, -1L)
                number(4, rest)
            }
            val back = UeCapConfig.lte(UeCapWire.wrap(2, entry))?.combos?.singleOrNull()
            if (back != expected(resolved)) throw Problem(Kind.INTERNAL)
            return Built(entry, back, resolved.map { it.written() }, notes)
        }

        /** The class from the highest set bit of bits 15…8 (0x80 = A); 0 for none. */
        private fun lteClass(raw: Int): Int {
            val bits = (raw shr 8) and 0xFF
            return if (bits == 0) 0 else Integer.numberOfLeadingZeros(bits) - 23
        }

        private fun lteClassBits(cls: Char): Int = (0x80 shr (cls - 'A')) shl 8
    }

    // --- EN-DC and NR CA ---

    /** Use of an LTE + NR band pair in the file: in how many combinations, and how many of them intra-band. */
    private class PairUse {
        var count = 0
        var intra = 0
        /** The intra-band bandwidth combination set (-1: not written) and the kind of intra-band support. */
        val marks = HashMap<Pair<Long, Long>, Int>()
    }

    private class NrCatalog(file: ByteArray) : Catalog {
        override val lte = false

        /** All of the file's fields except the groups, used to read a single group. */
        private val shared: ByteArray
        private val dl = ArrayList<PerCc>()
        private val ul = ArrayList<PerCc>()

        /** Per band-and-class shape: how often each group feature set occurs. */
        private val features = HashMap<String, HashMap<UeCapKey, Int>>()
        private val nrSets = HashMap<String, HashMap<Long, Int>>()
        private val lteSets = HashMap<String, HashMap<Long, Int>>()
        private val pairs = HashMap<Long, PairUse>()

        /** Downlink sets per band (keyed by band and class, and by band alone as class 0); uplink sets per band. */
        private val dlUse = HashMap<Int, HashMap<Int, Int>>()
        private val ulUse = HashMap<Int, HashMap<Int, Int>>()
        private val lteLayers = HashMap<Int, Layers>()
        private val nrLayers = HashMap<Int, Layers>()
        private val nrUplink = HashMap<Int, Int>()
        private val lteClasses = HashMap<Int, HashSet<Char>>()
        private val nrClasses = HashMap<Int, HashSet<Char>>()
        /** All hardware variants the file's combinations are for (a bit each on an Exynos 5300, none on a 5400). */
        private var hardware = 0L
        private var maxBands = 0
        private var maxLteBands = 0
        private var maxNrBands = 0
        private var maxLteCarriers = 0
        private var maxNrCarriers = 0

        private class Part(val raw: Int, val dl: Int, val ul: Int, val dlFeature: Int, val dlPerCc: List<Int>, val ulPerCc: List<Int>)

        init {
            val top = UeCapWire.fields(file)
            shared = UeCapWire.message { for (field in top) if (field.field != 3) field.copy(file, this) }
            for (field in top) if (field.wire == 2) when (field.field) {
                6 -> dl += perCc(field.payload(file))
                7 -> ul += perCc(field.payload(file))
            }
            var groups = 0
            for (field in top) {
                if (field.field != 3 || field.wire != 2) continue
                groups++
                val inner = UeCapWire.fields(file, field.from, field.to)
                val own = inner.firstOrNull { it.field == 1 && it.wire == 2 }
                val marks = HashMap<Int, Long>()
                if (own != null) for (part in UeCapWire.fields(file, own.from, own.to)) if (part.wire == 0) marks[part.field] = part.value
                for (combo in inner) {
                    if (combo.field != 2 || combo.wire != 2) continue
                    val parts = ArrayList<Part>()
                    for (part in UeCapWire.fields(file, combo.from, combo.to)) when {
                        part.field == 1 && part.wire == 2 -> parts += part(file, part)
                        part.field == 2 && part.wire == 0 -> hardware = hardware or part.value
                    }
                    if (parts.isEmpty() || own == null) continue
                    learn(parts, UeCapKey(own.payload(file)), marks)
                }
            }
            require(groups > 0 && nrLayers.isNotEmpty()) { "no NR combinations" }
        }

        private fun part(file: ByteArray, field: UeCapWire.Field): Part {
            var raw = 0
            var dlClass = 0
            var ulClass = 0
            var dlFeature = 0
            val dlPerCc = ArrayList<Int>()
            val ulPerCc = ArrayList<Int>()
            for (part in UeCapWire.fields(file, field.from, field.to)) when {
                part.field == 6 -> dlPerCc += UeCapWire.numbers(file, part).map { it.toInt() }
                part.field == 7 -> ulPerCc += UeCapWire.numbers(file, part).map { it.toInt() }
                part.wire != 0 -> Unit
                part.field == 1 -> raw = part.value.toInt()
                part.field == 2 -> dlClass = part.value.toInt()
                part.field == 3 -> ulClass = part.value.toInt()
                part.field == 4 -> dlFeature = part.value.toInt()
            }
            return Part(raw, dlClass, ulClass, dlFeature, dlPerCc, ulPerCc)
        }

        private fun learn(parts: List<Part>, own: UeCapKey, marks: Map<Int, Long>) {
            val lteParts = parts.filter { it.raw < NR_OFFSET }
            val nrParts = parts.filter { it.raw > NR_OFFSET }
            features.getOrPut(shape(parts.map { it.raw to letter(it.dl) })) { HashMap() }.count(own)
            if (nrParts.isNotEmpty()) nrSets.getOrPut(shape(nrParts.map { it.raw to letter(it.dl) })) { HashMap() }.count(marks[1] ?: 0L)
            if (lteParts.isNotEmpty()) lteSets.getOrPut(shape(lteParts.map { it.raw to letter(it.dl) })) { HashMap() }.count(marks[3] ?: 0L)
            val intra = 2 in marks || (marks[5] ?: 0L) != 0L
            for (lteBand in lteParts.map { it.raw }.distinct()) for (nrBand in nrParts.map { it.raw - NR_OFFSET }.distinct()) {
                val use = pairs.getOrPut(pair(lteBand, nrBand)) { PairUse() }
                use.count++
                if (intra) {
                    use.intra++
                    use.marks.count((marks[2] ?: -1L) to (marks[5] ?: 0L))
                }
            }
            for (part in lteParts) {
                val cls = letter(part.dl)
                lteClasses.getOrPut(part.raw) { HashSet() } += cls
                val known = lteLayers.getOrPut(part.raw) { Layers() }
                UeCapConfig.lteDownlinkSet(part.dlFeature)?.forEach(known::add)
            }
            for (part in nrParts) {
                val band = part.raw - NR_OFFSET
                val cls = letter(part.dl)
                nrClasses.getOrPut(band) { HashSet() } += cls
                val known = nrLayers.getOrPut(band) { Layers() }
                for (id in part.dlPerCc) {
                    val set = dl.getOrNull(id - 1) ?: continue
                    dlUse.getOrPut(use(band, cls)) { HashMap() }.count(id)
                    dlUse.getOrPut(use(band, null)) { HashMap() }.count(id)
                    known.add(if (set.mimo == 2L) 4 else if (set.mimo == 1L) 2 else 0)
                }
                if (part.ul != 0) for (id in part.ulPerCc) {
                    val set = ul.getOrNull(id - 1) ?: continue
                    ulUse.getOrPut(band) { HashMap() }.count(id)
                    if (set.mimo > (nrUplink[band] ?: 0)) nrUplink[band] = set.mimo.toInt()
                }
            }
            if (parts.size > maxBands) maxBands = parts.size
            if (lteParts.size > maxLteBands) maxLteBands = lteParts.size
            if (nrParts.size > maxNrBands) maxNrBands = nrParts.size
            maxLteCarriers = maxOf(maxLteCarriers, lteParts.sumOf { lteCarriers(letter(it.dl)) })
            maxNrCarriers = maxOf(maxNrCarriers, nrParts.sumOf { it.dlPerCc.size })
        }

        private fun shape(parts: List<Pair<Int, Char>>): String = parts.map { (raw, cls) -> "$raw$cls" }.sorted().joinToString("-")

        private fun pair(lteBand: Int, nrBand: Int): Long = lteBand * 100_000L + nrBand

        private fun use(band: Int, cls: Char?): Int = band * 32 + (cls?.let { it - 'A' + 1 } ?: 0)

        private fun perCc(bytes: ByteArray): PerCc {
            var scs = 0L
            var mimo = 0L
            var bandwidth = 0L
            for (part in UeCapWire.fields(bytes)) if (part.wire == 0) when (part.field) {
                1 -> scs = part.value
                2 -> mimo = part.value
                3 -> bandwidth = part.value
            }
            return PerCc(bytes, scs, mimo, bandwidth)
        }

        override fun tables() = Tables(ArrayList(dl), ArrayList(ul), dl.size, ul.size)

        override fun fits(entry: ByteArray): Boolean = runCatching {
            UeCapWire.fields(entry).filter { it.field == 2 && it.wire == 2 }.all { combo ->
                UeCapWire.fields(entry, combo.from, combo.to).filter { it.field == 1 && it.wire == 2 }.map { part(entry, it) }.all { part ->
                    part.raw < NR_OFFSET || (part.dlPerCc.all { it in 1..dl.size } && part.ulPerCc.all { it in 1..ul.size })
                }
            }
        }.getOrDefault(false)

        override fun build(bands: List<Band>, tables: Tables): Built {
            if (bands.none { it.nr }) throw Problem(Kind.NO_NR)
            val notes = ArrayList<Note>()
            val resolved = bands.map { band -> if (band.nr) resolveNr(band, notes) else resolveLte(band, notes) }.sortedBy { it.raw }
            val lteBands = resolved.filter { !it.nr }
            val nrBands = resolved.filter { it.nr }
            val lteUplinks = lteBands.count { it.ulClass != null }
            val nrUplinks = nrBands.count { it.ulClass != null }
            if (lteBands.isNotEmpty()) {
                // EN-DC: the LTE and NR cell groups each need an uplink; the file has one band of each.
                if (lteUplinks != 1) throw Problem(Kind.UPLINK_LTE)
                if (nrUplinks == 0) throw Problem(Kind.UPLINK_NR)
                if (nrUplinks > 1) throw Problem(Kind.UPLINK_MANY)
            } else {
                if (nrUplinks == 0) throw Problem(Kind.NO_UPLINK)
                if (nrUplinks > 2) throw Problem(Kind.UPLINK_MANY)
            }
            if (resolved.size > maxBands) throw Problem(Kind.TOO_MANY_BANDS, number = maxBands)
            if (lteBands.size > maxLteBands) throw Problem(Kind.TOO_MANY_BANDS, "LTE", maxLteBands)
            if (nrBands.size > maxNrBands) throw Problem(Kind.TOO_MANY_BANDS, "NR", maxNrBands)
            if (lteBands.sumOf { it.carriers } > maxLteCarriers) throw Problem(Kind.TOO_MANY_CARRIERS, "LTE", maxLteCarriers)
            if (nrBands.sumOf { it.carriers } > maxNrCarriers) throw Problem(Kind.TOO_MANY_CARRIERS, "NR", maxNrCarriers)

            val own = groupFeatures(resolved, lteBands, nrBands, notes)
            val combo = UeCapWire.message {
                for (band in resolved) bytes(1, if (band.nr) nrPart(band, tables) else ltePart(band))
                number(2, hardware)
            }
            val entry = UeCapWire.message {
                bytes(1, own)
                bytes(2, combo)
            }
            val alone = shared + UeCapWire.message {
                tables.addedDl.forEach { bytes(6, it) }
                tables.addedUl.forEach { bytes(7, it) }
                bytes(3, entry)
            }
            val back = UeCapConfig.nr(alone)?.let { (it.endc + it.nrca).singleOrNull() }
            if (back != expected(resolved)) throw Problem(Kind.INTERNAL)
            return Built(entry, back, resolved.map { it.written() }, notes)
        }

        private fun resolveLte(band: Band, notes: MutableList<Note>): Resolved {
            val known = lteLayers[band.band] ?: throw Problem(Kind.BAND, band.label)
            val carriers = lteCarriers(band.dlClass)
            val count = band.dlLayers ?: known.usual
            if (count != 2 && count != 4) throw Problem(Kind.LAYERS, band.label)
            // The modem's own table has a set for one to four carriers of the same layers.
            if (carriers == 0 || UeCapConfig.lteDownlinkId(carriers, count) == null) throw Problem(Kind.CLASS, band.name + band.dlClass)
            if (band.ulClass != null) {
                if (band.ulClass != 'A') throw Problem(Kind.UL_CLASS, band.name + band.ulClass)
                if (band.ulLayers != 1) throw Problem(Kind.UL_LAYERS, band.label)
            }
            if (known.most in 1 until count) notes += Note(NoteKind.LAYERS_ABOVE, band.label, known.most)
            if (band.dlClass !in lteClasses[band.band].orEmpty()) notes += Note(NoteKind.CLASS_UNSEEN, band.name + band.dlClass)
            return Resolved(band.band, false, band.dlClass, carriers, count, band.ulClass, if (band.ulClass == null) 0 else 1, 1)
        }

        private fun resolveNr(band: Band, notes: MutableList<Note>): Resolved {
            if (band.band >= 257) throw Problem(Kind.MMWAVE, band.label)
            val known = nrLayers[band.band] ?: throw Problem(Kind.BAND, band.label)
            val carriers = nrCarriers(band.dlClass)
            if (carriers == 0) throw Problem(Kind.CLASS, band.name + band.dlClass)
            val count = band.dlLayers ?: known.usual
            if (count != 2 && count != 4) throw Problem(Kind.LAYERS, band.label)
            if (band.ulClass != null) {
                if (band.ulClass != 'A') throw Problem(Kind.UL_CLASS, band.name + band.ulClass)
                if (band.ulLayers !in 1..2) throw Problem(Kind.UL_LAYERS, band.label)
                if (ulUse[band.band].isNullOrEmpty()) throw Problem(Kind.NO_UL_SET, band.label)
                val most = nrUplink[band.band] ?: 1
                if (band.ulLayers > most) notes += Note(NoteKind.UL_LAYERS_ABOVE, band.label, most)
            }
            if (known.most in 1 until count) notes += Note(NoteKind.LAYERS_ABOVE, band.label, known.most)
            if (band.dlClass !in nrClasses[band.band].orEmpty()) notes += Note(NoteKind.CLASS_UNSEEN, band.name + band.dlClass)
            return Resolved(band.band, true, band.dlClass, carriers, count, band.ulClass, if (band.ulClass == null) 0 else 1, band.ulLayers)
        }

        /** The group's features: from the file's combinations of these bands and classes, else assembled. */
        private fun groupFeatures(all: List<Resolved>, lteBands: List<Resolved>, nrBands: List<Resolved>, notes: MutableList<Note>): ByteArray {
            features[shape(all.map { it.raw to it.dlClass })]?.maxByOrNull { it.value }?.let { return it.key.bytes }
            notes += Note(NoteKind.SET_UNSEEN)
            val nrSet = nrSets[shape(nrBands.map { it.raw to it.dlClass })]?.maxByOrNull { it.value }?.key
                ?: if (nrBands.sumOf { it.carriers } > 1) BCS0 else 0L
            val lteSet = if (lteBands.isEmpty()) 0L else lteSets[shape(lteBands.map { it.raw to it.dlClass })]?.maxByOrNull { it.value }?.key
                ?: if (lteBands.sumOf { it.carriers } > 1) BCS0 else 0L
            var intra: Pair<Long, Long>? = null
            for (lteBand in lteBands) for (nrBand in nrBands) {
                val use = pairs[pair(lteBand.band, nrBand.band)]
                when {
                    use != null && use.intra == use.count && use.count > 0 -> intra = use.marks.maxByOrNull { it.value }?.key ?: intra
                    use == null && lteBand.band == nrBand.band -> throw Problem(Kind.INTRA, "${lteBand.label} + ${nrBand.label}")
                }
            }
            val marks = intra
            return UeCapWire.message {
                number(1, nrSet)
                if (marks != null && marks.first >= 0) number(2, marks.first)
                number(3, lteSet)
                number(4, 0)
                number(5, marks?.second ?: 0L)
            }
        }

        /** An LTE band: its feature set from the modem's own table, and a placeholder (0) per carrier. */
        private fun ltePart(band: Resolved): ByteArray = UeCapWire.message {
            number(1, band.band.toLong())
            number(2, (band.dlClass - 'A' + 1).toLong())
            number(3, if (band.ulClass == null) 0L else 1L)
            number(4, UeCapConfig.lteDownlinkId(band.carriers, band.layers)!!.toLong())
            number(5, if (band.ulClass == null) 0L else UeCapConfig.LTE_UPLINK_ONE_LAYER.toLong())
            packed(6, List(band.carriers) { 0 })
            if (band.ulClass != null) packed(7, listOf(0))
        }

        /** An NR band: a per-carrier feature set for each of its carriers, one for its uplink. */
        private fun nrPart(band: Resolved, tables: Tables): ByteArray {
            val down = downlinkSet(band, tables)
            val up = if (band.ulClass == null) 0 else uplinkSet(band, tables.dl[down - 1], tables)
            return UeCapWire.message {
                number(1, (band.band + NR_OFFSET).toLong())
                number(2, (band.dlClass - 'A' + 1).toLong())
                number(3, if (band.ulClass == null) 0L else 1L)
                // 1: below 6 GHz; the uplink's value is its layers (two: an SRS port each).
                number(4, 1)
                number(5, if (band.ulClass == null) 0L else band.ulLayers.toLong())
                packed(6, List(band.carriers) { down })
                if (band.ulClass != null) packed(7, listOf(up))
            }
        }

        private fun downlinkSet(band: Resolved, tables: Tables): Int {
            val code = if (band.layers == 4) 2L else 1L
            val ofClass = dlUse[use(band.band, band.dlClass)]
            val ofBand = dlUse[use(band.band, null)] ?: throw Problem(Kind.BAND, band.label)
            for (use in listOfNotNull(ofClass, ofBand)) {
                use.entries.filter { tables.dl[it.key - 1].mimo == code }.maxByOrNull { it.value }?.let { return it.key }
            }
            // The file has the band only with other layers: take its usual set with these.
            val usual = tables.dl[(ofClass ?: ofBand).maxByOrNull { it.value }!!.key - 1]
            return place(tables.dl, withNumbers(usual.bytes, mapOf(2 to code)))
        }

        private fun uplinkSet(band: Resolved, down: PerCc, tables: Tables): Int {
            val code = band.ulLayers.toLong()
            val use = ulUse[band.band] ?: throw Problem(Kind.NO_UL_SET, band.label)
            fun like(id: Int) = tables.ul[id - 1].let { it.scs == down.scs && it.bandwidth == down.bandwidth }
            val fits = use.entries.filter { tables.ul[it.key - 1].mimo == code }
            (fits.filter { like(it.key) }.maxByOrNull { it.value } ?: fits.maxByOrNull { it.value })?.let { return it.key }
            val usual = tables.ul[(use.entries.filter { like(it.key) }.maxByOrNull { it.value } ?: use.maxByOrNull { it.value }!!).key - 1]
            // In every file a set's SRS resources match its layers.
            return place(tables.ul, withNumbers(usual.bytes, mapOf(2 to code, 6 to code)))
        }

        /** The set's 1-based number in the table, appended if missing. */
        private fun place(table: MutableList<PerCc>, bytes: ByteArray): Int {
            val at = table.indexOfFirst { it.bytes.contentEquals(bytes) }
            if (at >= 0) return at + 1
            if (table.size >= MAX_PER_CC) throw Problem(Kind.TABLE_FULL)
            table += perCc(bytes)
            return table.size
        }

        /** [message] with the number fields in [values] replaced, the rest unchanged. */
        private fun withNumbers(message: ByteArray, values: Map<Int, Long>): ByteArray = UeCapWire.message {
            val left = HashMap(values)
            for (field in UeCapWire.fields(message)) {
                val value = if (field.wire == 0) left.remove(field.field) else null
                if (value != null) number(field.field, value) else field.copy(message, this)
            }
            for ((field, value) in left.toSortedMap()) number(field, value)
        }
    }
}
