package com.efira.app.modem.sec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Written combinations built into entries against Shannon g5400c files ([UeCapConfigTest]: a stock LTE file, and
 * shared_modem_platform's log, laid out as an EN-DC / NR CA file with its tables). The files are the reference: a
 * file's combination written out and built again must give the exact bytes the file has for it.
 */
class UeCapBuildTest {
    private fun bytes(name: String): ByteArray = javaClass.getResourceAsStream("/modem/uecap/$name")!!.readBytes()

    private val lte = bytes("lte_1534561764.binarypb")
    private val nr = bytes("uecap_log_file-6700")

    private fun problem(catalog: UeCapBuild.Catalog, text: String): UeCapBuild.Kind? = try {
        catalog.build(UeCapBuild.parse(text))
        null
    } catch (problem: UeCapBuild.Problem) {
        problem.kind
    }

    /** A message without its fields from [from] on: an LTE combination without its carrier fields. */
    private fun upTo(message: ByteArray, from: Int): ByteArray =
        UeCapWire.message { UeCapWire.fields(message).filter { it.field < from }.forEach { it.copy(message, this) } }

    @Test
    fun aCombinationIsReadAsWritten() {
        val bands = UeCapBuild.parse("1A4A-3A4 + n78a4a2, b7C2 N28")
        assertEquals(
            listOf(
                UeCapBuild.Band(1, false, 'A', 4, 'A', 1),
                UeCapBuild.Band(3, false, 'A', 4, null, 1),
                UeCapBuild.Band(78, true, 'A', 4, 'A', 2),
                UeCapBuild.Band(7, false, 'C', 2, null, 1),
                UeCapBuild.Band(28, true, 'A', null, null, 1),
            ),
            bands,
        )
        assertEquals("1A4A-3A4-n78A4A2-7C2-n28A", UeCapBuild.notation(bands))
        assertEquals("1A4A-3C4 n78A4A2, B7", UeCapBuild.tidy("1a4a-3c4 N78a4a2, b7"))
        for ((text, kind) in listOf("" to UeCapBuild.Kind.EMPTY, " - " to UeCapBuild.Kind.EMPTY, "3A44" to UeCapBuild.Kind.SYNTAX, "LTE3" to UeCapBuild.Kind.SYNTAX, "0A" to UeCapBuild.Kind.SYNTAX)) {
            try {
                UeCapBuild.parse(text)
                fail("«$text» was read")
            } catch (problem: UeCapBuild.Problem) {
                assertEquals(text, kind, problem.kind)
            }
        }
    }

    @Test
    fun everyLteCombinationOfTheFileComesOutAsTheFileHasIt() {
        val catalog = UeCapBuild.catalog(lte, lte = true)
        val entries = UeCapEdit.entries(lte, lte = true)
        assertEquals(1034, entries.size)
        for (entry in entries) {
            val made = catalog.build(UeCapBuild.parse(UeCapBuild.notation(entry.combo)))
            assertEquals(entry.combo, made.combo)
            // Bands and bandwidth combination set: the same bytes. The carriers are all of them instead.
            assertTrue(UeCapBuild.notation(entry.combo), upTo(entry.bytes, 3).contentEquals(upTo(made.entry, 3)))
            assertTrue(made.notes.isEmpty())
        }
    }

    @Test
    fun anLteCombinationOfOnesOwnGoesFirstAndIsForEveryCarrier() {
        val catalog = UeCapBuild.catalog(lte, lte = true)
        val entries = UeCapEdit.entries(lte, lte = true)
        // Band 8 with four layers: the file has it with two only, and no such band pair.
        val made = catalog.build(UeCapBuild.parse("8A4A-20A2"))
        assertEquals("8A-20A", made.combo.notation)
        assertEquals(listOf(listOf(4), listOf(2)), made.combo.bands.map { it.dlLayers })
        assertEquals("8A", made.combo.uplink)
        assertEquals(listOf(UeCapBuild.Note(UeCapBuild.NoteKind.LAYERS_ABOVE, "B8", 2), UeCapBuild.Note(UeCapBuild.NoteKind.SET_UNSEEN)), made.notes)
        val fields = UeCapWire.fields(made.entry)
        assertEquals(listOf(1, 1, 2, 3, 4), fields.map { it.field })
        assertEquals(0x80000000L, fields[2].value)
        // All carriers: all 64 of the first field, the second as far as the file's own combinations go.
        assertEquals(-1L, fields[3].value)
        val most = entries.maxOf { entry -> UeCapWire.fields(entry.bytes).first { it.field == 4 }.value }
        assertEquals(java.lang.Long.highestOneBit(most) * 2 - 1, fields[4].value)

        val changed = UeCapEdit.compose(lte, lte = true, remove = setOf(0, 10), add = listOf(UeCapEdit.Addition.entry(made.entry)))
        val back = UeCapEdit.entries(changed, lte = true)
        assertEquals(entries.size - 1, back.size)
        assertEquals(made.combo, back[0].combo)
        assertEquals(entries[1].key, back[1].key)
        // The file's version and last number stay in place.
        assertEquals(UeCapConfig.header(lte)!!.version, UeCapConfig.header(changed)!!.version)
        assertTrue(lte.copyOfRange(lte.size - 6, lte.size).contentEquals(changed.copyOfRange(changed.size - 6, changed.size)))
        // Diffing the changed file against its base gives back the edit.
        val changes = UeCapEdit.changes(entries, back)
        assertEquals(listOf(made.combo), changes.added.map { it.combo })
        assertEquals(setOf(0, 10), changes.removed)
    }

    @Test
    fun whatAnLteFileCannotHoldIsRefused() {
        val catalog = UeCapBuild.catalog(lte, lte = true)
        assertEquals(UeCapBuild.Kind.NR_IN_LTE, problem(catalog, "1A4A-n78A4"))
        assertEquals(UeCapBuild.Kind.FEW_CARRIERS, problem(catalog, "3A4A"))
        assertEquals(UeCapBuild.Kind.NO_UPLINK, problem(catalog, "1A4-3A4"))
        assertEquals(UeCapBuild.Kind.UPLINK_MANY, problem(catalog, "1A4A-3A4A-7A4A"))
        assertEquals(UeCapBuild.Kind.BAND, problem(catalog, "1A4A-99A2"))
        assertEquals(UeCapBuild.Kind.LAYERS, problem(catalog, "1A8A-3A4"))
        assertEquals(UeCapBuild.Kind.UL_LAYERS, problem(catalog, "1A4A2-3A4"))
        assertEquals(UeCapBuild.Kind.UL_CLASS, problem(catalog, "1A4C-3A4"))
        assertEquals(UeCapBuild.Kind.CLASS, problem(catalog, "1G4A-3A4"))
        assertEquals(UeCapBuild.Kind.TOO_MANY_BANDS, problem(catalog, "1A4A-3A4-7A4-8A2-20A2-28A2"))
        // An uplink of the band's two contiguous carriers, as the file has them.
        assertEquals(null, problem(catalog, "3C4C-20A2"))
    }

    @Test
    fun combinationsWithNrComeOutAsTheFileHasThem() {
        val catalog = UeCapBuild.catalog(nr, lte = false)
        val entries = UeCapEdit.entries(nr, lte = false)
        assertEquals(65, entries.size)
        var same = 0
        for (entry in entries) {
            val made = try {
                catalog.build(UeCapBuild.parse(UeCapBuild.notation(entry.combo)))
            } catch (problem: UeCapBuild.Problem) {
                // The one thing in the file not supported here: a module's LTE class C with a one-carrier set.
                assertEquals(UeCapBuild.notation(entry.combo), UeCapBuild.Kind.INTERNAL, problem.kind)
                continue
            }
            assertEquals(entry.combo, made.combo)
            assertTrue(catalog.fits(made.entry))
            if (made.entry.contentEquals(entry.key.bytes)) same++
        }
        // The others are the same bands with another bandwidth, which the notation doesn't express.
        assertTrue("$same of ${entries.size} the very bytes", same >= entries.size * 9 / 10)
    }

    @Test
    fun anNrCombinationOfOnesOwnTakesTheFilesSetsAndGoesFirst() {
        val catalog = UeCapBuild.catalog(nr, lte = false)
        val entries = UeCapEdit.entries(nr, lte = false)
        val before = UeCapConfig.nr(nr)!!

        // EN-DC of the file's bands with an uplink it never has for them: only the combination is new.
        val endc = catalog.build(UeCapBuild.parse("1A4A-3A4-7A4-20A2-n78A4A2"))
        assertEquals("1A-3A-7A-20A-n78A", endc.combo.notation)
        assertEquals("1A-n78A", endc.combo.uplink)
        assertEquals(listOf(2), endc.combo.bands.last().ulLayers)
        assertTrue(catalog.fits(endc.entry))

        // n28 with four layers: the file has it with two, so the band's set with four is added to the table.
        val tables = catalog.tables()
        val wide = catalog.build(UeCapBuild.parse("n28A4A"), tables)
        assertEquals(listOf(listOf(4)), wide.combo.bands.map { it.dlLayers })
        assertEquals(listOf(UeCapBuild.Note(UeCapBuild.NoteKind.LAYERS_ABOVE, "n28", 2)), wide.notes)
        assertEquals(1, tables.addedDl.size)
        assertEquals(0, tables.addedUl.size)
        assertFalse(catalog.fits(wide.entry))

        val add = listOf(UeCapEdit.Addition.written(UeCapBuild.parse("n28A4A")), UeCapEdit.Addition.written(UeCapBuild.parse("1A4A-3A4-7A4-20A2-n78A4A2")))
        val changed = UeCapEdit.compose(nr, lte = false, remove = setOf(3), add = add)
        val after = UeCapConfig.nr(changed)!!
        assertEquals(before.version, after.version)
        assertEquals(before.id, after.id)
        assertEquals(before.size + 1, after.size)
        assertEquals(wide.combo, after.nrca[0])
        assertEquals(endc.combo, after.endc[0])
        // Everything the file had reads as before: the tables kept their positions.
        assertEquals(before.endc.filterIndexed { i, _ -> i != 3 }, after.endc.drop(1))
        assertEquals(before.nrca, after.nrca.drop(1))
        // The last field, the number tied to the file name, is still last.
        assertTrue(nr.copyOfRange(nr.size - 6, nr.size).contentEquals(changed.copyOfRange(changed.size - 6, changed.size)))

        val back = UeCapEdit.entries(changed, lte = false)
        val changes = UeCapEdit.changes(entries, back)
        assertEquals(listOf(wide.combo, endc.combo), changes.added.map { it.combo })
        assertEquals(setOf(3), changes.removed)
        // Saved again from the diff, it is the same file.
        val again = changes.added.map { if (catalog.fits(it.key.bytes)) UeCapEdit.Addition.entry(it) else UeCapEdit.Addition.written(UeCapBuild.bands(it.combo)) }
        assertTrue(UeCapEdit.compose(nr, lte = false, remove = changes.removed, add = again).contentEquals(changed))
    }

    @Test
    fun aCombinationOfTheFileMovesToTheTopAsItIs() {
        val entries = UeCapEdit.entries(nr, lte = false)
        val changed = UeCapEdit.compose(nr, lte = false, remove = setOf(40), add = listOf(UeCapEdit.Addition.entry(entries[40])))
        val back = UeCapEdit.entries(changed, lte = false)
        assertEquals(entries.size, back.size)
        assertEquals(entries[40].key, back[0].key)
        assertEquals(entries[0].key, back[1].key)
        assertEquals(nr.size, changed.size)
        val changes = UeCapEdit.changes(entries, back)
        assertEquals(listOf(entries[40].key), changes.added.map { it.key })
        assertEquals(setOf(40), changes.removed)
        // A group from another file's tables isn't taken as is.
        val other = UeCapEdit.compose(nr, lte = false, remove = emptySet(), add = listOf(UeCapEdit.Addition.written(UeCapBuild.parse("n28A4A"))))
        try {
            UeCapEdit.compose(nr, lte = false, remove = emptySet(), add = listOf(UeCapEdit.Addition.entry(UeCapEdit.entries(other, lte = false)[0])))
            fail("a group pointing at a set the file has not went in")
        } catch (_: IllegalStateException) {
        }
    }

    @Test
    fun whatAnNrFileCannotHoldIsRefused() {
        val catalog = UeCapBuild.catalog(nr, lte = false)
        assertEquals(UeCapBuild.Kind.NO_NR, problem(catalog, "1A4A-3A4"))
        assertEquals(UeCapBuild.Kind.UPLINK_LTE, problem(catalog, "1A4-n78A4A"))
        assertEquals(UeCapBuild.Kind.UPLINK_LTE, problem(catalog, "1A4A-3A4A-n78A4A"))
        assertEquals(UeCapBuild.Kind.UPLINK_NR, problem(catalog, "1A4A-n78A4"))
        assertEquals(UeCapBuild.Kind.NO_UPLINK, problem(catalog, "n3A4-n78A4"))
        assertEquals(UeCapBuild.Kind.MMWAVE, problem(catalog, "n260A2A"))
        assertEquals(UeCapBuild.Kind.BAND, problem(catalog, "n77A4A"))
        assertEquals(UeCapBuild.Kind.BAND, problem(catalog, "17A2A-n78A4A"))
        assertEquals(UeCapBuild.Kind.CLASS, problem(catalog, "n78D4A"))
        assertEquals(UeCapBuild.Kind.UL_CLASS, problem(catalog, "n78C4C"))
        assertEquals(UeCapBuild.Kind.UL_LAYERS, problem(catalog, "1A4A2-n78A4A"))
        assertEquals(UeCapBuild.Kind.LAYERS, problem(catalog, "n78A8A"))
        // LTE and NR in one band, and no such pair in the file to copy the intra-band marks from.
        assertEquals(UeCapBuild.Kind.INTRA, problem(catalog, "3A4A-n3A4A"))
    }
}
