package com.efira.app.modem

import com.efira.app.core.CellFileParser
import com.efira.app.core.CellFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileCellIndexTest {
    private val text = """
        tech;mcc;mnc;site;lat;lon;area;node;cell;code;channel;azimuth;name
        GSM;255;03;G_NEAR;50.4500;30.5200;1203;;12345;35;62;120;G_NEAR_1
        GSM;255;03;G_FAR;50.6000;30.9000;1777;;12345;35;62;240;
        UMTS;255;03;U_ONE;50.4510;30.5210;1203;342;10101;210;10663;30;
        UMTS;255;03;U_TWIN;50.4600;30.5300;1203;343;10102;210;10663;90;
        LTE;255;03;L_ONE;50.4400;30.5100;26768;113931;32;51;1500;130;
        NR;255;03;N_ONE;50.4400;30.5100;26768;113931;801;51;643296;130;
        GSM;255;01;VF_G;50.4505;30.5205;31011;;4021;35;62;10;
    """.trimIndent()

    private val entry = CellFiles.Entry("f1", "test.csv", 0, 0, enabled = true, network = null, data = CellFileParser.parse(text))
    private val index = FileCellIndex.build(listOf(entry))
    private val kyivstar = 255_003
    private val phone = LatLon(50.4502, 30.5202)

    @Test
    fun aServingGsmCellByItsLacAndCi() {
        // The same CI in two LACs: the reported LAC decides.
        val near = index.resolve(RadioCell(Rat.GSM, CellRole.PRIMARY, "255", "03", tac = 1203, cellId = 12345, pci = 35, arfcn = 62), null, phone)
        assertEquals("G_NEAR", near?.site?.name)
        assertTrue(near!!.exact)
        val far = index.resolve(RadioCell(Rat.GSM, CellRole.PRIMARY, "255", "03", tac = 1777, cellId = 12345), null, phone)
        assertEquals("G_FAR", far?.site?.name)
        assertEquals(120, near.cell.azimuth)
        assertEquals("f1", near.fileId)
    }

    @Test
    fun umtsByTheWholeCellIdAndByItsLac() {
        val whole = index.resolve(RadioCell(Rat.WCDMA, CellRole.PRIMARY, "255", "03", tac = 1203, cellId = 342L * 65_536 + 10101), null, phone)
        assertEquals("U_ONE", whole?.site?.name)
        // A modem reporting only the C-Id: matched within its LAC.
        val local = index.resolve(RadioCell(Rat.WCDMA, CellRole.PRIMARY, "255", "03", tac = 1203, cellId = 10102), null, phone)
        assertEquals("U_TWIN", local?.site?.name)
    }

    @Test
    fun lteAndNrByTheirIdentity() {
        assertEquals("L_ONE", index.resolve(RadioCell(Rat.LTE, CellRole.PRIMARY, "255", "03", cellId = 113931L * 256 + 32), null, phone)?.site?.name)
        assertEquals("N_ONE", index.resolve(RadioCell(Rat.NR, CellRole.PRIMARY, "255", "03", cellId = (113931L shl 12) or 801), null, phone)?.site?.name)
    }

    @Test
    fun neighboursByChannelAndCodeNearThePhone() {
        // PSC 210 on 10663 at two sites 1.3 km apart: the nearer one, marked ambiguous.
        val psc = index.resolve(RadioCell(Rat.WCDMA, CellRole.NEIGHBOUR, pci = 210, arfcn = 10663), kyivstar, phone)
        assertEquals("U_ONE", psc?.site?.name)
        assertTrue(psc!!.ambiguous)
        assertFalse(psc.exact)
        // BSIC 35 on ARFCN 62 for Kyivstar: Vodafone's cell 30 m away belongs to another network.
        val bsic = index.resolve(RadioCell(Rat.GSM, CellRole.NEIGHBOUR, pci = 35, arfcn = 62), kyivstar, phone)
        assertEquals("G_NEAR", bsic?.site?.name)
        assertFalse(bsic!!.ambiguous)
        // The same lookup for Vodafone finds its own cell.
        assertEquals("VF_G", index.resolve(RadioCell(Rat.GSM, CellRole.NEIGHBOUR, pci = 35, arfcn = 62), 255_001, phone)?.site?.name)
    }

    @Test
    fun withoutAPlaceOnlyOneCandidateIsAnAnswer() {
        assertNull(index.resolve(RadioCell(Rat.WCDMA, CellRole.NEIGHBOUR, pci = 210, arfcn = 10663), kyivstar, null))
        assertEquals("L_ONE", index.resolve(RadioCell(Rat.LTE, CellRole.NEIGHBOUR, pci = 51, arfcn = 1500), kyivstar, null)?.site?.name)
    }

    @Test
    fun aFileTurnedOffNamesNothing() {
        val off = FileCellIndex.build(listOf(CellFiles.Entry("f1", "test.csv", 0, 0, enabled = false, network = null, data = entry.data)))
        assertTrue(off.isEmpty)
        assertNull(off.resolve(RadioCell(Rat.LTE, CellRole.PRIMARY, "255", "03", cellId = 113931L * 256 + 32), null, phone))
    }

    @Test
    fun aFileWithoutANetworkIsAnyNetworks() {
        val bare = CellFileParser.parse("tech;lat;lon;lac;cid\nGSM;52.52;13.40;1498;777")
        val any = FileCellIndex.build(listOf(CellFiles.Entry("f2", "berlin.csv", 0, 0, enabled = true, network = null, data = bare)))
        assertEquals(1, bare.sites.size)
        val found = any.resolve(RadioCell(Rat.GSM, CellRole.PRIMARY, "262", "01", tac = 1498, cellId = 777), null, null)
        assertTrue(found != null && found.exact)
    }
}
