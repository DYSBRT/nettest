package com.efira.app.modem.qc

/** An LTE cell from the modem's acquisition database: recently camped cells, tried first when searching for service. */
data class KnownCell(
    /** PLMNs the cell broadcasts ("262 01"); a shared cell has several. */
    val plmns: List<String>,
    val earfcn: Int,
    val band: Int,
    /** Channel bandwidth in MHz; null if not an LTE bandwidth. */
    val bandwidth: Double?,
    val pci: Int,
    /** The E-UTRAN cell id: eNB × 256 + cell. */
    val eci: Long,
    val tac: Int,
) {
    val enb: Long get() = eci shr 8
    val cell: Int get() = (eci and 0xFF).toInt()
}

object AcqDb {
    const val LTE_PATH = "/nv/reg_files/modem/lte/rrc/csp/acq_db"

    /** The file for a SIM (0-based slot); the second SIM has its own copy. */
    fun ltePath(slot: Int) = if (slot == 0) LTE_PATH else LTE_PATH + "_Subscription01"

    /**
     * Parses the LTE acquisition database, version 4 (seen on a Snapdragon 750G): a 4-byte header (u8 version,
     * u8 count, u16), then [count] records of 44 bytes:
     *   u8 number of PLMNs, 6 × 3-byte PLMN (BCD as on the air), u8, i32 EARFCN, i16 band − 1, i16 width in RBs,
     *   u32 PCI, u32 cell id (eNB × 256 + cell), u32 TAC, u32;
     * then [count] bytes of record indices, most recent first (the current cell first). Other versions are skipped.
     */
    fun parseLte(bytes: ByteArray?): List<KnownCell> {
        if (bytes == null || bytes.size < 4 || bytes[0].toInt() != 4) return emptyList()
        val count = bytes[1].toInt() and 0xFF
        val size = 44
        val records = (0 until count).mapNotNull { index ->
            val start = 4 + index * size
            if (start + size > bytes.size) return@mapNotNull null
            val r = QmiValue(bytes.copyOfRange(start, start + size))
            val n = r.u8()
            val plmns = (0 until 6).map { r.bytes(3) }.take(n.coerceAtMost(6)).mapNotNull(::plmn)
            r.skip(1)
            val earfcn = r.i32()
            val band = r.i16() + 1
            val rbs = r.i16()
            val pci = r.u32().toInt()
            val eci = r.u32()
            val tac = r.u32().toInt()
            if (earfcn <= 0 || rbs <= 0 || pci !in 0..503) return@mapNotNull null
            index to KnownCell(plmns, earfcn, band, widthOf(rbs), pci, eci, tac)
        }.toMap()
        // Most recent first; records missing from the index list follow in file order.
        val orderStart = 4 + count * size
        val order = if (orderStart + count <= bytes.size) (0 until count).map { bytes[orderStart + it].toInt() and 0xFF } else emptyList()
        val valid = order.size == count && order.toSet().size == count && order.all { it < count }
        val sequence = if (valid) order else (0 until count).toList()
        return sequence.mapNotNull { records[it] }.distinctBy { Triple(it.earfcn, it.pci, it.eci) }
    }

    private fun widthOf(rbs: Int): Double? = when (rbs) {
        6 -> 1.4
        15 -> 3.0
        25 -> 5.0
        50 -> 10.0
        75 -> 15.0
        100 -> 20.0
        else -> null
    }

    /** "262 01" from the 3-byte BCD form (0xF for a missing third MNC digit); null for an empty slot. */
    private fun plmn(b: ByteArray): String? {
        val d = intArrayOf(b[0].toInt() and 0x0F, (b[0].toInt() shr 4) and 0x0F, b[1].toInt() and 0x0F, b[2].toInt() and 0x0F, (b[2].toInt() shr 4) and 0x0F, (b[1].toInt() shr 4) and 0x0F)
        if (d.take(3).any { it > 9 } || d[3] > 9 || d[4] > 9) return null
        val mcc = "${d[0]}${d[1]}${d[2]}"
        if (mcc == "000") return null
        val mnc = "${d[3]}${d[4]}" + if (d[5] <= 9) "${d[5]}" else ""
        return "$mcc $mnc"
    }
}
