package com.efira.app.modem.qc

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Picks the band combination logs (0xB0CD, 0xB826) out of the raw logs from the diagnostics helper and keeps, per SIM,
 * the lists the modem last wrote. The modem writes them only while building its capabilities (radio on, attach), so
 * they are saved to [dir] and kept until the next time.
 */
class CaComboCatcher(private val dir: File) {
    /**
     * Combination logs per SIM number (1 and 2): those of the current lists, then newer ones. Not capped by count: a
     * list spans packets of 100 combinations (a Snapdragon 8-series writes 5000+ LTE and more EN-DC), so a window of a
     * few dozen would cut off the start of the longest lists.
     */
    private val raws = HashMap<Int, ArrayList<QcLogRaw>>()

    /** The lists built from [raws], by SIM number. */
    private val sets = HashMap<Int, CaComboSet>()

    /** The lists each SIM last wrote, by 0-based slot; loaded from disk on the first call. */
    @Synchronized
    fun known(): Map<Int, CaComboSet> {
        load()
        return bySlot()
    }

    /** Takes a batch of raw logs; returns the new lists by slot, or null if none was a combination log. */
    @Synchronized
    fun on(batch: List<QcLogRaw>): Map<Int, CaComboSet>? {
        val caught = batch.filter { CaCombos.isCombos(it.code) && it.sim in 1..2 }
        if (caught.isEmpty()) return null
        load()
        for ((sim, logs) in caught.groupBy { it.sim }) {
            val list = raws.getOrPut(sim) { ArrayList() }
            list += logs
            val set = CaComboSet.of(list)
            prune(list, set)
            set ?: continue
            sets[sim] = set
            // Only the lists' own logs go to disk.
            runCatching { save(sim, set.raw) }
        }
        return bySlot()
    }

    /** Number of logs kept for a SIM (for tests). */
    @Synchronized
    internal fun kept(sim: Int): Int = raws[sim]?.size ?: 0

    private fun bySlot(): Map<Int, CaComboSet> = sets.mapKeys { (sim, _) -> sim - 1 }

    /**
     * Keeps the logs of the current lists and those of the last [RECENT_MS] (a list still arriving batch by batch);
     * the rest belong to superseded lists. [MAX_BYTES] only guards against a modem that never finishes a list.
     */
    private fun prune(list: ArrayList<QcLogRaw>, set: CaComboSet?) {
        if (list.isEmpty()) return
        val newest = list.maxOf { it.at }
        // QcLogRaw compares by identity; the set holds the list's own log objects.
        val inLists = set?.raw.orEmpty().toHashSet()
        list.retainAll { it in inLists || newest - it.at <= RECENT_MS }
        var bytes = list.sumOf { it.payload.size.toLong() }
        while (bytes > MAX_BYTES && list.size > 1) bytes -= list.removeAt(0).payload.size
    }

    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        for (sim in 1..2) {
            val file = file(sim)
            if (!file.isFile) continue
            val logs = runCatching { read(file, sim) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: continue
            raws[sim] = ArrayList(logs)
            CaComboSet.of(logs)?.let { sets[sim] = it }
        }
    }

    private fun file(sim: Int) = File(dir, "ca_combos_sim$sim.bin")

    private fun save(sim: Int, logs: List<QcLogRaw>) {
        dir.mkdirs()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(logs.size)
            for (log in logs) {
                out.writeLong(log.at)
                out.writeInt(log.code)
                out.writeInt(log.payload.size)
                out.write(log.payload)
            }
        }
        val part = File(dir, file(sim).name + ".part")
        part.writeBytes(bytes.toByteArray())
        if (!part.renameTo(file(sim))) part.delete()
    }

    private fun read(file: File, sim: Int): List<QcLogRaw> = DataInputStream(file.inputStream().buffered()).use { input ->
        if (input.readInt() != MAGIC) return emptyList()
        val count = input.readInt()
        require(count in 0..MAX_LOGS)
        var bytes = 0L
        List(count) { index ->
            val at = input.readLong()
            val code = input.readInt()
            val size = input.readInt()
            require(size in 0..MAX_LOG)
            bytes += size
            require(bytes <= MAX_BYTES)
            val payload = ByteArray(size).also(input::readFully)
            QcLogRaw(index.toLong(), at, sim, code, payload)
        }
    }

    private companion object {
        const val MAGIC = 0x554B4343   // "UKCC"
        const val MAX_LOG = 65_536
        const val MAX_LOGS = 50_000
        const val MAX_BYTES = 32L shl 20
        const val RECENT_MS = 60_000L
    }
}
