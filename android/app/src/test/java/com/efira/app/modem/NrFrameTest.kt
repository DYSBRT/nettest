package com.efira.app.modem

import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.mtk.MtkSignal
import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import com.efira.app.modem.qc.QcLogRaw
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NR serving-cell frame structure from a Pixel 9's real messages (vodafone.de SA): the n28 PCell's MIB and SIB1, the
 * reconfiguration adding n3 and n78 SCells, and one changing them. SSB offset 6; n78 pattern 2.5 ms, 3 / 1, 10 / 2.
 */
class NrFrameTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun message(name: String, channel: String, hex: String, pci: Int? = null) =
        L3Message(1, 0, 1, L3Layer.NR_RRC, false, channel, name, null, pci, null, hex(hex), "$channel-Message")

    private val mib = message("MIB", "BCCH-BCH", "6c6855c0")
    private val sib1 = message(
        "SIB1", "BCCH-DL-SCH",
        "7c80160209310080303e401a05034f00804c30010806086a45040d8068000019b1b648afc29dc1004000088a0dc8075a00004450004020d821140bc652b924762d" +
            "0f84388037881b08d46000000cf571b648b404c11633351b69c00de271893712a6c05f06a19b2105394dcc5000000000000000000000000000000000000" +
            "00000000000000000000000000000",
    )
    private val added = message(
        "RRC Reconfiguration", "DL-DCCH",
        javaClass.getResourceAsStream("/modem/frame/vodafone_sa_scells_reconfiguration.hex")!!.bufferedReader().readText().trim(),
    )
    private val changed = message("RRC Reconfiguration", "DL-DCCH", "020c0060200804022024890070700000")

    @Test
    fun anFddPcellWithATddScell() {
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(mib))
        assertTrue(tracker.on(sib1))
        var frame = tracker.snapshot().getValue(0)
        assertEquals(6, frame.ssbOffset)
        assertEquals(NrDuplexing(28, emptyList(), widthMhz = 10, pMax = 23), frame.pcell)

        assertTrue(tracker.on(added))
        frame = tracker.snapshot().getValue(0)
        assertEquals(NrDuplexing(3, emptyList(), widthMhz = 25, pci = 586, ssbArfcn = 372_750, uplink = false), frame.scells[1])
        assertEquals(NrDuplexing(78, listOf(TddPattern(2.5, 3, 10, 1, 2)), widthMhz = 80, pci = 386, ssbArfcn = 631_968, uplink = false), frame.scells[2])
        // No handover: the PCell and its MIB stay.
        assertEquals(6, frame.ssbOffset)
        assertEquals(28, frame.pcell?.band)
        assertEquals(23, frame.groupPMax)

        // SCells changed without their common part keep it.
        assertFalse(tracker.on(changed))

        assertTrue(tracker.on(L3Message(2, 0, 1, L3Layer.NR_RRC, false, "DL-DCCH", "RRC Release", null, null, null, ByteArray(0))))
        frame = tracker.snapshot().getValue(0)
        assertTrue(frame.scells.isEmpty())
        assertEquals(6, frame.ssbOffset)
        assertNull(frame.groupPMax)
    }

    /**
     * p-NR-FR1 is Need R: vodafone.de's handover to n78 carries a physicalCellGroupConfig without it,
     * lifting the 23 dBm an earlier SCell addition set. Cells keep their own p-Max: 26 dBm on the n78 PCell,
     * 23 on whichever SCell has the uplink, none on the other.
     */
    @Test
    fun powerLimitsOfTheGroupAndItsCells() {
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(added))
        assertEquals(23, tracker.snapshot().getValue(0).groupPMax)
        assertTrue(tracker.on(message("RRC Reconfiguration", "DL-DCCH", resource("vodafone_sa_uplink_n28"), pci = 668)))
        var frame = tracker.snapshot().getValue(0)
        assertNull(frame.groupPMax)
        assertEquals(26, frame.pcell?.pMax)
        assertEquals(mapOf(1 to null, 2 to 23), frame.scells.mapValues { (_, cell) -> cell.pMax })
        assertTrue(tracker.on(message("RRC Reconfiguration", "DL-DCCH", resource("vodafone_sa_uplink_n3"), pci = 625)))
        frame = tracker.snapshot().getValue(0)
        assertEquals(mapOf(1 to 23, 2 to null), frame.scells.mapValues { (_, cell) -> cell.pMax })
        assertEquals(26, frame.pcell?.pMax)
    }

    /**
     * vodafone.de SA on an SM8975, real messages: a handover to the n78 PCell (PCI 625) re-adds the n3 (PCI
     * 598) and n28 (PCI 668) SCells with the uplink on n28; four seconds later a reconfiguration releases both and adds
     * them again with the uplink on n3.
     */
    @Test
    fun theUplinkMovesBetweenScells() {
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(message("RRC Reconfiguration", "DL-DCCH", resource("vodafone_sa_uplink_n28"), pci = 668)))
        var frame = tracker.snapshot().getValue(0)
        assertEquals(625, frame.pci)
        assertEquals(mapOf(1 to (598 to false), 2 to (668 to true)), frame.scells.mapValues { (_, cell) -> cell.pci to cell.uplink })

        assertTrue(tracker.on(message("RRC Reconfiguration", "DL-DCCH", resource("vodafone_sa_uplink_n3"), pci = 625)))
        frame = tracker.snapshot().getValue(0)
        assertEquals(mapOf(1 to (598 to true), 2 to (668 to false)), frame.scells.mapValues { (_, cell) -> cell.pci to cell.uplink })
        assertEquals(156_510L, frame.scells[2]?.ssbArfcn)
    }

    private fun lte(name: String, hex: String, channel: String = "DL-DCCH") =
        L3Message(3, 0, 1, L3Layer.LTE_RRC, false, channel, name, null, null, null, hex(hex), "$channel-Message")

    private fun resource(name: String) = javaClass.getResourceAsStream("/modem/frame/$name.hex")!!.bufferedReader().readText().trim()

    /**
     * NSA on the same Pixel 9 (vodafone.de): the B1 anchor's reconfiguration adds the n78 PSCell (PCI 386,
     * servCellIndex 16) with its pattern, a handover adds the leg's n28 and n3 SCells, and LTE's release ends the leg.
     * The anchor's SIB2 has upperLayerIndication set.
     */
    @Test
    fun theNrLegBesideLte() {
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(mib))
        assertTrue(tracker.on(sib1))

        val sib2 = "00825c31186fe2146036079662d0000a01b4c6772cb550220300a77635eec60c2421018001880e841bffe16a3761e0282774bf24" +
            "000000000000000000"
        assertTrue(tracker.on(lte("System Information", sib2, "BCCH-DL-SCH")))
        assertEquals(true, tracker.snapshot().getValue(0).upperLayer)

        assertTrue(tracker.on(lte("RRC Connection Reconfiguration", resource("vodafone_nsa_leg_added"))))
        var frame = tracker.snapshot().getValue(0)
        assertEquals(
            NrFrame(
                pci = 386, pcell = NrDuplexing(78, listOf(TddPattern(2.5, 3, 10, 1, 2)), widthMhz = 80, pMax = 26), group = 1, servCellIndex = 16,
                ssbArfcn = 631_968, groupPMax = 23,
            ),
            frame.secondary,
        )
        // The SA frame belongs to another cell group: it stays.
        assertEquals(6, frame.ssbOffset)
        assertEquals(28, frame.pcell?.band)

        assertTrue(tracker.on(lte("RRC Connection Reconfiguration", resource("vodafone_nsa_handover_scells"))))
        frame = tracker.snapshot().getValue(0)
        assertEquals(
            mapOf(17 to NrDuplexing(28, emptyList(), 10, 424, 156_510, uplink = false), 18 to NrDuplexing(3, emptyList(), 25, 586, 372_750, uplink = false)),
            frame.secondary?.scells,
        )
        assertEquals(386, frame.secondary?.pci)
        assertNull(frame.secondary?.ssbOffset)

        assertTrue(tracker.on(lte("RRC Connection Release", "")))
        frame = tracker.snapshot().getValue(0)
        assertNull(frame.secondary)
        assertEquals(28, frame.pcell?.band)
        // The SIB2 flag belongs to the cell and stays.
        assertEquals(true, frame.upperLayer)

        // An NR RRC Setup (SA connection) clears the NSA leg.
        assertTrue(tracker.on(lte("RRC Connection Reconfiguration", resource("vodafone_nsa_leg_added"))))
        val setup = "204020c6e4b80160021ef5f90020cbd800f84460820d380841ac597024981950011ff000000000371ed8ee1002000044506e2882000248ac8408096406a" +
            "006a1c108a05e3295c923b1687c0266220920320320090900301c8804184671c88a4d052682100182158c49b8953ffd463294f5021158000980"
        assertTrue(tracker.on(message("RRC Setup", "DL-CCCH", setup)))
        assertNull(tracker.snapshot().getValue(0).secondary)
    }

    /**
     * NR-DC on SA: the SCG comes in nr-SCG of an NR reconfiguration's mrdc-SecondaryCellGroupConfig, its PSCell
     * named by the group's sync. No real capture exists (the Verizon log is anonymized, its SCG zeroed), so the
     * vodafone.de leg's NR reconfiguration (n78 PSCell, PCI 386, SSB 631968, cellGroupId 1) was extracted bit for bit
     * from the LTE one and wrapped by hand in that IE (UPER, 38.331 RRCReconfiguration-v1560-IEs), plus its release.
     */
    @Test
    fun nrDcsSecondaryGroupOnNrAlone() {
        val tracker = NrFrameTracker(decoder::decode)
        val added = message("RRC Reconfiguration", "DL-DCCH", resource("nrdc_scg_added"), pci = 522)
        assertTrue(tracker.on(added))
        var group = tracker.snapshot().getValue(0).secondary
        assertEquals(386, group?.pci)
        assertEquals(631_968L, group?.ssbArfcn)
        assertEquals(1, group?.group)
        // NR-DC's, not an EN-DC leg.
        assertEquals(true, group?.nrdc)
        assertEquals(78, group?.pcell?.band)
        assertEquals(26, group?.pcell?.pMax)
        assertEquals(23, group?.groupPMax)

        assertTrue(tracker.on(message("RRC Reconfiguration", "DL-DCCH", "00080b00")))
        assertNull(tracker.snapshot().getValue(0).secondary)

        // An EN-DC leg left over from LTE (a handover to NR is not read) is not built upon.
        val stale = NrFrameTracker(decoder::decode)
        assertTrue(stale.on(mediatek(resource("telekom_mtk_nsa_leg_added"))))
        assertEquals(false, stale.snapshot().getValue(0).secondary?.nrdc)
        assertTrue(stale.on(added))
        assertEquals(true to 386, stale.snapshot().getValue(0).secondary.let { it?.nrdc to it?.pci })

        // RRC Release ends it too.
        assertTrue(tracker.on(added))
        assertTrue(tracker.on(L3Message(2, 0, 1, L3Layer.NR_RRC, false, "DL-DCCH", "RRC Release", null, null, null, ByteArray(0))))
        group = tracker.snapshot().getValue(0).secondary
        assertNull(group)
    }

    /** A MediaTek OTA record (helper payload, MtkSignal.OTA) as the app reads it. */
    private fun mediatek(hex: String) = MtkSignal.log(QcLogRaw(1, 0, 1, MtkSignal.OTA, hex(hex))) as L3Message

    /**
     * The same on MediaTek (Dimensity 8400 with root, Telekom.de mdlog): the LTE handover adding the leg with an n3
     * PSCell (PCI 598, servCellIndex 7), the PSCell's change to n78 (PCI 625) with its pattern; the B20 anchor's SIB2
     * allows NR, a later B28 cell's SIB2 has no indication.
     */
    @Test
    fun theNrLegOnMediatek() {
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(mediatek("01bd029c180000810000824c95bf6050e15812580060002001017ea55784d0003280300b7740071810801800188089f89b0dd78800000000")))
        assertEquals(true, tracker.snapshot().getValue(0).upperLayer)

        assertTrue(tracker.on(mediatek(resource("telekom_mtk_nsa_leg_added"))))
        assertEquals(
            NrFrame(pci = 598, pcell = NrDuplexing(3, emptyList(), widthMhz = 20, pMax = 23), group = 1, servCellIndex = 7, ssbArfcn = 372_750, groupPMax = 23),
            tracker.snapshot().getValue(0).secondary,
        )

        assertTrue(tracker.on(mediatek(resource("telekom_mtk_nsa_pscell_n78"))))
        assertEquals(
            // Telekom.de allows 26 dBm on the n78 leg, the n3 one 23.
            NrFrame(
                pci = 625, pcell = NrDuplexing(78, listOf(TddPattern(2.5, 3, 10, 1, 2)), widthMhz = 80, pMax = 26), group = 1, servCellIndex = 7,
                ssbArfcn = 628_800, groupPMax = 26,
            ),
            tracker.snapshot().getValue(0).secondary,
        )

        assertTrue(tracker.on(lte("RRC Connection Release", "")))
        assertNull(tracker.snapshot().getValue(0).secondary)
        assertTrue(tracker.on(mediatek("01bd02f42400003e010082cc95bf605b80d826580060004001017ea55784d0003280300b77400043201a01c604000600227e26c375e20000")))
        assertEquals(false, tracker.snapshot().getValue(0).upperLayer)
    }

    /**
     * SSB spacing and band per frequency from RRC (Verizon SA): the n77 PCell's reconfiguration
     * measuring n261 on 2074267 with a 240 kHz SSB (the measurement object names the band), then the cell's SIB4 with
     * n5 and n77. Kept across a release: frequencies are the network's.
     */
    @Test
    fun theFrequenciesRrcNames() {
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(message("RRC Reconfiguration", "DL-DCCH", resource("verizon_n261_measobject"), pci = 522)))
        assertEquals(SsbCarrier(240, 261), tracker.snapshot().getValue(0).ssbCarriers[2_074_267L])
        assertFalse(tracker.on(message("RRC Reconfiguration", "DL-DCCH", resource("verizon_n261_measobject"), pci = 522)))

        // Qualcomm logs a SIB on its own (type "SIB4"), not inside a BCCH-DL-SCH message.
        assertTrue(tracker.on(L3Message(4, 0, 1, L3Layer.NR_RRC, false, "BCCH-DL-SCH", "SIB4", null, 522, 647328, hex(resource("verizon_sib4")), "SIB4")))
        val told = tracker.snapshot().getValue(0).ssbCarriers
        assertEquals(SsbCarrier(240, 261), told[2_074_267L])
        assertTrue(told.values.any { it == SsbCarrier(15, 5) })
        assertTrue(told.values.any { it == SsbCarrier(30, 77) })

        tracker.on(L3Message(5, 0, 1, L3Layer.NR_RRC, false, "DL-DCCH", "RRC Release", null, null, null, ByteArray(0)))
        assertEquals(told, tracker.snapshot().getValue(0).ssbCarriers)
        // Kept per SIM.
        assertNull(tracker.snapshot()[1])
    }

    /**
     * NSA (vodafone.de, Pixel 9): the anchor's reconfigurations name the leg's cells (n78 PSCell, n28 and n3 SCells)
     * with their SSB spacing and band in ServingCellConfigCommon.
     */
    @Test
    fun theFrequenciesLteNames() {
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(lte("RRC Connection Reconfiguration", resource("vodafone_nsa_leg_added"))))
        tracker.on(lte("RRC Connection Reconfiguration", resource("vodafone_nsa_handover_scells")))
        assertEquals(
            mapOf(156_510L to SsbCarrier(15, 28), 372_750L to SsbCarrier(15, 3), 631_968L to SsbCarrier(30, 78)),
            tracker.snapshot().getValue(0).ssbCarriers,
        )
    }

    @Test
    fun aMibNamesItsCellWhereTheLogDoes() {
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(message("MIB", "BCCH-BCH", "6c6855c0", pci = 424)))
        assertEquals(424, tracker.snapshot().getValue(0).pci)
        // Kept per SIM.
        assertNull(tracker.snapshot()[1])
    }
    @Test
    fun theCarriersWidthIsSib1sNotItsInitialParts() {
        // O2.de n78 (Pixel 9 locked to the channel): 189 RBs at 30 kHz = 70 MHz, with a 162-RB initial BWP.
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(message("SIB1", "BCCH-DL-SCH", resource("o2_sa_sib1_70mhz"))))
        val pcell = tracker.snapshot().getValue(0).pcell!!
        assertEquals(78, pcell.band)
        assertEquals(70, pcell.widthMhz)
    }
}
