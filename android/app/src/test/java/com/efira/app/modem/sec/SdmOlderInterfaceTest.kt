package com.efira.app.modem.sec

import com.efira.app.modem.CellRole
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * A Shannon modem with an interface older than the Pixel 9's 9.00: an Exynos 2200 (Shannon 5133, ICD
 * 7.00) on Vodafone.de. NR metrics are from its own logs (levels and channels, no identities), LTE items synthetic as
 * in [SdmDecodeTest]. Each case is also read with the Pixel's version: nothing of the older reading may reach a 9.00
 * modem.
 */
class SdmOlderInterfaceTest {
    /** What the Shannon decoder keeps between readings and packets: each test its own. */
    private val sdm = SdmState()

    private class Out {
        val stream = ByteArrayOutputStream()
        fun u8(v: Int) = apply { stream.write(v and 0xFF) }
        fun u16(v: Int) = apply { u8(v); u8(v shr 8) }
        fun u32(v: Int) = apply { u16(v); u16(v shr 16) }
        fun bytes() = stream.toByteArray()
    }

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun item(bytes: ByteArray, age: Int = 100) = SdmItem(age, bytes)
    private fun metric(number: Int) = SdmRaw.key(0x81, number)

    /** LTE PHY cell info: EARFCN 1300, PCI 99, then a neighbour of each type on its own channel. */
    private fun cellInfo(vararg types: Int): ByteArray {
        val o = Out().u32(26202).u32(0).u32(1300).u16(99).u16(0).u16(-7050).u16(0).u32(9825).u32(600).u8(types.size)
        for ((index, type) in types.withIndex()) o.u8(type).u32(6400 + index).u16(176 + index).u16(0).u16(7600).u32(11000).u32(1700).u16(0)
        return o.bytes()
    }

    /** LTE CA info: the PCell on 1300 / 99 (20 MHz, band 3) and one activated SCell on 6200 / 55 (10 MHz, band 20). */
    private fun caInfo(): ByteArray {
        val o = Out().u8(0).u8(1).u32(1200).u32(300)
        o.u16(99).u32(1300).u8(5).u8(3).u32(19300).u8(5).u8(3).u8(4).u16(-98).u16(-6).u16(-70).u16(18).u8(2).u8(11).u32(1000).u32(300)
        o.u8(1).u8(1).u16(55).u32(6200).u8(3).u8(20).u32(0).u8(0).u8(0).u8(0).u16(-104).u16(-10).u16(-78).u16(6).u8(2).u8(7).u32(200).u32(0).u8(0)
        return o.bytes()
    }

    // The phone's own NR metrics beside LTE during a speed test: the PSCell n3 (SSB 372750, PCI 342) …
    private val best = hex(
        "1f000000030000000eb00500000000005601000012d8ffffbafaffff51010000c0e3ffff0212d8ffff2fd9ffff73d6ffff5bd8ffffb5d6ffffd9faffff8ffaffff6ef8ffff" +
            "73f8ffff35010000fa0100008d000000eb000000bfe3ffff7ae0ffffe9e2ffff3be1ffff",
    )
    // … an SCell n78 (SSB 628800, PCI 83) of index 8 in 35 …
    private val scell = hex("230000000100000008004098090001000000530000004e00000001003fd0ffff99f9ffff34feffff20ddffff50b0ffff50b0ffff50b0ffff50b0ffff")
    // … the primary cell's configuration numbered 43: 20 / 20 MHz, 15 kHz, 354020 up, 373020 down …
    private val config = hex("2b0000001400000014000000010000000f00000003000000e46605001cb10500020000000a000000c8")
    // … and 13: 3138 kbps up, 227485 down, the primary cell's 3138 and 40008, the SCell's 187477 down at 148 + 4 × 8.
    private val mac = hex("0d000000420c00009d780300420c0000489c0000" + "00".repeat(160) + "55dc02")
    private val macBefore = hex("0d000000a00000009b040000a0000000ad030000" + "00".repeat(160) + "ed")

    private fun raw(icd: Int, rat: Int, items: Map<Int, SdmItem>) = SdmRaw(
        at = 1_000L, icd = icd,
        sims = listOf(
            SdmSimRaw(
                slot = 0, subscriptionId = 1, carrier = "Test", known = true,
                items = mapOf(SdmRaw.key(0x01, 0x00) to item(Out().u8(rat).u8(4).u8(5).u32(0).u32(0).bytes())) + items,
            ),
        ),
    )

    private fun sim(raw: SdmRaw) = (SdmDecode.reading(raw, sdm) as Reading.Cells).snapshot.sims.single()

    private fun besideLte(icd: Int) = raw(
        icd, 0x20,
        mapOf(
            SdmRaw.key(0x02, 0x02) to item(cellInfo()),
            SdmRaw.key(0x02, 0x19) to item(caInfo()),
            metric(31) to item(best, age = 4), metric(35) to item(scell, age = 4), metric(43) to item(config, age = 5),
            metric(13) to item(mac, age = 855), SdmRaw.key(0x91, 13) to item(macBefore, age = 1855),
        ),
    )

    @Test
    fun nrBesideLte() {
        val sim = sim(besideLte(icd = 700))
        assertEquals(NetworkMode.NR_NSA, sim.mode)
        val nr = sim.cells.filter { it.rat == Rat.NR }
        assertEquals(listOf(CellRole.SECONDARY, CellRole.SECONDARY), nr.map { it.role })
        // The PSCell: the cell measured on the carrier the modem says is set up, with that carrier's width.
        assertEquals(342, nr[0].pci)
        assertEquals(372750, nr[0].arfcn)
        assertEquals(3, nr[0].band)
        assertEquals(20_000, nr[0].bandwidthKhz)
        assertEquals(-102.22, nr[0].rsrp!!, 1e-6)
        // Its SCell, as 35 lists it.
        assertEquals(83, nr[1].pci)
        assertEquals(628800, nr[1].arfcn)
        assertEquals(78, nr[1].band)

        val carriers = sim.diag!!.nr
        assertEquals(2, carriers.size)
        assertEquals(true, carriers[0].pcell)
        assertEquals(20, carriers[0].bandwidthMhz)
        assertEquals(15, carriers[0].scsKhz)
        assertEquals(373020L, carriers[0].dlArfcn)
        assertEquals(354020L, carriers[0].ulArfcn)
        // Each cell's own rate down, the two adding up to the group's.
        assertEquals(40.008, carriers[0].mbps, 1e-6)
        assertEquals(187.477, carriers[1].mbps, 1e-6)
        assertEquals(227.485, sim.diag!!.nrLayers!!.macDown, 1e-6)
        assertEquals(3.138, carriers[0].ulMbps!!, 1e-6)
    }

    /** The group is up only while its MAC counts: a cell measured alone (a carrier set up earlier) is a neighbour. */
    @Test
    fun noGroupWithoutItsMac() {
        val items = besideLte(icd = 700).sims.single().items - metric(13) - SdmRaw.key(0x91, 13)
        val sim = sim(raw(700, 0x17, items))
        assertEquals(NetworkMode.LTE_CA, sim.mode)
        assertEquals(listOf(CellRole.NEIGHBOUR), sim.cells.filter { it.rat == Rat.NR }.map { it.role })
    }

    /** A 9.00 modem reads its 43 as the cell list and its 13 by the cell marker bytes. */
    @Test
    fun aPixelsVersionReadsAsBefore() {
        val sim = sim(besideLte(icd = 900))
        assertEquals(NetworkMode.LTE_CA, sim.mode)
        assertTrue(sim.diag!!.nr.isEmpty())
        assertFalse(SdmDecode.macCellsApart(900, SdmDecode.Bytes(mac)))
        assertFalse(SdmDecode.primaryConfigAt43(900, SdmDecode.Bytes(config)))
        // An unknown version (the modem hasn't answered yet) reads as the newest.
        assertFalse(SdmDecode.macCellsApart(0, SdmDecode.Bytes(mac)))
        assertFalse(SdmDecode.primaryConfigAt43(0, SdmDecode.Bytes(config)))
    }

    @Test
    fun standalone() {
        // In SA: the same n3 cell as PCell, the n78 cell its SCell of index 1; little traffic.
        val measured = hex(
            "1f000000030000000eb00500000000005601000042d6ffffbefaffff09010000e6e1ffff0242d6ffffebd5ffff21d5ffff0dd4ffffbbd7ffff69fbffff5bf8ffffd2faffff" +
                "08fbffff49020000bcfdffffbc000000e7000000cddfffff3be1ffff75deffffe6e1ffff",
        )
        val second = hex("230000000100000001004098090001000000530000004e000000000035d0fffff7f7ffffaffcffff4adeffff50b0ffff50b0ffff50b0ffff50b0ffff")
        val items = mapOf(
            metric(31) to item(measured, age = 5), metric(35) to item(second, age = 5), metric(43) to item(config, age = 355),
            metric(13) to item(hex("0d000000860000004a000000860000004a"), age = 355),
        )
        val sim = sim(raw(700, 0x21, items))
        assertEquals(NetworkMode.NR_SA, sim.mode)
        val primary = sim.cells.single { it.role == CellRole.PRIMARY }
        assertEquals(342, primary.pci)
        assertEquals(20_000, primary.bandwidthKhz)
        val secondary = sim.cells.single { it.role == CellRole.SECONDARY }
        assertEquals(83, secondary.pci)
        assertEquals(78, secondary.band)
        assertEquals(listOf(20, null), sim.diag!!.nr.map { it.bandwidthMhz })
        assertEquals(15, sim.diag!!.nr[0].scsKhz)

        // The SCell released: 35 lists none, so there is none.
        val alone = sim(raw(700, 0x21, items + (metric(35) to item(hex("23"), age = 5))))
        assertEquals(1, alone.diag!!.nr.size)
        assertNull(alone.cells.firstOrNull { it.role == CellRole.SECONDARY })
    }

    // ── Helper v33 and later: the older interface's metrics and slot records ──
    // The phone's raw stream through the helper (modemd/test/older_slot_test.c), one second of an SA speed test on n3
    // with an SCell n78; the cell identity in the list is synthetic.

    private fun metric2(number: Int) = SdmRaw.key(0x82, number)
    private fun summed(number: Int) = SdmRaw.key(0x83, number)

    private val measuredSa = hex(
        "1f000000030000000eb00500000000005601000042d6ffffbefaffff09010000e6e1ffff0242d6ffffebd5ffff21d5ffff0dd4ffffbbd7ffff69fbffff5bf8ffffd2faffff" +
            "08fbffff49020000bcfdffffbc000000e7000000cddfffff3be1ffff75deffffe6e1ffff",
    )
    private val scellSa = hex("230000000100000001004098090001000000530000004e000000000035d0fffff7f7ffffaffcffff4adeffff50b0ffff50b0ffff50b0ffff50b0ffff")

    /** 0xF1 42, the serving cells: n3 / 342 of 262-02 (NCI 0x12345678, TAC 4660), then n78 / 83 with no NCI. */
    private val cells = hex(
        "2a00000002000000" + "560100000eb00500030002060200020f7856341200000000001234" + "53000000409809004e0002060200020fffffffffffffffff001234",
    )
    /** 0xF2 173, the SCell's configuration: n78, PCI 83, 80 MHz, 30 kHz, 630000. */
    private val scellConfig = hex("ad00000001000000000000004e000000530000005000000000000000010000001e0000000300000000000000f09c09")
    /** 13 of that second: 2740 kbps up, 483726 down; primary cell 2740 and 40328; SCell index 1 443398 down at 152. */
    private val macSa = hex("0d000000b40a00008e610700b40a0000889d0000" + "00".repeat(132) + "06c406")
    /** The helper's sums: downlink total and per carrier, uplink, channel power (marked as from the older layout). */
    private val downSum = hex("e9030000ed0800006ca505006dcc00001800000062000000d80200009b05000000000000ee080000dc110000aa010000c0380700f702")
    private val downByCarrier = hex(
        "e9030000f7020000a4f200004c38000018000000620000007d0200000000000000000000f8020000f0050000f7000000bca2000000000000" +
            "f6050000c8b204002194000000000000000000005b0000009b05000000000000f6050000ec0b0000b3000000049606",
    )
    private val power = hex("e903000009000000ae000000140000000900000009000000010000000000000000000000000000000000000001")

    private fun standaloneItems(list: ByteArray = cells, powerItem: ByteArray = power) = mapOf(
        metric(31) to item(measuredSa, age = 5), metric(35) to item(scellSa, age = 5), metric(43) to item(config, age = 2001),
        metric(42) to item(list, age = 2001), metric2(173) to item(scellConfig, age = 2001), metric2(47) to item(hex("2f00000004"), age = 2001),
        metric(13) to item(macSa, age = 5), summed(1) to item(downSum, age = 0), summed(8) to item(downByCarrier, age = 0), summed(6) to item(powerItem, age = 0),
    )

    @Test
    fun standaloneWithTheOlderInterfacesOwnItems() {
        val sim = sim(raw(700, 0x21, standaloneItems()))
        assertEquals(NetworkMode.NR_SA, sim.mode)
        // The primary cell: the list's first cell, as long as it is the cell measured.
        val primary = sim.cells.single { it.role == CellRole.PRIMARY }
        assertEquals("262", primary.mcc)
        assertEquals("02", primary.mnc)
        assertEquals(4660, primary.tac)
        assertEquals(0x12345678L, primary.cellId)
        // The SCell with its own width.
        val secondary = sim.cells.single { it.role == CellRole.SECONDARY }
        assertEquals(83, secondary.pci)
        assertEquals(80_000, secondary.bandwidthKhz)

        val diag = sim.diag!!
        assertEquals("CONNECTED", diag.nrRrcState)
        val (pcell, scell) = diag.nr
        assertEquals(30, scell.scsKhz)
        assertEquals(630000L, scell.dlArfcn)
        // What the scheduler gave each carrier: 759 assignments of 81.8 RB on n3, 1526 of 201.8 on n78.
        assertEquals(81.8, pcell.rbs!!, 0.05)
        assertEquals(201.8, scell.rbs!!, 0.05)
        assertEquals(41.6, pcell.dlPhyMbps!!, 0.1)
        assertEquals(431.2, scell.dlPhyMbps!!, 0.1)
        assertEquals(32.5, pcell.bler!!, 0.1)
        assertEquals(11.7, scell.bler!!, 0.1)
        assertEquals("256QAM", scell.modulation)
        // And the modem's own count of each cell: 40.3 and 443.4 Mbit/s.
        assertEquals(40.328, pcell.mbps, 1e-6)
        assertEquals(443.398, scell.mbps, 1e-6)
        assertEquals(1.0, pcell.ulPucch!!, 1e-6)
    }

    /** A helper before v33 took the older slot records for a Pixel's: its sums stay unread. */
    @Test
    fun aHelperBeforeLeavesTheSumsAlone() {
        val unmarked = power.copyOf(40)
        val sim = sim(raw(700, 0x21, standaloneItems(powerItem = unmarked)))
        assertEquals(NetworkMode.NR_SA, sim.mode)
        assertNull(sim.diag!!.nr[0].rbs)
        assertNull(sim.diag!!.nr[0].ulPucch)
    }

    /** Right after a primary cell change the list names the new cell with the old one's band and identity: ignored. */
    @Test
    fun aListOfTheCellBeforeIsNotTaken() {
        val stale = hex("2a00000001000000" + "560100000eb005001c0002060200020f7856341200000000001234")
        val sim = sim(raw(700, 0x21, standaloneItems(list = stale)))
        val primary = sim.cells.single { it.role == CellRole.PRIMARY }
        assertNull(primary.cellId)
        assertEquals(3, primary.band)
        // The SCell then comes from 35, as without a list.
        assertEquals(83, sim.cells.single { it.role == CellRole.SECONDARY }.pci)
    }

    /** Beside LTE the list isn't used: it can say "no cells" while a group that replaced another is up. */
    @Test
    fun noCellsInTheListBesideLteIsNotTheGroupGone() {
        val none = hex("2a00000000000000")
        val items = besideLte(icd = 700).sims.single().items + (metric(42) to item(none, age = 3004))
        assertEquals(NetworkMode.NR_NSA, sim(raw(700, 0x20, items)).mode)
    }

    @Test
    fun olderScellConfiguration() {
        // n3 with the PCI's low byte alone: 86 of 342.
        val n3 = SdmDecode.olderScellConfigs(SdmDecode.Bytes(hex("ad000000010000000000000003000000560000001400000000000000010000000f00000003000000000000001cb105"))).single()
        assertTrue(n3.fits(8, 342))
        assertFalse(n3.fits(8, 343))
        assertEquals(20, n3.config.downMhz)
        assertEquals(15, n3.config.scsKhz)
        assertEquals(373020, n3.config.downArfcn)
        // None listed.
        assertTrue(SdmDecode.olderScellConfigs(SdmDecode.Bytes(hex("ad00000000000000"))).isEmpty())
        // A Pixel's configuration goes by the index and the whole PCI.
        val pixel = SdmDecode.ScellConfig(17, 342, n3.config)
        assertTrue(pixel.fits(17, 342))
        assertTrue(pixel.fits(null, 342))
        assertFalse(pixel.fits(18, 342))
        assertFalse(pixel.fits(17, 86))
    }

    @Test
    fun neighbourTypesByVersion() {
        fun rats(icd: Int) = sim(raw(icd, 0x17, mapOf(SdmRaw.key(0x02, 0x02) to item(cellInfo(0, 1, 2, 3, 6)), SdmRaw.key(0x02, 0x19) to item(caInfo()))))
            .cells.filter { it.role == CellRole.NEIGHBOUR }.map { it.rat }
        // Before 7.3 (the Exynos 2200's 7.00): 0 and 2 LTE, 1 WCDMA, 3 GSM.
        assertEquals(listOf(Rat.LTE, Rat.WCDMA, Rat.LTE, Rat.GSM, Rat.NR), rats(700))
        // 7.3 to 9.0: 0 GSM, 1 WCDMA, 2 LTE.
        assertEquals(listOf(Rat.GSM, Rat.WCDMA, Rat.LTE, Rat.NR), rats(703))
        assertEquals(listOf(Rat.GSM, Rat.WCDMA, Rat.LTE, Rat.NR), rats(800))
        // From 9.0 on (a Pixel 9): 0 LTE, 6 NR.
        assertEquals(listOf(Rat.LTE, Rat.NR), rats(900))
    }

    @Test
    fun toldByTheBytesToo() {
        // A 13 in the newer layout (a cell marked as set up, its rates after the mark) reads as is, whatever the
        // version.
        val newer = Out().u32(13).u32(100).u32(5000).u32(100).u32(2000)
        repeat(9) { newer.u8(0) }
        newer.u8(1).u32(0).u32(3000)
        assertFalse(SdmDecode.macCellsApart(700, SdmDecode.Bytes(newer.bytes())))
        assertTrue(SdmDecode.macCellsApart(700, SdmDecode.Bytes(mac)))
        // No cell with a rate: nothing to tell apart or convert.
        assertFalse(SdmDecode.macCellsApart(700, SdmDecode.Bytes(hex("0d000000860000004a000000860000004a"))))

        val flagged = SdmDecode.Bytes(SdmDecode.macAsFlagged(SdmDecode.Bytes(mac)))
        val cells = SdmDecode.macScells(flagged, nsa = true, primaryListed = false)
        assertEquals(listOf(8), cells.map { it.index })
        assertEquals(187.477, cells.single().downMbps, 1e-6)
        assertEquals(0.0, cells.single().upMbps, 1e-6)
        assertEquals(40008, flagged.u32(16))

        // A list of serving cells under 43 (one cell: PCI 342 on 372750, band 3, no PLMN) is no configuration.
        val list = Out().u32(43).u32(1).u32(342).u32(372750).u16(3)
        repeat(6) { list.u8(0x0F) }
        repeat(11) { list.u8(0xFF) }
        assertFalse(SdmDecode.primaryConfigAt43(700, SdmDecode.Bytes(list.bytes())))
        assertTrue(SdmDecode.primaryConfigAt43(700, SdmDecode.Bytes(config)))
    }
}
