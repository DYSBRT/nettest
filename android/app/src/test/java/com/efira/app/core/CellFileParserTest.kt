package com.efira.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CellFileParserTest {
    @Test
    fun theTemplateHasEveryTechnologyOnOneSite() {
        val data = CellFileParser.parse(CellFiles.TEMPLATE)
        assertEquals(CellFileFormat.CSV, data.format)
        assertEquals(';', data.separator)
        assertTrue(data.missing.isEmpty())
        assertEquals(1, data.sites.size)
        val site = data.sites.single()
        assertEquals("SITE_0001", site.name)
        assertEquals(CellTech.ALL, site.techs)
        // Test network 001/01: no operator the app knows.
        assertEquals(1, site.mcc)
        assertEquals(1, site.mnc)
        assertEquals(null, site.operator)
        val (gsm, umts, lte, nr) = site.cells
        assertEquals(12345L, gsm.id)
        assertEquals("GSM 900", gsm.band)
        assertEquals(342L * 65_536 + 12345, umts.id)
        assertEquals("B1", umts.band)
        assertEquals(113931L * 256 + 32, lte.id)
        assertEquals(51, lte.code)
        assertEquals("B3", lte.band)
        assertEquals((113931L shl 12) or 801, nr.id)
        assertEquals(120, nr.azimuth)
    }

    @Test
    fun familiarHeadersCommasAndQuotes() {
        val text = """
            Technology,Latitude,Longitude,eNodeB ID,Cell ID,PCI,EARFCN,Site Name,Operator,Azimuth
            LTE,50.4501,30.5234,590058,11,413,250,"SITE_0003, roof",Vodafone,60
            4G,50.4502,30.5236,590058,12,414,250,"SITE_0003, roof",Vodafone,180
        """.trimIndent()
        val data = CellFileParser.parse(text)
        assertEquals(',', data.separator)
        val site = data.sites.single()
        assertEquals("SITE_0003, roof", site.name)
        assertEquals(Operator.VODAFONE, site.operator)
        assertEquals(listOf(590058L * 256 + 11, 590058L * 256 + 12), site.cells.map { it.id })
        assertEquals("B1", site.cells.first().band)
        assertEquals(2, site.cells.size)
    }

    @Test
    fun aFileOfOneTechnologyNeedsNoTechColumn() {
        val text = "site;lat;lon;enb;cell;pci;earfcn\nUA3931;50,4432;30,5161;113931;32;51;1500"
        val data = CellFileParser.parse(text)
        assertTrue(data.missing.isEmpty())
        assertTrue(data.noNetwork)
        val cell = data.sites.single().cells.single()
        assertEquals(CellTech.LTE, cell.tech)
        assertEquals(50.4432, cell.lat, 1e-9)
        assertEquals(-1, cell.mcc)
        // A network chosen for the whole file.
        val picked = CellFileParser.parse(text, CellFiles.networkOf(Operator.KYIVSTAR))
        assertEquals(Operator.KYIVSTAR, picked.sites.single().operator)
    }

    @Test
    fun aClfWithTechnologySuffixes() {
        val text = """
            25501;29166347;10001;00000;50.1234567;30.1234567;0;SITE_0001_L21, AZ: 0;0
            25501;29166348;10001;00000;50.1234567;30.1234567;0;SITE_0001_L21, AZ: 180;0
            25501;10011;1000;00000;50.1234567;30.1234567;0;SITE_0001_G, AZ: 90;0
            25501;10015;1000;00412;50.1234567;30.1234567;0;SITE_0001_U, AZ: 270;0
            25501;10021;1000;00000;50.2000000;30.2000000;0;SITE_0002_G, AZ: 10;0
            25501;10017;1000;00000;50.1234567;30.1234567;0;SITE_0001_D, AZ: 90;0
        """.trimIndent()
        val data = CellFileParser.parse(text)
        assertEquals(CellFileFormat.CLF, data.format)
        assertEquals(2, data.sites.size)
        val site = data.sites.first { it.name == "SITE_0001" }
        assertEquals(CellTech.ALL and CellTech.NR.bit.inv(), site.techs)
        val lte = site.cells.first { it.tech == CellTech.LTE }
        assertEquals(113931L, lte.node)
        assertEquals(11L, lte.cell)
        assertEquals("B1", lte.band)
        // `D` is DCS 1800: GSM.
        assertEquals(listOf("GSM 900", "DCS 1800"), site.cells.filter { it.tech == CellTech.GSM }.map { it.band })
        val umts = site.cells.single { it.tech == CellTech.UMTS }
        assertEquals(412L, umts.node)
        assertEquals(270, umts.azimuth)
        assertEquals(Operator.VODAFONE, site.operator)
        // A GSM-only site counts as 2G/3G-only.
        assertEquals(1, data.legacySites)
    }

    @Test
    fun rowsLeftOutSayWhy() {
        val text = "tech;lat;lon;cid\nLTE;;;1000\nWiMAX;50.1;30.1;1\nGSM;0;0;5\nGSM;50.1;30.1;7"
        val data = CellFileParser.parse(text)
        assertEquals(2, data.skipped[SkipReason.NO_PLACE])
        assertEquals(1, data.skipped[SkipReason.NO_TECH])
        assertEquals(1, data.cellCount)
    }

    @Test
    fun oneNameFarApartIsTwoSites() {
        val text = "tech;site;lat;lon\nGSM;1001;50.45;30.52\nGSM;1001;50.4502;30.5203\nGSM;1001;49.84;24.03"
        val data = CellFileParser.parse(text)
        assertEquals(listOf(2, 1), data.sites.map { it.cells.size })
    }

    @Test
    fun withoutAPlaceNothingIsRead() {
        val data = CellFileParser.parse("tech;site;cid\nGSM;A;1")
        assertEquals(listOf(CellField.LAT, CellField.LON), data.missing)
        assertTrue(data.sites.isEmpty())
    }

    @Test
    fun windows1251Headers() {
        val text = "стандарт;сайт;широта;довгота;азимут\nUMTS;Б-12;50.1;30.2;45"
        val data = CellFileParser.parse(text.toByteArray(charset("windows-1251")))
        val site = data.sites.single()
        assertEquals("Б-12", site.name)
        assertEquals(45, site.cells.single().azimuth)
        assertEquals(CellTech.UMTS.bit, site.techs)
    }
}
