package com.efira.app.modem.sec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shannon g5400c files with no SIM or network data in them: an excerpt of shared_modem_platform's log of what it last
 * passed the modem (uecap_log_file-6700: its first 65 groups, the feature set tables whole), a stock LTE file
 * (lte_1534561764) and a carrier map (one entry).
 */
class UeCapConfigTest {
    private fun bytes(name: String): ByteArray = javaClass.getResourceAsStream("/modem/uecap/$name")!!.readBytes()

    @Test
    fun aFileNumberIsTheCarrierHashTimesThePhonesOwn() {
        assertEquals(65395344L, UeCapConfig.carrierHash("DT_DE"))
        assertEquals(2657311363L, UeCapConfig.carrierHash("PLATFORM"))
        // Long names overflow 64 bits: the remainder is taken at every step.
        assertEquals(3976609157L, UeCapConfig.carrierHash("GOOGLE_COMCAST_"))
        assertEquals(4281104437L, UeCapConfig.variant("PLATFORM_11376227466629817631.binarypb"))
        assertEquals(4281104437L, UeCapConfig.variant("DT_DE_279964297357541328.binarypb"))
        assertEquals("PLATFORM", UeCapConfig.carrierOf("PLATFORM_11376227466629817631.binarypb"))
        assertEquals("lte", UeCapConfig.carrierOf("lte_2160127815.binarypb"))
        assertNull(UeCapConfig.variant("lte_2160127815.binarypb"))
    }

    @Test
    fun exynos5300FilesServeTheWholeSeries() {
        // Names in /vendor/firmware/uecapconfig of a Pixel 7 / 8 firmware (Android 15): no number, no LTE file, no map.
        val series = listOf("1_1_DE.binarypb", "3_UK.binarypb", "EU_COMMON1.binarypb", "IN_GEN2.binarypb", "TMO.binarypb", "WILDCARD.binarypb")
        assertTrue(UeCapConfig.perSeries(series))
        assertTrue(series.all { UeCapConfig.carrierOf(it) == null })
        // An Exynos 5400's are per phone: numbered, beside an LTE file (Pixel 9, Android 15), even where some are named
        // by hardware instead.
        assertFalse(UeCapConfig.perSeries(listOf("1_1_DE_CM4_MMW.binarypb", "3_UK_TK4_SUB6.binarypb", "lte_400907661.binarypb", "PLATFORM_11376227466629817631.binarypb", "TMO_12887957602830.binarypb")))
        assertFalse(UeCapConfig.perSeries(listOf("ap_plmn_mapping.binarypb", "PLATFORM_11376227466629817631.binarypb")))
        // Nothing listed, or nothing that is a combination file: not for this to decide.
        assertFalse(UeCapConfig.perSeries(emptyList()))
        assertFalse(UeCapConfig.perSeries(listOf("README")))
    }

    @Test
    fun theHeaderIsReadFromTheFirstBytes() {
        val header = UeCapConfig.header(bytes("uecap_log_file-6700").copyOf(32))!!
        assertEquals(676705201L, header.version)
        assertEquals(0L, header.id)
        val lte = UeCapConfig.header(bytes("lte_1534561764.binarypb").copyOf(32))!!
        assertEquals(982871170L, lte.version)
        assertNull(lte.id)
    }

    @Test
    fun theCarrierMapNamesCarrierNumbers() {
        assertEquals(mapOf(66L to "TEST_FIELD_NA"), UeCapConfig.carrierNames(bytes("ap_plmn_mapping_one.binarypb")))
    }

    @Test
    fun theLogSplitsIntoEnDcAndNrCa() {
        val log = UeCapConfig.nr(bytes("uecap_log_file-6700"))!!
        assertEquals(676705201L, log.version)
        assertEquals(0L, log.id)
        assertEquals(49, log.endc.size)
        assertEquals(16, log.nrca.size)
        assertEquals(65, log.keys.size)

        val first = log.endc[0]
        assertEquals("1A-7A-20A-32A-n3A-n28A-n78A", first.notation)
        assertEquals(listOf(listOf(4), listOf(4), listOf(2), listOf(4), listOf(4), listOf(2), listOf(4)), first.bands.map { it.dlLayers })
        assertEquals("20A-n28A", first.uplink)
        assertEquals(listOf(1, 1), first.bands.filter { it.ulClass != null }.flatMap { it.ulLayers })
        assertEquals("7A-n28A", log.endc[1].uplink)
        assertEquals(24, log.endc.maxOf { it.dlStreams })

        assertEquals("n3A", log.nrca[0].notation)
        assertEquals(listOf(4), log.nrca[0].bands[0].dlLayers)
        assertEquals(listOf(1), log.nrca[0].bands[0].ulLayers)
        // The same band again with two uplink layers (UL MIMO).
        assertEquals(listOf(2), log.nrca[1].bands[0].ulLayers)
        assertEquals("n28A", log.nrca[2].notation)
        assertEquals(listOf(2), log.nrca[2].bands[0].dlLayers)
    }

    @Test
    fun anLteFileGivesEachBandItsClassAndLayers() {
        val file = UeCapConfig.lte(bytes("lte_1534561764.binarypb"))!!
        assertEquals(982871170L, file.version)
        assertEquals(1034, file.combos.size)
        val first = file.combos[0]
        assertEquals("1A-3A", first.notation)
        assertEquals(listOf(listOf(2), listOf(4)), first.bands.map { it.dlLayers })
        assertEquals("3A", first.uplink)
        assertEquals("7A-7A-8A", file.combos[500].notation)
        assertEquals(listOf(listOf(4), listOf(4), listOf(2)), file.combos[500].bands.map { it.dlLayers })
        assertEquals(6, file.combos.maxOf { it.dlCarriers })
        assertEquals(16, file.combos.maxOf { it.dlStreams })
    }

    @Test
    fun anLteBandOfClassCHasTwoCarriers() {
        // One combination: band 3, class C (bit 0x20), four layers; band 20, class A, two layers, uplink A one layer.
        val band3 = proto(1, 3) + proto(2, 0x2001) + proto(3, 0)
        val band20 = proto(1, 20) + proto(2, 0x8000) + proto(3, 0x8000)
        val combo = message(1, band3) + message(1, band20) + proto(2, 0x80000000)
        val file = UeCapConfig.lte(proto(1, 7) + message(2, combo) + proto(3, 5))!!
        val bands = file.combos.single().bands
        assertEquals('C', bands[0].dlClass)
        assertEquals(listOf(4, 4), bands[0].dlLayers)
        assertNull(bands[0].ulClass)
        assertEquals('A', bands[1].ulClass)
        assertEquals(listOf(1), bands[1].ulLayers)
        assertEquals("3C-20A", file.combos.single().notation)
    }

    @Test
    fun anEnDcLteBandTakesItsMimoForEachCarrierOfItsClass() {
        // 3C with the one-carrier feature set (id 1, four layers), as a module's file has it, beside n78A of the
        // first per-carrier set (30 kHz, four layers, 100 MHz, 256QAM) with uplink of the second (one layer).
        val band3 = proto(1, 3) + proto(2, 3) + proto(3, 0) + proto(4, 1) + proto(5, 0) + message(6, byteArrayOf(0))
        val n78 = proto(1, 10078) + proto(2, 1) + proto(3, 1) + proto(4, 1) + proto(5, 1) + message(6, byteArrayOf(1)) + message(7, byteArrayOf(1))
        val group = message(1, proto(1, 0)) + message(2, message(1, band3) + message(1, n78) + proto(2, 0))
        val down = message(6, proto(1, 2) + proto(2, 2) + proto(3, 100) + proto(4, 2) + proto(5, 1))
        val up = message(7, proto(1, 2) + proto(2, 1) + proto(3, 100) + proto(4, 2) + proto(5, 1) + proto(6, 1))
        val file = UeCapConfig.nr(proto(1, 9) + proto(2, 0) + message(3, group) + down + up)!!
        val combo = file.endc.single()
        assertEquals("3C-n78A", combo.notation)
        assertEquals(listOf(4, 4), combo.bands[0].dlLayers)
        assertEquals(listOf(4), combo.bands[1].dlLayers)
        assertEquals("n78A", combo.uplink)
        assertEquals(listOf(1), combo.bands[1].ulLayers)
        assertEquals(12, combo.dlStreams)
    }

    @Test
    fun anExynos5300CombinationNamesTheHardwareVariantsItIsFor() {
        // n78A for variants 0 and 3 (mask 0b1001), n1A for variant 1, 1A-n78A (EN-DC) for variant 3.
        val n78 = proto(1, 10078) + proto(2, 1) + proto(3, 1) + proto(4, 1) + proto(5, 1) + message(6, byteArrayOf(1)) + message(7, byteArrayOf(1))
        val n1 = proto(1, 10001) + proto(2, 1) + proto(3, 1) + proto(4, 1) + proto(5, 1) + message(6, byteArrayOf(1)) + message(7, byteArrayOf(1))
        val band1 = proto(1, 1) + proto(2, 1) + proto(3, 1) + proto(4, 2) + proto(5, 2) + message(6, byteArrayOf(0))
        val group = message(1, proto(1, 0)) + message(2, message(1, n78) + proto(2, 0b1001)) + message(2, message(1, n1) + proto(2, 0b10)) +
            message(2, message(1, band1) + message(1, n78) + proto(2, 0b1000))
        val down = message(6, proto(1, 2) + proto(2, 2) + proto(3, 100) + proto(4, 2))
        val up = message(7, proto(1, 2) + proto(2, 1) + proto(3, 100) + proto(4, 2))
        val file = UeCapConfig.nr(proto(1, 9) + proto(2, 16) + message(3, group) + down + up)!!
        assertEquals(listOf(0b1001L, 0b10L), file.nrcaVariants)
        assertEquals(listOf(0b1000L), file.endcVariants)
        val (endc3, nrca3) = file.variant(3)
        assertEquals(listOf("1A-n78A"), endc3.map { it.notation })
        assertEquals(listOf("n78A"), nrca3.map { it.notation })
        val (endc1, nrca1) = file.variant(1)
        assertTrue(endc1.isEmpty())
        assertEquals(listOf("n1A"), nrca1.map { it.notation })
        // An Exynos 5400 file names none: no variant's.
        assertEquals(listOf(0L), UeCapConfig.nr(proto(1, 9) + proto(2, 0) + message(3, message(1, proto(1, 0)) + message(2, message(1, n78) + proto(2, 0))) + down + up)!!.nrcaVariants)
    }

    @Test
    fun theFileInUseHoldsEveryLoggedCombination() {
        val log = UeCapConfig.nr(bytes("uecap_log_file-6700"))!!
        val whole = UeCapConfig.NrFile(log.version, 0, log.endc, log.nrca, log.keys + "extra")
        val part = UeCapConfig.NrFile(log.version, 0, log.endc, log.nrca, log.keys - log.keys.first())
        val otherCarrier = UeCapConfig.NrFile(log.version, 25, log.endc, log.nrca, log.keys)
        assertEquals("whole", UeCapConfig.holding(log, listOf("part" to part, "whole" to whole, "other" to otherCarrier)))
        assertNull(UeCapConfig.holding(log, listOf("part" to part, "other" to otherCarrier)))
        // An LTE file is not read as a carrier file, nor the other way round.
        assertNull(UeCapConfig.nr(bytes("lte_1534561764.binarypb")))
        assertNull(UeCapConfig.lte(bytes("uecap_log_file-6700")))
    }

    private fun varint(value: Long): ByteArray {
        val out = ArrayList<Byte>()
        var v = value
        while (true) {
            val b = (v and 0x7F).toInt()
            v = v ushr 7
            if (v == 0L) {
                out += b.toByte()
                return out.toByteArray()
            }
            out += (b or 0x80).toByte()
        }
    }

    private fun proto(field: Int, value: Long): ByteArray = varint((field shl 3).toLong()) + varint(value)

    private fun proto(field: Int, value: Int): ByteArray = proto(field, value.toLong())

    private fun message(field: Int, body: ByteArray): ByteArray = varint(((field shl 3) or 2).toLong()) + varint(body.size.toLong()) + body
}
