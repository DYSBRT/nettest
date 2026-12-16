package com.efira.app.modem.sec

import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.sec.UeCapWire.bytes
import java.io.ByteArrayOutputStream

/**
 * Edits a Shannon modem's combination file ([UeCapConfig]) at the protobuf wire level: every byte the app doesn't
 * touch stays, unknown fields included, as does the file's last number, which belongs to the file name, not its
 * combinations (shared_modem_platform passes a cut-down list under the same number), so nothing needs recomputing.
 * - Removing combinations; in an EN-DC / NR CA file a group left empty goes too.
 * - Adding combinations ([Addition]): whole entries (an LTE combination from any LTE file, since it is
 *   self-contained; an EN-DC / NR CA group from this same file, since its bands point at this file's feature set
 *   tables) or written ones, built by [UeCapBuild]. They go before the file's own: shared_modem_platform keeps the
 *   first 500 with LTE and the first 500 without that match the network's bands, so additions must come first to
 *   count (re-adding a file's combination and removing the original moves it to the top).
 * The result is read back before it is returned ([compose]); a changed file is diffed against its base by the same
 * rule ([changes]).
 */
object UeCapEdit {
    /**
     * One combination of a file: its position ([group]: its group in an NR file, else -1), bytes, meaning, and identity
     * ([key]: an LTE combination's bytes, an NR one's with its group's features; the same key in two files with the
     * same tables is the same combination).
     */
    class Entry(val index: Int, val group: Int, val bytes: ByteArray, val combo: CaCombo, val key: UeCapKey)

    /** A combination to add: [entry] bytes as they go in (an LTE combination, an NR group of one), or [bands]. */
    class Addition private constructor(val entry: ByteArray?, val bands: List<UeCapBuild.Band>?) {
        companion object {
            fun entry(bytes: ByteArray) = Addition(bytes, null)

            /** [entry] as in its file: an LTE combination's bytes, an NR one's with its group's features. */
            fun entry(entry: Entry) = Addition(entry.key.bytes, null)

            fun written(bands: List<UeCapBuild.Band>) = Addition(null, bands)
        }
    }

    /** The combinations of [file] (an LTE file when [lte]) in order; empty if it isn't one. */
    fun entries(file: ByteArray, lte: Boolean): List<Entry> = runCatching { if (lte) lteEntries(file) else nrEntries(file) }.getOrDefault(emptyList())

    /**
     * [file] without the combinations whose [Entry.index] is in [remove], with [add] placed in order before its own
     * (duplicates go in once; per-carrier feature sets the written ones need are added to the tables). Throws
     * [UeCapBuild.Problem] for a combination that can't be built, and [IllegalStateException] if an entry belongs to
     * another file or the result doesn't read back as intended: same fields around the combinations, the kept ones in
     * order, the new ones first.
     */
    fun compose(file: ByteArray, lte: Boolean, remove: Set<Int>, add: List<Addition> = emptyList()): ByteArray {
        val top = UeCapWire.fields(file)
        val list = if (lte) 2 else 3
        val catalog by lazy { UeCapBuild.catalog(file, lte) }
        val tables by lazy { catalog.tables() }
        val added = add.map { addition ->
            addition.bands?.let { catalog.build(it, tables).entry }
                ?: addition.entry!!.also { check(lte || catalog.fits(it)) { "a combination of another file's tables" } }
        }.distinctBy(::UeCapKey)
        val newDl = if (add.any { it.bands != null }) tables.addedDl else emptyList()
        val newUl = if (add.any { it.bands != null }) tables.addedUl else emptyList()
        // New combinations go before the first one; new feature sets after the last of their table.
        fun before(field: Int) = top.indexOfFirst { it.field >= field }.let { if (it < 0) top.size else it }
        fun after(field: Int) = top.indexOfLast { it.field == field && it.wire == 2 }.let { if (it < 0) before(field + 1) else it + 1 }
        val first = before(list)
        val dlAt = after(6)
        val ulAt = after(7)

        val out = ByteArrayOutputStream(file.size + added.sumOf { it.size + 8 })
        var index = 0
        for (i in 0..top.size) {
            if (i == first) added.forEach { out.bytes(list, it) }
            if (i == dlAt) newDl.forEach { out.bytes(6, it) }
            if (i == ulAt) newUl.forEach { out.bytes(7, it) }
            val field = top.getOrNull(i) ?: break
            when {
                lte && field.field == 2 && field.wire == 2 -> {
                    if (index !in remove) field.copy(file, out)
                    index++
                }
                !lte && field.field == 3 && field.wire == 2 -> {
                    // A group: its own fields unchanged, the kept combinations; dropped if none is left.
                    val group = ByteArrayOutputStream(field.to - field.from)
                    var kept = 0
                    var had = 0
                    for (inner in UeCapWire.fields(file, field.from, field.to)) {
                        if (inner.field == 2 && inner.wire == 2) {
                            had++
                            if (index !in remove) {
                                inner.copy(file, group)
                                kept++
                            }
                            index++
                        } else {
                            inner.copy(file, group)
                        }
                    }
                    if (kept > 0 || had == 0) out.bytes(3, group.toByteArray())
                }
                else -> field.copy(file, out)
            }
        }
        val result = out.toByteArray()
        verify(file, result, lte, remove, added.map(::UeCapKey), newDl.size, newUl.size)
        return result
    }

    /** Checks the changed file against its source. */
    private fun verify(file: ByteArray, result: ByteArray, lte: Boolean, remove: Set<Int>, added: List<UeCapKey>, newDl: Int, newUl: Int) {
        val before = entries(file, lte)
        val after = entries(result, lte)
        val meant = added + before.filter { it.index !in remove }.map { it.key }
        check(after.map { it.key } == meant) { "the changed file reads back with ${after.size} combinations, ${meant.size} were meant" }
        check(after.take(added.size).none { it.combo.bands.isEmpty() }) { "a new combination does not read back" }
        // Everything around the combinations must be the same bytes in the same order.
        val list = if (lte) 2 else 3
        fun around(bytes: ByteArray) = UeCapWire.fields(bytes).filter { !(it.field == list && it.wire == 2) }
        val was = around(file)
        val now = around(result)
        fun same(a: UeCapWire.Field, b: UeCapWire.Field) = a.end - a.start == b.end - b.start &&
            (0 until a.end - a.start).all { file[a.start + it] == result[b.start + it] }
        if (lte) {
            check(was.size == now.size && was.indices.all { same(was[it], now[it]) }) { "the fields around the combinations changed" }
        } else {
            // Table sets keep their positions (bands refer to them by number); new ones follow.
            fun rest(fields: List<UeCapWire.Field>) = fields.filter { !(it.wire == 2 && (it.field == 6 || it.field == 7)) }
            fun table(fields: List<UeCapWire.Field>, field: Int) = fields.filter { it.wire == 2 && it.field == field }
            val (restWas, restNow) = rest(was) to rest(now)
            check(restWas.size == restNow.size && restWas.indices.all { same(restWas[it], restNow[it]) }) { "the fields around the combinations changed" }
            for ((field, more) in listOf(6 to newDl, 7 to newUl)) {
                val (tableWas, tableNow) = table(was, field) to table(now, field)
                check(tableNow.size == tableWas.size + more && tableWas.indices.all { same(tableWas[it], tableNow[it]) }) { "the feature set tables changed" }
            }
        }
    }

    /** How a changed file differs from its base: the combinations added and removed. */
    class Changes(val added: List<Entry>, val removed: Set<Int>)

    /**
     * Diffs [ours] against [base]. [ours] is the additions followed by [base]'s kept combinations in order ([compose]):
     * matching from the end, the combinations of [ours] before the first unmatched one are the additions, and [base]'s
     * unmatched ones are the removals.
     */
    fun changes(base: List<Entry>, ours: List<Entry>): Changes {
        val kept = HashSet<Int>()
        var at = base.size - 1
        var first = ours.size
        for (i in ours.indices.reversed()) {
            var found = at
            while (found >= 0 && base[found].key != ours[i].key) found--
            if (found < 0) break
            kept += found
            at = found - 1
            first = i
        }
        return Changes(ours.take(first), base.indices.filter { it !in kept }.toSet())
    }

    private fun lteEntries(file: ByteArray): List<Entry> {
        val out = ArrayList<Entry>()
        for (field in UeCapWire.fields(file)) {
            if (field.field != 2 || field.wire != 2) continue
            val bytes = field.payload(file)
            val combo = UeCapConfig.lte(UeCapWire.wrap(2, bytes))?.combos?.singleOrNull()
            // An unreadable combination keeps its place: counted, with no bands.
            out += Entry(out.size, -1, bytes, combo ?: CaCombo(emptyList()), UeCapKey(bytes))
        }
        return out
    }

    private fun nrEntries(file: ByteArray): List<Entry> {
        val top = UeCapWire.fields(file)
        // What a combination needs to be read alone: the header and the per-carrier feature set tables.
        val tables = UeCapWire.message { for (field in top) if (field.field != 3) field.copy(file, this) }
        val out = ArrayList<Entry>()
        var group = 0
        for (field in top) {
            if (field.field != 3 || field.wire != 2) continue
            val inner = UeCapWire.fields(file, field.from, field.to)
            val common = UeCapWire.message { for (part in inner) if (!(part.field == 2 && part.wire == 2)) part.copy(file, this) }
            for (part in inner) {
                if (part.field != 2 || part.wire != 2) continue
                val bytes = part.payload(file)
                val single = common + UeCapWire.wrap(2, bytes)
                val alone = UeCapConfig.nr(tables + UeCapWire.wrap(3, single))
                val combo = alone?.let { (it.endc + it.nrca).singleOrNull() }
                out += Entry(out.size, group, bytes, combo ?: CaCombo(emptyList()), UeCapKey(single))
            }
            group++
        }
        return out
    }
}
