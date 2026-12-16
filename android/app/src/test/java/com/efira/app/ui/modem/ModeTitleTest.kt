package com.efira.app.ui.modem

import com.efira.app.modem.CellRole
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.Rat
import com.efira.app.modem.ResolvedCell
import com.efira.app.modem.ResolvedSim
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import com.efira.app.modem.qc.DiagStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Title bar mode and aggregation; without root, from Android's carrier count. */
class ModeTitleTest {
    private fun lte(role: CellRole) = RadioCell(rat = Rat.LTE, role = role, pci = 110, arfcn = 1600, band = 3, rsrp = -91.0)
    private fun nr(role: CellRole) = RadioCell(rat = Rat.NR, role = role, pci = 222, arfcn = 158_650, band = 28, rsrp = -99.0)

    private fun resolved(sim: SimRadio) = ResolvedSim(
        sim, null, sim.primary?.let { ResolvedCell(it, null) }, sim.secondary.map { ResolvedCell(it, null) }, sim.neighbours.map { ResolvedCell(it, null) },
    )

    private fun title(mode: NetworkMode, cells: List<RadioCell>, carriers: Int?, source: SourceKind = SourceKind.ANDROID, diag: DiagStats? = null) =
        modeTitle(resolved(SimRadio(3, 0, "vodafone.de", mode, cells, carriers = carriers, diag = diag)), source)!!

    @Test
    fun androidsCountGivesStandaloneAndLteTheirAggregation() {
        // Pixel 9 on vodafone.de SA: one NR cell listed, three carrier bandwidths.
        val sa = title(NetworkMode.NR_SA, listOf(nr(CellRole.PRIMARY)), carriers = 3)
        assertEquals("NR-SA", sa.mode)
        assertEquals("3xCA", sa.aggregation)
        assertEquals("4xCA", title(NetworkMode.LTE, listOf(lte(CellRole.PRIMARY)), carriers = 4).aggregation)
        // No count (idle SIM): no aggregation.
        assertNull(title(NetworkMode.LTE, listOf(lte(CellRole.PRIMARY)), carriers = null).aggregation)
        // More cells listed than Android counts: the cells win.
        assertEquals("3xCA", title(NetworkMode.LTE, listOf(lte(CellRole.PRIMARY), lte(CellRole.SECONDARY), lte(CellRole.SECONDARY)), carriers = 2).aggregation)
    }

    @Test
    fun nrDcCountsItsTwoCellGroupsApart() {
        fun diag(scg: Int, carriers: Int) = DiagStats.parse(
            org.json.JSONObject(
                """{"ok":true,"ms":1000,"carriers":[],"nr":[""" + (0 until carriers).joinToString(",") {
                    """{"cc":$it,"pcell":${it == 0},"pci":${if (it == 0) 522 else 955},"arfcn":${if (it == 0) 647328 else 2_070_933 + it},"scg":${it >= carriers - scg}}"""
                } + "]}",
            ),
        )
        // Verizon: n77 PCell plus seven n261 carriers in the secondary cell group (B825's second list).
        val dc = title(NetworkMode.NR_SA, listOf(nr(CellRole.PRIMARY)), carriers = null, source = SourceKind.QUALCOMM, diag = diag(scg = 7, carriers = 8))
        assertEquals("NR-DC", dc.mode)
        assertEquals("1+7CA", dc.aggregation)
        // One carrier in each group: dual connectivity without aggregation, no count (as NSA's 1+1).
        val single = title(NetworkMode.NR_SA, listOf(nr(CellRole.PRIMARY)), carriers = null, source = SourceKind.QUALCOMM, diag = diag(scg = 1, carriers = 2))
        assertEquals("NR-DC", single.mode)
        assertNull(single.aggregation)
        // Two in the master group, one in the secondary: counted.
        assertEquals("2+1CA", title(NetworkMode.NR_SA, listOf(nr(CellRole.PRIMARY)), carriers = null, source = SourceKind.QUALCOMM, diag = diag(scg = 1, carriers = 3)).aggregation)
        // Without a secondary group: plain SA.
        val sa = title(NetworkMode.NR_SA, listOf(nr(CellRole.PRIMARY)), carriers = null, source = SourceKind.QUALCOMM, diag = diag(scg = 0, carriers = 3))
        assertEquals("NR-SA", sa.mode)
        assertEquals("3xCA", sa.aggregation)
    }

    @Test
    fun theModemsOwnCarriersOutweighAndroidsCount() {
        // With root the modem's own carrier list is used, not Android's count.
        val rooted = title(NetworkMode.LTE, listOf(lte(CellRole.PRIMARY)), carriers = 4, source = SourceKind.MEDIATEK, diag = DiagStats(1_000, emptyList()))
        assertNull(rooted.aggregation)
    }

    @Test
    fun besideAnAnchorTheCountIsSplitOnlyWhereTheLteSideIsKnown() {
        // A Pixel lists its LTE SCells: of five carriers three are LTE, so two are NR.
        val pixel = title(NetworkMode.NR_NSA, listOf(lte(CellRole.PRIMARY), lte(CellRole.SECONDARY), lte(CellRole.SECONDARY), nr(CellRole.SECONDARY)), carriers = 5)
        assertEquals("NR-NSA", pixel.mode)
        assertEquals("2+3CA", pixel.aggregation)
        // A Qualcomm phone lists none: two carriers are the anchor plus one NR.
        val anchorAndOne = listOf(lte(CellRole.PRIMARY), RadioCell(rat = Rat.NR, role = CellRole.SECONDARY, rsrp = -101.0))
        assertNull(title(NetworkMode.NR_NSA, anchorAndOne, carriers = 2).aggregation)
        // Three could split either way: the NR side stays "?", and with one LTE carrier nothing is written.
        assertNull(title(NetworkMode.NR_NSA, anchorAndOne, carriers = 3).aggregation)
        assertEquals("?+2CA", title(NetworkMode.NR_NSA, anchorAndOne + lte(CellRole.SECONDARY), carriers = null).aggregation)
    }
}
