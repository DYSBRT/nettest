package com.efira.app.modem.mtk

import com.efira.app.modem.qc.DiagStats
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MtkNr on bodies built from MtkNrLayouts (newest versions): a PCell on n78 and an SCell on n28. */
class MtkNrTest {
    /** A body of [code] in [version]: [values] by field name, and one value per record for repeated fields. */
    private fun body(code: Int, version: Int, values: Map<String, Long>, records: List<Map<String, Long>> = emptyList()): ByteArray {
        val layout = MtkNrLayouts.LAYOUTS.getValue(code).getValue(version)
        val out = ByteArray(1500)
        out[0] = version.toByte()
        fun put(bit: Int, width: Int, value: Long) {
            for (i in 0 until width) {
                val at = bit + i
                if ((value shr i) and 1L == 1L) out[at / 8] = (out[at / 8].toInt() or (1 shl (at % 8))).toByte()
            }
        }
        for ((name, value) in values) layout.fields[name]?.let { put(it.bit, it.width, value) }
        layout.count?.let { put(it.bit, it.width, records.size.toLong()) }
        records.forEachIndexed { k, record ->
            for ((name, value) in record) layout.fields[name]?.let { put(it.bit + k * layout.stride, it.width, value) }
        }
        return out
    }

    /** A record as the helper stores it: type 0x11, logcode at byte 6, body from byte 20. */
    private fun raw(code: Int, body: ByteArray): ByteArray {
        val head = ByteArray(20)
        head[0] = 0x11
        head[6] = (code and 0xFF).toByte()
        head[7] = (code shr 8).toByte()
        return head + body
    }

    private fun twos(value: Int, width: Int): Long = (value.toLong() and ((1L shl width) - 1))

    @Test
    fun carriersOfAPrimaryCellAndAnScell() {
        val serving = MtkNrLayouts.SERVING
        val records = listOf(
            MtkNr.record(300, raw(serving, body(serving, 6, mapOf("PCI" to 512, "Carrier type" to 0, "SSB_SCS" to 1, "NARFCN" to 641760, "Band" to 78), listOf(
                // Two beams: the second is serving, though the first is stronger.
                mapOf("SSB Index" to 3, "Serving Beam Flag" to 0, "RSRP" to twos(-80, 16), "RSRQ" to twos(-10, 8), "SINR" to twos(20, 8)),
                mapOf("SSB Index" to 5, "Serving Beam Flag" to 1, "RSRP" to twos(-90, 16), "RSRP RX0" to twos(-91, 16), "RSRP RX1" to twos(-93, 16),
                    "RSRQ" to twos(-11, 8), "SINR" to twos(12, 8), "SINR RX0" to twos(11, 8), "SINR RX1" to twos(9, 8)),
            ))))!!,
            MtkNr.record(400, raw(serving, body(serving, 6, mapOf("PCI" to 99, "Carrier type" to 1, "SSB_SCS" to 0, "NARFCN" to 154570, "Band" to 28), listOf(
                mapOf("SSB Index" to 0, "Serving Beam Flag" to 1, "RSRP" to twos(-100, 16), "RSRQ" to twos(-12, 8), "SINR" to twos(5, 8)),
            ))))!!,
            // DCI Stats maps each carrier index to a cell.
            MtkNr.record(200, raw(MtkNrLayouts.DCI, body(MtkNrLayouts.DCI, 10, mapOf("Cell Index" to 0, "Physical Cell ID" to 512, "NARFCN" to 641760,
                "Num of DCI 1_1" to 1500, "Num of DCI 0_1" to 400,
                // Mean RBs per grant, and per slot (empty slots included), which is not used.
                "DL Modulation Order" to 3, "DL Rb Num" to 245, "Avg DL Rb Num" to 180, "Avg DL MCS Index" to 24, "Avg DL Layers" to 3, "UL Rb Num" to 60, "Avg UL Rb Num" to 12,
                "Avg UL MCS Index" to 15, "UL Modulation Order" to 3))))!!,
            MtkNr.record(200, raw(MtkNrLayouts.DCI, body(MtkNrLayouts.DCI, 10, mapOf("Cell Index" to 1, "Physical Cell ID" to 99, "NARFCN" to 154570,
                "Num of DCI 1_1" to 200, "DL Modulation Order" to 2, "DL Rb Num" to 50, "Avg DL MCS Index" to 17, "Avg DL Layers" to 1))))!!,
            MtkNr.record(100, raw(MtkNrLayouts.PDSCH, body(MtkNrLayouts.PDSCH, 13, mapOf("Carrier Index" to 0, "DL BLER" to 10,
                "MIMO PDSCH Throughput0" to 37_500, "MIMO PDSCH Throughput1" to 12_500, "DL TB0 Size" to 28_000, "DL TB1 Size" to 9_000, "Total DL Assign Num" to 1500))))!!,
            MtkNr.record(100, raw(MtkNrLayouts.PDSCH, body(MtkNrLayouts.PDSCH, 13, mapOf("Carrier Index" to 1, "DL BLER" to 5, "MIMO PDSCH Throughput0" to 5_000))))!!,
            MtkNr.record(100, raw(MtkNrLayouts.CSI, body(MtkNrLayouts.CSI, 7, emptyMap(), listOf(
                mapOf("Carrier Index" to 0, "WB CQI0 Valid" to 1, "WB CQI0 Value" to 13, "RI Valid" to 1, "RI Value" to 3),
                mapOf("Carrier Index" to 1, "WB CQI0 Valid" to 1, "WB CQI0 Value" to 9, "RI Valid" to 0, "RI Value" to 1),
            ))))!!,
            MtkNr.record(100, raw(MtkNrLayouts.UL, body(MtkNrLayouts.UL, 14, mapOf("Carrier Index" to 0, "UL BLER" to 8, "UL throughput" to 3_125, "Total UL Assignment num" to 400))))!!,
            // Too old to count as current.
            MtkNr.record(5_000, raw(MtkNrLayouts.PDSCH, body(MtkNrLayouts.PDSCH, 13, mapOf("Carrier Index" to 0, "MIMO PDSCH Throughput0" to 1))))!!,
        )
        val json = MtkNr.statistics(records)!!
        val stats = DiagStats.parse(JSONObject(json.toString()))
        assertEquals(2, stats.nr.size)
        val p = stats.nr[0]
        assertEquals(true, p.pcell)
        assertEquals(512, p.pci)
        assertEquals(641760L, p.arfcn)
        assertEquals(78, p.band)
        assertEquals(30, p.scsKhz)
        // The serving beam's levels, not the strongest one's.
        assertEquals(5, p.ssb)
        assertEquals(-90.0, p.rsrp!!, 0.0)
        assertEquals(-11.0, p.rsrq!!, 0.0)
        assertEquals(12.0, p.sinr!!, 0.0)
        assertEquals(listOf(-91.0, -93.0), p.rsrpRx)
        assertEquals(13, p.cqi)
        assertEquals(4, p.ri)
        // The rate counts passed blocks; all scheduled ones: 37 000 bytes × 1500.
        assertEquals(444.0, p.dlPhyMbps!!, 1e-9)
        assertEquals(400.0, p.dlMacMbps!!, 1e-9)
        assertEquals(10.0, p.bler!!, 0.0)
        assertEquals(245.0, p.rbs!!, 0.0)
        assertEquals(24.0, p.mcs!!, 0.0)
        assertEquals(4.0, p.layers!!, 0.0)
        assertEquals("256QAM", p.modulation)
        // 25 Mbit/s passed at 8 % BLER.
        assertEquals(25 / 0.92, p.ulMbps!!, 1e-9)
        assertEquals(25.0, p.ulMacMbps!!, 1e-9)
        assertEquals(8.0, p.ulBler!!, 0.0)
        assertEquals(60.0, p.ulRbs!!, 0.0)
        assertEquals("64QAM", p.ulModulation)
        assertEquals(1500.0, p.dlGrants!!, 0.0)
        val s = stats.nr[1]
        assertEquals(false, s.pcell)
        assertEquals(99, s.pci)
        assertEquals(28, s.band)
        assertEquals(-100.0, s.rsrp!!, 0.0)
        assertEquals(9, s.cqi)
        // Its RI is flagged invalid.
        assertNull(s.ri)
        assertEquals(40.0, s.dlMacMbps!!, 1e-9)
        assertEquals(40 / 0.95, s.dlPhyMbps!!, 1e-9)
        assertEquals(2.0, s.layers!!, 0.0)
        assertTrue(stats.nrRatesByCarrier)
    }

    @Test
    fun recordsOfOtherKindsOrVersionsGiveNothing() {
        assertNull(MtkNr.record(0, byteArrayOf(0x15, 0, 0, 0, 0, 0, 1, 0x90.toByte())))
        // A version without a known layout.
        val unknown = ByteArray(200).also { it[0] = 99 }
        assertNull(MtkNr.serving(unknown))
        assertNull(MtkNr.statistics(listOf(MtkNr.Record(MtkNrLayouts.SERVING, 0, unknown))))
    }
}
