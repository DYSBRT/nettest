package com.efira.app.modem

import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.qc.DiagStats
import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Fills an LTE carrier's band and width when the modem names the cell but not them ([withLteBands]), as an X55
 * does for its B3 SCell. The RRC widths come from an X52 reconfiguration
 * (Telekom.de: B3 1300 PCell, SCells B3 1444 / PCI 386 and B8 3749 / PCI 140, both n50) whose B184 named neither
 * SCell's band.
 */
class LteBandsTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private val added = L3Message(
        1, 0, 1, L3Layer.LTE_RRC, false, "DL-DCCH", "RRC Connection Reconfiguration", null, null, 1300,
        hex(javaClass.getResourceAsStream("/modem/frame/telekom_lte_scells_reconfiguration.hex")!!.bufferedReader().readText().trim()), "DL-DCCH-Message",
    )

    @Test
    fun theWidthsRrcGaveItsScells() {
        val tracker = NrFrameTracker(decoder::decode)
        assertTrue(tracker.on(added))
        assertEquals(mapOf(LteCellId(1444, 386) to 10.0, LteCellId(3749, 140) to 10.0), tracker.snapshot().getValue(0).lteWidths)
        // B3 got an uplink (ul-Configuration-r10 in its common part), B8 none.
        assertEquals(mapOf(LteCellId(1444, 386) to true, LteCellId(3749, 140) to false), tracker.snapshot().getValue(0).lteUplinks)
        // Both cells send on two antenna ports (antennaPortsCount an2).
        assertEquals(mapOf(LteCellId(1444, 386) to 2, LteCellId(3749, 140) to 2), tracker.snapshot().getValue(0).lteTxPorts)
        // A repeat changes nothing.
        assertFalse(tracker.on(added))
    }

    /** Band and width of each carrier (helper JSON) after [withLteBands]. */
    private fun shown(frame: NrFrame?, vararg carriers: String): List<Pair<Int?, Double?>> {
        val diag = DiagStats.parse(org.json.JSONObject("""{"ok":true,"ms":1000,"carriers":[${carriers.joinToString(",")}],"nr":[]}"""))
        val pcell = RadioCell(rat = Rat.LTE, role = CellRole.PRIMARY, pci = 74, arfcn = 3025)
        val sim = SimRadio(1, 0, "Vodafone", NetworkMode.LTE, listOf(pcell), diag = diag)
        return ResolvedSim(sim, null, ResolvedCell(pcell, null), emptyList(), emptyList()).withLteBands(frame).sim.diag!!.carriers.map { it.band to it.bandwidthMhz }
    }

    @Test
    fun theChannelsBandAndTheWidthRrcGave() {
        val cells = arrayOf(
            """{"slot":0,"earfcn":3025,"pci":74,"state":2,"band":7,"bw":15.0}""",
            """{"slot":1,"earfcn":499,"pci":68,"state":2,"band":1,"bw":20.0}""",
            """{"slot":2,"earfcn":1500,"pci":5,"state":2}""",
        )
        // Without RRC: only the band, from the channel.
        assertEquals(listOf(7 to 15.0, 1 to 20.0, 3 to null), shown(null, *cells))
        // With RRC: that cell's width; another PCI on the channel is another cell.
        assertEquals(listOf(7 to 15.0, 1 to 20.0, 3 to 20.0), shown(NrFrame(lteWidths = mapOf(LteCellId(1500, 5) to 20.0)), *cells))
        assertEquals(listOf(7 to 15.0, 1 to 20.0, 3 to null), shown(NrFrame(lteWidths = mapOf(LteCellId(1500, 6) to 20.0)), *cells))
        // The modem's own values win.
        assertEquals(listOf(7 to 15.0, 1 to 20.0, 3 to null), shown(NrFrame(lteWidths = mapOf(LteCellId(499, 68) to 10.0)), *cells))
    }

    @Test
    fun aPcellLeftOutOfTheCaListTakesItsCellsWidth() {
        // SM8850 (X85) on Telekom.de: B184 named the B3 PCell's width in about half the rounds; QMI always did.
        val diag = DiagStats.parse(org.json.JSONObject("""{"ok":true,"ms":1000,"carriers":[{"slot":0,"earfcn":1300,"pci":453,"state":2},{"slot":1,"earfcn":10020,"pci":485,"state":2}],"nr":[]}"""))
        val pcell = RadioCell(rat = Rat.LTE, role = CellRole.PRIMARY, pci = 453, arfcn = 1300, bandwidthKhz = 20_000)
        val other = RadioCell(rat = Rat.LTE, role = CellRole.NEIGHBOUR, pci = 485, arfcn = 10020, bandwidthKhz = 20_000)
        val sim = SimRadio(1, 1, "Telekom.de", NetworkMode.LTE_CA, listOf(pcell, other), diag = diag)
        val filled = ResolvedSim(sim, null, ResolvedCell(pcell, null), emptyList(), emptyList()).withLteBands(null).sim.diag!!.carriers
        // A neighbour's width is not taken.
        assertEquals(listOf(3 to 20.0, 32 to null), filled.map { it.band to it.bandwidthMhz })
        // RRC's width for the cell comes first.
        val rrc = ResolvedSim(sim, null, ResolvedCell(pcell, null), emptyList(), emptyList()).withLteBands(NrFrame(lteWidths = mapOf(LteCellId(1300, 453) to 15.0)))
        assertEquals(15.0, rrc.sim.diag!!.carriers.first().bandwidthMhz!!, 1e-9)
    }

    @Test
    fun anScellsUplinkIsTheOneRrcGaveIt() {
        // SM8850 (X85) on Telekom.de, NSA: B3 PCell with B32, B3 and B20 SCells. The helper put uplink reports
        // on the B32 SCell, and the B3 SCell kept those of the two seconds RRC gave it an uplink.
        val diag = DiagStats.parse(org.json.JSONObject("""{"ok":true,"ms":1000,"carriers":[
            {"slot":0,"earfcn":1300,"pci":453,"state":2,"ul_rbs":78.2,"ul_pwr":21.2},
            {"slot":1,"earfcn":10020,"pci":485,"state":2,"ul_rbs":0.0,"ul_mbps":0.0},
            {"slot":2,"earfcn":1444,"pci":497,"state":2,"ul_pwr":9.6,"ul_mcs":5.3},
            {"slot":3,"earfcn":6400,"pci":433,"state":2}],"nr":[]}"""))
        val pcell = RadioCell(rat = Rat.LTE, role = CellRole.PRIMARY, pci = 453, arfcn = 1300)
        val sim = ResolvedSim(SimRadio(1, 1, "Telekom.de", NetworkMode.NR_NSA, listOf(pcell), diag = diag), null, ResolvedCell(pcell, null), emptyList(), emptyList())
        fun up(frame: NrFrame?) = sim.withLteBands(frame).sim.diag!!.carriers.map { it.goesUp }
        // Without RRC: B32 has no uplink by its band; the others go by what they sent.
        assertEquals(listOf(true, false, true, false), up(null))
        // RRC re-added B3 1444 without an uplink when NR came.
        assertEquals(listOf(true, false, false, false), up(NrFrame(lteUplinks = mapOf(LteCellId(1444, 497) to false))))
        // UL CA: RRC gave it one.
        val ulCa = sim.withLteBands(NrFrame(lteUplinks = mapOf(LteCellId(1444, 497) to true))).sim.diag!!
        assertEquals(listOf(true, false, true, false), ulCa.carriers.map { it.goesUp })
        assertEquals(true, ulCa.ulCa)
        assertEquals(false, sim.withLteBands(NrFrame(lteUplinks = mapOf(LteCellId(1444, 497) to false, LteCellId(6400, 433) to false))).sim.diag!!.ulCa)
        // The modem's own word wins (Shannon's CA item).
        val told = DiagStats.parse(org.json.JSONObject("""{"ok":true,"ms":1000,"carriers":[{"slot":0,"earfcn":1300,"pci":453,"state":2},{"slot":1,"earfcn":1444,"pci":497,"state":2,"ul_conf":true}],"nr":[]}"""))
        val shannon = ResolvedSim(SimRadio(1, 1, "Telekom.de", NetworkMode.LTE_CA, listOf(pcell), diag = told), null, ResolvedCell(pcell, null), emptyList(), emptyList())
        assertEquals(listOf(true, true), shannon.withLteBands(NrFrame(lteUplinks = mapOf(LteCellId(1444, 497) to false))).sim.diag!!.carriers.map { it.goesUp })
    }

    @Test
    fun anScellsTransmitAntennasFromRrc() {
        // Dimensity 8400 on Telekom.de: B20 PCell with its PBCH's two antennas, B3 SCell without (the modem decodes the
        // PBCH of its PCell only).
        val diag = DiagStats.parse(org.json.JSONObject("""{"ok":true,"ms":1000,"carriers":[
            {"slot":0,"earfcn":6300,"pci":129,"state":2,"tx":2,"rx":2},
            {"slot":1,"earfcn":1801,"pci":108,"state":2,"rx":4}],"nr":[]}"""))
        val pcell = RadioCell(rat = Rat.LTE, role = CellRole.PRIMARY, pci = 129, arfcn = 6300)
        val sim = ResolvedSim(SimRadio(1, 0, "Telekom.de", NetworkMode.LTE_CA, listOf(pcell), diag = diag), null, ResolvedCell(pcell, null), emptyList(), emptyList())
        fun antennas(frame: NrFrame?) = sim.withLteBands(frame).sim.diag!!.carriers.map { "${it.txAntennas} x ${it.rxAntennas}" }
        assertEquals(listOf("2 x 2", "null x 4"), antennas(null))
        // The ports RRC gave the cell; another PCI on the channel is another cell.
        assertEquals(listOf("2 x 2", "4 x 4"), antennas(NrFrame(lteTxPorts = mapOf(LteCellId(1801, 108) to 4))))
        assertEquals(listOf("2 x 2", "null x 4"), antennas(NrFrame(lteTxPorts = mapOf(LteCellId(1801, 109) to 4))))
        // The modem's own count wins.
        assertEquals(listOf("2 x 2", "4 x 4"), antennas(NrFrame(lteTxPorts = mapOf(LteCellId(6300, 129) to 4, LteCellId(1801, 108) to 4))))
    }

    @Test
    fun aSimWithNothingMissingIsTheSame() {
        val diag = DiagStats.parse(org.json.JSONObject("""{"ok":true,"ms":1000,"carriers":[{"slot":0,"earfcn":3025,"pci":74,"state":2,"band":7,"bw":15.0},{"slot":1}],"nr":[]}"""))
        val pcell = RadioCell(rat = Rat.LTE, role = CellRole.PRIMARY, pci = 74, arfcn = 3025)
        val resolved = ResolvedSim(SimRadio(1, 0, "Vodafone", NetworkMode.LTE, listOf(pcell), diag = diag), null, ResolvedCell(pcell, null), emptyList(), emptyList())
        assertSame(resolved, resolved.withLteBands(NrFrame(lteWidths = mapOf(LteCellId(1500, 5) to 20.0))))
        assertSame(resolved, resolved.withLteBands(NrFrame(lteTxPorts = mapOf(LteCellId(1500, 5) to 2))))
    }
}
