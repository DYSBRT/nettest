package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * Lists as long as Snapdragon 8-series modems write them (thousands of combinations, 100 per packet), built from
 * CaCombosTest's X52 packets: the catcher must hold all three while they arrive in batches.
 */
class CaComboCatcherTest {
    private fun payload(name: String): ByteArray {
        val hex = javaClass.getResourceAsStream("/modem/combos/$name.hex")!!.bufferedReader().readText().trim()
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** A v40 packet's records in v41 layout (band count, then band, DL class, UL class, DL code, UL code, byte). */
    private fun lte41(bytes: ByteArray): ByteArray {
        val count = (bytes[1].toInt() and 0xFF) or ((bytes[2].toInt() and 0xFF) shl 8)
        val out = java.io.ByteArrayOutputStream()
        out.write(41)
        out.write(count)
        for (index in 0 until count) {
            val bands = (0 until 6).map { slot -> 3 + index * 42 + slot * 7 }.filter { (bytes[it].toInt() and 0xFF) or (bytes[it + 1].toInt() and 0xFF) != 0 }
            out.write(bands.size)
            for (o in bands) for (i in listOf(0, 1, 2, 4, 3, 5, 6)) out.write(bytes[o + i].toInt() and 0xFF)
        }
        return out.toByteArray()
    }

    /** [packets] v41 packets of 100 LTE combinations each, all distinct: packet n's first band is n + 1. */
    private fun lteList(packets: Int): List<ByteArray> = List(packets) { packet ->
        lte41(payload(if (packet % 2 == 0) "lte_1" else "lte_2")).also { it[3] = (packet + 1).toByte(); it[4] = 0 }
    }

    /** An EN-DC list of [packets] packets, each nr_1's records at its offset in the whole list. */
    private fun endcList(packets: Int): List<ByteArray> {
        val first = payload("nr_1")
        val count = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN).getShort(8).toInt()
        return List(packets) { packet ->
            first.copyOf().also {
                val header = ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN)
                header.putShort(4, (packets * count).toShort())
                header.putShort(6, (packet * count).toShort())
            }
        }
    }

    private fun logs(at: Long, lte: List<ByteArray>, nr: List<ByteArray>): List<QcLogRaw> =
        (lte.map { CaCombos.LTE_LOG to it } + nr.map { CaCombos.NR_LOG to it }).mapIndexed { index, (code, bytes) ->
            QcLogRaw(index.toLong(), at + index * 20L, 1, code, bytes)
        }

    private fun CaComboCatcher.feed(logs: List<QcLogRaw>): Map<Int, CaComboSet>? = logs.chunked(10).map { on(it) }.last()

    /** The expected combinations of these packets: each once, however many packets repeat it. */
    private fun shownLte(packets: List<ByteArray>): List<CaCombo> = CaComboSet.tidy(packets.flatMap { CaCombos.lte(it)!!.combos })

    private val endcShown: List<CaCombo> get() = CaComboSet.tidy(CaCombos.nr(payload("nr_1"))!!.combos)

    @Test
    fun longListsAllStayAndComeBackFromDisk() {
        val dir = Files.createTempDirectory("combos").toFile().apply { deleteOnExit() }
        val catcher = CaComboCatcher(dir)
        val set = catcher.feed(logs(1_000L, lteList(55), endcList(80) + payload("nr_3")))!![0]!!
        assertEquals(shownLte(lteList(55)), set.lte)
        assertEquals(endcShown, set.endc)
        assertEquals(emptyList<CaCombo>(), set.nrca)
        // Every packet of the three lists is kept; none is short.
        assertEquals(136, set.raw.size)
        assertEquals(emptyList<CaComboSet.Partial>(), set.partial)

        val again = CaComboCatcher(dir).known()[0]!!
        assertEquals(set.lte, again.lte)
        assertEquals(set.endc, again.endc)
        assertEquals(emptyList<CaCombo>(), again.nrca)
    }

    @Test
    fun theSameListSaidAgainStaysWholeWhileItComes() {
        val catcher = CaComboCatcher(Files.createTempDirectory("combos").toFile().apply { deleteOnExit() })
        catcher.feed(logs(1_000L, lteList(55), endcList(80) + payload("nr_3")))
        // The modem restarts the list 2 s later and has sent half of it so far.
        val half = catcher.feed(logs(4_000L, lteList(55).take(27), emptyList()))!![0]!!
        assertEquals(shownLte(lteList(55)), half.lte)
        assertEquals(endcShown, half.endc)
        assertEquals(136, half.raw.size)
    }

    @Test
    fun aNewerListLeavesNothingOfTheOneBefore() {
        val catcher = CaComboCatcher(Files.createTempDirectory("combos").toFile().apply { deleteOnExit() })
        catcher.feed(logs(1_000L, lteList(55), endcList(80) + payload("nr_3")))
        // Ten minutes later a 3-packet LTE list replaces the old one's 55 logs; EN-DC and NR CA stay.
        val newer = lteList(3).mapIndexed { index, bytes -> bytes.also { it[3] = (100 + index).toByte() } }
        val set = catcher.feed(logs(600_000L, newer, emptyList()))!![0]!!
        assertEquals(shownLte(newer), set.lte)
        assertEquals(endcShown, set.endc)
        assertEquals(3 + 80 + 1, catcher.kept(1))
    }

    /**
     * A list saved by a helper that passed enciphered packets (X105): the LTE list plus the 24 newest
     * enciphered 0xB826 packets. Read back, they do not count as an unsupported version.
     */
    @Test
    fun encipheredPacketsSavedBeforeAreLeftOut() {
        val dir = Files.createTempDirectory("combos").toFile().apply { deleteOnExit() }
        val lte = lteList(3)
        val random = java.util.Random(26)
        // First byte not a valid version (over 63, as in most of them).
        val enciphered = List(24) { ByteArray(4_000).also(random::nextBytes).also { it[0] = 0x98.toByte() } }
        val saved = logs(1_000L, lte, enciphered)
        java.io.DataOutputStream(java.io.File(dir, "ca_combos_sim1.bin").outputStream()).use { out ->
            out.writeInt(0x554B4343)
            out.writeInt(saved.size)
            for (log in saved) {
                out.writeLong(log.at)
                out.writeInt(log.code)
                out.writeInt(log.payload.size)
                out.write(log.payload)
            }
        }
        val set = CaComboCatcher(dir).known()[0]!!
        assertTrue(set.unknown.isEmpty())
        assertEquals(shownLte(lte), set.lte)
        assertTrue(set.raw.none { it.code == CaCombos.NR_LOG })
    }

    @Test
    fun aLogNotReadLeavesTheFileOnceTheListsMadeUpForIt() {
        val dir = Files.createTempDirectory("combos").toFile().apply { deleteOnExit() }
        // All an attach left of the EN-DC list: its second packet, truncated.
        val cut = endcList(3)[1].copyOf(100)
        CaComboCatcher(dir).on(listOf(QcLogRaw(0, 1_000L, 1, CaCombos.NR_LOG, cut)))
        assertEquals(setOf("0xB826 v7"), CaComboCatcher(dir).known()[0]!!.unknown)
        // Days later the whole list arrives: the old packet stops counting and is dropped from the file.
        val catcher = CaComboCatcher(dir)
        val set = catcher.feed(logs(400_000_000L, emptyList(), endcList(3)))!![0]!!
        assertTrue(set.unknown.isEmpty())
        assertEquals(endcShown, set.endc)
        assertEquals(3, catcher.kept(1))
        val again = CaComboCatcher(dir).known()[0]!!
        assertTrue(again.unknown.isEmpty())
        assertEquals(3, again.raw.size)
    }
}
