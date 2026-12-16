package com.efira.app.modem.sec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Combination files built field by field in the Pixel 9 layout (UeCapConfig), edited and read back. */
class UeCapEditTest {
    private fun varint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v >= 0x80) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun number(field: Int, value: Long) = ByteArrayOutputStream().also { varint(it, field.toLong() shl 3); varint(it, value) }.toByteArray()

    private fun message(field: Int, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { acc, part -> acc + part }
        return ByteArrayOutputStream().also { varint(it, (field.toLong() shl 3) or 2); varint(it, body.size.toLong()); it.write(body) }.toByteArray()
    }

    /** An LTE band: class A, four layers down, one up when [up]. */
    private fun lteBand(band: Int, up: Boolean) = message(1, number(1, band.toLong()), number(2, 0x8001), number(3, if (up) 0x8000 else 0))

    private fun lteCombo(vararg bands: Int) =
        message(2, *(bands.mapIndexed { i, b -> lteBand(b, i == 0) } + listOf(number(2, 0x80000000), number(3, 0xFFFF0001), number(4, 0xFFFFF))).toTypedArray())

    private val lte = number(1, 676705201) + lteCombo(1, 3) + lteCombo(1, 7) + lteCombo(3, 7, 20) + number(3, 4082165014)

    @Test
    fun lteCombinationsGoAndCome() {
        val entries = UeCapEdit.entries(lte, lte = true)
        assertEquals(listOf("1A4+3A4", "1A4+7A4", "3A4+7A4+20A4"), entries.map { e -> e.combo.bands.joinToString("+") { "${it.band}${it.dlClass}${it.dlLayers.first()}" } })
        val other = number(1, 1) + lteCombo(20, 28) + lteCombo(8, 20)
        val add = UeCapEdit.entries(other, lte = true).map { UeCapEdit.Addition.entry(it) }
        val changed = UeCapEdit.compose(lte, lte = true, remove = setOf(1), add = add)
        val back = UeCapEdit.entries(changed, lte = true)
        // Additions come first: the modem side counts combinations from the top of the file.
        assertEquals(listOf(listOf(20, 28), listOf(8, 20), listOf(1, 3), listOf(3, 7, 20)), back.map { e -> e.combo.bands.map { it.band } })
        // The fields around the combinations stay where they were.
        assertEquals(UeCapConfig.header(changed)?.version, 676705201L)
        assertTrue(changed.copyOfRange(changed.size - 6, changed.size).contentEquals(number(3, 4082165014)))
        // No changes: the same bytes.
        assertTrue(UeCapEdit.compose(lte, lte = true, remove = emptySet()).contentEquals(lte))
        // A combination is the same in any LTE file; a duplicate goes in once.
        assertEquals(entries[0].key, UeCapEdit.entries(number(1, 5) + lteCombo(1, 3), lte = true)[0].key)
        assertEquals(4, UeCapEdit.entries(UeCapEdit.compose(lte, lte = true, remove = emptySet(), add = listOf(add[0], add[0])), lte = true).size)
    }

    /** An NR file: version, carrier, groups of one combination each, the downlink and uplink feature set tables. */
    private fun nrComponent(band: Int, dl: Int, ul: Int, perCc: Int) =
        message(1, number(1, band.toLong()), number(2, dl.toLong()), number(3, ul.toLong()), number(6, perCc.toLong()), number(7, perCc.toLong()))

    private fun group(vararg components: ByteArray) = message(3, message(1, number(1, 0)), message(2, *components))

    private val perCc = message(6, number(1, 2), number(2, 2), number(3, 100), number(4, 2)) + message(7, number(1, 2), number(2, 1), number(3, 100), number(4, 1))

    private val nr = number(1, 42) + number(2, 7) +
        group(nrComponent(10078, 1, 1, 1)) + group(nrComponent(3, 1, 1, 0), nrComponent(10078, 1, 0, 1)) + group(nrComponent(10028, 1, 1, 1), nrComponent(10078, 1, 0, 1)) +
        perCc + number(9, 1)

    @Test
    fun nrCombinationsGoWithTheirEmptyGroups() {
        val entries = UeCapEdit.entries(nr, lte = false)
        assertEquals(3, entries.size)
        assertEquals(listOf(listOf(78), listOf(3, 78), listOf(28, 78)), entries.map { e -> e.combo.bands.map { it.band } })
        assertEquals(listOf(false, true, false), entries.map { e -> e.combo.bands.any { !it.nr } })
        val changed = UeCapEdit.compose(nr, lte = false, remove = setOf(0, 2))
        val file = UeCapConfig.nr(changed)!!
        assertEquals(1, file.endc.size)
        assertEquals(0, file.nrca.size)
        assertEquals(7L, file.id)
        assertEquals(42L, file.version)
    }
}
