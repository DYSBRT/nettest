package com.efira.app.ui.modem

import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.qc.CaComboSet
import com.efira.app.modem.qc.ComboBand
import com.efira.app.modem.qc.Qam1024Limit
import com.efira.app.modem.qc.QcLogRaw
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar

class ComboShareTextTest {
    private fun lte(band: Int, cls: Char = 'A', layers: List<Int> = listOf(4), ul: Char? = null) =
        ComboBand(band, false, cls, layers, ul, if (ul != null) listOf(1) else emptyList())

    private fun nr(band: Int, mhz: Int = 100, ul: Char? = null) =
        ComboBand(band, true, 'A', listOf(4), ul, if (ul != null) listOf(1) else emptyList(), dlMhz = listOf(mhz), ulQam = if (ul != null) listOf(256) else emptyList())

    private val lteList = listOf(
        CaCombo(listOf(lte(1, ul = 'A'))),
        CaCombo(listOf(lte(3, 'C', listOf(4, 4), ul = 'A'), lte(7))),
        CaCombo(listOf(lte(1), lte(3, ul = 'A'), lte(20, layers = listOf(2)))),
    )
    private val endcList = listOf(
        CaCombo(listOf(lte(1), lte(3), lte(7, ul = 'A'), lte(40, 'C', listOf(4, 4)), nr(78, ul = 'A'))),
        CaCombo(listOf(lte(1), nr(78, ul = 'A'), nr(78))),
    )
    private val at = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 25, 22, 6, 0) }.timeInMillis
    private val set = CaComboSet(lteList, endcList, emptyList(), 41, 14, emptySet(), at, listOf(QcLogRaw(0, at, 1, 0xB0CD, byteArrayOf(0x29, 0x0A))))
    private val source = ComboSource("Efira", "Maker Model 1", "modem.fw-1.0", at, "0xB0CD v41, 0xB826 v14")
    private val found = ComboShown("EN-DC", endcList.size, listOf(IndexedValue(0, endcList[0])), "“n78 40c” · without n78+n78")

    @Test
    fun sixReceiveAntennasShowBesideTheLayers() {
        val six = ComboBand(78, true, 'A', listOf(4), 'A', listOf(2), dlMhz = listOf(100), dlRx = listOf(6))
        val pair = ComboBand(41, true, 'C', listOf(4, 4), null, emptyList(), dlMhz = listOf(100, 60), dlRx = listOf(6, 4))
        val combo = CaCombo(listOf(pair, six))
        val withSix = CaComboSet(lteList, endcList, listOf(combo), 41, 26, emptySet(), at, listOf(QcLogRaw(0, at, 1, 0xB0CD, byteArrayOf(0x29, 0x0A))))
        val text = ComboShareText.summary(source, withSix)
        assertTrue(text, "4×6 MIMO: n41 n78" in text)
        assertEquals("n41C⁴ˣ⁶⁺⁴₁₀₀₊₆₀ n78A⁴ˣ⁶₁₀₀", ComboShareText.raised(combo))
        val columns = ComboShareText.columns(0, combo)
        assertTrue(columns, "n41C(4×6+4)@100+60-n78A(4×6)@100" in columns)
        // 12 layers, not 16: six Rx antennas still carry four layers.
        assertEquals(12, combo.dlStreams)
        assertFalse(ComboShareText.summary(source, set).contains("4×6"))
    }

    @Test
    fun scopes() {
        assertEquals(listOf("LTE CA" to 3, "EN-DC" to 2, "NR CA" to 0), ComboShareText.parts(set, ComboScope.ALL, found).map { it.name to it.rows.size })
        assertEquals(listOf("EN-DC" to 2), ComboShareText.parts(set, ComboScope.LIST, found).map { it.name to it.rows.size })
        val part = ComboShareText.parts(set, ComboScope.FOUND, found).single()
        assertEquals(1, part.rows.size)
        assertEquals(2, part.total)
        // Nothing found yet (null): everything.
        assertEquals(3, ComboShareText.parts(set, ComboScope.FOUND, null).size)
    }

    @Test
    fun summary() {
        val text = ComboShareText.summary(source, set)
        assertTrue(text, text.startsWith("Maker Model 1 · modem.fw-1.0\nCombinations written 25.11.2026 22:06 · 0xB0CD v41, 0xB826 v14\n"))
        assertTrue(text, "LTE CA: 3 · up to 3 carriers, 12 layers · UL up to 1" in text)
        assertTrue(text, "EN-DC: 2 · up to 6 carriers, 24 layers · UL up to 2" in text)
        assertTrue(text, "NR CA: none" in text)
        assertTrue(text, "NR in EN-DC: n78\nLTE in EN-DC: B1 B3 B7 B40" in text)
        assertTrue(text, "4×4 MIMO: B1 B3 B7" in text)
        // Fastest by peak rate, not layers: two 100 MHz n78 carriers beat five LTE ones.
        assertTrue(text, "Fastest down:\nLTE CA: 3C⁴⁴ 7A⁴ · 12 layers · " in text)
        assertTrue(text, "\nEN-DC: 1A⁴ n78A⁴₁₀₀ n78A⁴₁₀₀ · 12 layers · " in text)
        assertTrue(text, text.endsWith("G\n\nEfira"))
        assertTrue(text.length < ComboShareText.MESSAGE_MAX)
    }

    @Test
    fun listsSentToANetworkSayWhereTheyWent() {
        val sent = ComboSource("Efira", "Google Pixel 9", "", at, "UE Capability Information", sent = ComboSent("Vodafone (262 02)", "B1 B3 B7 n78"))
        val summary = ComboShareText.summary(sent, set)
        assertTrue(summary, summary.startsWith("Google Pixel 9\nSent to Vodafone (262 02) on 25.11.2026 22:06 · UE Capability Information\nAsked about B1 B3 B7 n78\nOnly what this network was told; the phone may support more\n\n"))
        val parts = ComboShareText.parts(set, ComboScope.ALL, null)
        assertEquals("Google Pixel 9 · LTE CA 3 · EN-DC 2 · NR CA 0 · sent to Vodafone (262 02)", ComboShareText.caption(sent, parts))
        val text = ComboShareText.text(sent, set, parts, "")
        assertTrue(text, text.startsWith("Efira — Google Pixel 9\nSent to Vodafone (262 02) on 25.11.2026 22:06"))
        assertEquals("sent to Vodafone (262 02) on 25.11.2026 22:06 · asked about B1 B3 B7 n78 · the phone may support more", ComboShareText.page("{{META}}", sent, parts, ""))
        val upload = JSONObject(ComboShareText.upload(sent, parts, ""))
        assertEquals("Vodafone (262 02)", upload.getString("sent"))
        assertEquals("B1 B3 B7 n78", upload.getString("asked"))
        assertFalse(JSONObject(ComboShareText.upload(source, parts, "")).has("sent"))
        // An unknown network still marks the lists as sent: the server tells them by the field.
        val unknown = ComboSource("Efira", "Google Pixel 9", "", at, "UE Capability Information", sent = ComboSent("", ""))
        assertEquals("the network", JSONObject(ComboShareText.upload(unknown, parts, "")).getString("sent"))
        assertEquals("combos_Google-Pixel-9_2026-11-25_ue-capability", ComboShareText.fileName(sent.model, at, parts, ComboScope.ALL, sent = true))
    }

    @Test
    fun linesOfWhatWasFound() {
        val text = ComboShareText.lines(source, ComboShareText.parts(set, ComboScope.FOUND, found), found.filter)
        val lines = text.lines()
        assertEquals("Maker Model 1 · EN-DC", lines[0])
        assertEquals("EN-DC: 1 of 2 · “n78 40c” · without n78+n78", lines[1])
        assertTrue(lines[2], lines[2].startsWith("#1  1A⁴ 3A⁴ 7A⁴ 40C⁴⁴ n78A⁴₁₀₀ · 24 · "))
        assertTrue(lines[2], lines[2].endsWith(" · UL 7A-n78A"))
        assertEquals(3, lines.size)
    }

    @Test
    fun textKeepsThePageColumns() {
        val text = ComboShareText.text(source, set, ComboShareText.parts(set, ComboScope.ALL, null), "")
        assertTrue(text, text.startsWith("Efira — Maker Model 1, modem.fw-1.0\n25.11.2026 22:06 · 0xB0CD v41, 0xB826 v14\n"))
        assertTrue(text, "\nLTE CA: 3\n" in text)
        assertTrue(text, "   2  3C(4+4)-7A(4)" in text)
        assertTrue(text, "1A(4)-3A(4)-7A(4)-40C(4+4)-n78A(4)@100" in text)
        // The same columns that copying a UE Capability still uses.
        assertTrue(text.contains(combosText(lteList, endcList, emptyList()).trim().lines()[0]))
    }

    @Test
    fun table() {
        val rows = ComboShareText.csv(ComboShareText.parts(set, ComboScope.ALL, null)).trimEnd().lines()
        assertEquals("list,no,combination,dl_layers,dl_mhz,layers,dl_peak_mbps,uplink,ul_layers,ul_qam,ul_peak_mbps", rows[0])
        assertEquals(6, rows.size)
        val cells = rows[2].split(',')
        assertEquals(listOf("LTE CA", "2", "3C-7A", "4+4-4", "", "12"), cells.take(6))
        assertEquals(listOf("3A", "1", ""), cells.subList(7, 10))
        val endc = rows[4].split(',')
        assertEquals(listOf("EN-DC", "1", "1A-3A-7A-40C-n78A", "4-4-4-4+4-4", "----100", "24"), endc.take(6))
        assertEquals(listOf("7A-n78A", "1-1", "-256"), endc.subList(7, 10))
        assertTrue(rows.all { it.split(',').size == 11 })
    }

    @Test
    fun page() {
        val template = File("src/main/assets/combo_page.html").readText()
        val page = ComboShareText.page(template, source, ComboShareText.parts(set, ComboScope.FOUND, found), found.filter)
        assertFalse(page, "{{" in page)
        assertTrue(page, "<title>Maker Model 1 — band combinations</title>" in page)
        assertTrue(page, "<h1>Maker Model 1</h1>" in page)
        assertTrue(page, "EN-DC: 1 of 2 · “n78 40c” · without n78+n78" in page)
        val json = page.substringAfter("<script type=\"application/json\" id=\"d\">").substringBefore("</script>")
        val list = JSONObject(json).getJSONObject("lists").getJSONArray("EN-DC")
        assertEquals(1, list.length())
        val combo = list.getJSONObject(0)
        assertEquals(1, combo.getInt("n"))
        val n78 = combo.getJSONArray("b").getJSONArray(4)
        assertEquals("[78,1,\"A\",[4],[100],\"A\",[1],[256],0,[]]", n78.toString())
    }

    @Test
    fun uploadIsTheServersSchema() {
        val odd = ComboSource("Efira", "Phone \"X\"\n", "fw\\1", at, "0xB0CD v41")
        val body = JSONObject(ComboShareText.upload(odd, ComboShareText.parts(set, ComboScope.FOUND, found), found.filter))
        assertEquals(1, body.getInt("v"))
        assertEquals("Phone \"X\"\n", body.getString("device"))
        assertEquals("fw\\1", body.getString("baseband"))
        assertEquals(at, body.getLong("written"))
        assertEquals("“n78 40c” · without n78+n78", body.getString("filter"))
        val combo = body.getJSONObject("lists").getJSONArray("EN-DC").getJSONObject(0)
        assertEquals(1, combo.getInt("n"))
        assertTrue(combo.toString(), combo.getInt("u") in 1 until combo.getInt("d"))
        assertEquals("[78,1,\"A\",[4],[100],\"A\",[1],[256],0,[]]", combo.getJSONArray("b").getJSONArray(4).toString())
        // All lists: one list's filter does not apply to the others.
        assertEquals("", JSONObject(ComboShareText.upload(source, ComboShareText.parts(set, ComboScope.ALL, found), found.filter)).getString("filter"))
    }

    @Test
    fun aBandCarriesItsSpacingAndUplinkWidths() {
        val n78 = CaCombo(listOf(ComboBand(78, true, 'A', listOf(4), 'A', listOf(1), listOf(100), listOf(256), scs = 30, ulMhz = listOf(40))))
        val body = JSONObject(ComboShareText.upload(source, listOf(ComboPart("EN-DC", listOf(IndexedValue(0, n78)))), ""))
        assertEquals("[78,1,\"A\",[4],[100],\"A\",[1],[256],30,[40]]", body.getJSONObject("lists").getJSONArray("EN-DC").getJSONObject(0).getJSONArray("b").getJSONArray(0).toString())
    }

    @Test
    fun aBandFromAUeCapabilityCarriesItsDlModulation() {
        // UE Capability Information: LTE 3A with 1024-QAM under the phone's limit, n78A with 1024-QAM at factor 0.8, 1A
        // without: 12 fields only where the phone gave the DL modulation, and the limit as "q".
        val combo = CaCombo(
            listOf(
                ComboBand(1, false, 'A', listOf(2), null, emptyList()),
                ComboBand(3, false, 'A', listOf(4), null, emptyList(), dlQam = listOf(1024)),
                ComboBand(78, true, 'A', listOf(4), null, emptyList(), dlQam = listOf(1024), qam1024Scale = 0.8),
            ),
            qam1024Limit = Qam1024Limit(1.25, 14),
        )
        val sent = JSONObject(ComboShareText.upload(source, listOf(ComboPart("EN-DC", listOf(IndexedValue(0, combo)))), "")).getJSONObject("lists").getJSONArray("EN-DC").getJSONObject(0)
        assertEquals("[125,14]", sent.getJSONArray("q").toString())
        val bands = sent.getJSONArray("b")
        assertEquals("[1,0,\"A\",[2],[],null,[],[],0,[]]", bands.getJSONArray(0).toString())
        assertEquals("[3,0,\"A\",[4],[],null,[],[],0,[],[1024],0]", bands.getJSONArray(1).toString())
        assertEquals("[78,1,\"A\",[4],[],null,[],[],0,[],[1024],80]", bands.getJSONArray(2).toString())
    }

    @Test
    fun manyCarriersGetTheirSum() {
        // Eight 2-layer carriers: "²²²²²²²²" is hard to count at a glance, so the sum "(16)" follows.
        val fr2 = CaCombo(listOf(ComboBand(2, true, 'A', listOf(4), 'A', listOf(1), listOf(20)), ComboBand(260, true, 'M', List(8) { 2 }, null, emptyList(), listOf(100))))
        assertEquals("n2A⁴₂₀ n260M²²²²²²²²\u2009⁽¹⁶⁾₁₀₀", ComboShareText.raised(fr2))
        assertEquals("44", ComboShareText.layers(listOf(4, 4)))
        assertEquals("4422\u2009(12)", ComboShareText.layers(listOf(4, 4, 2, 2)))
    }

    @Test
    fun pageDataCannotCloseItsScript() {
        val sneaky = ComboSource("Efira", "Phone</script><b>", "x", at, "")
        val page = ComboShareText.page("<title>{{TITLE}}</title><p>{{META}}</p><script>{{DATA}}</script>", sneaky, emptyList(), "")
        assertFalse(page, "</script><b>" in page)
    }

    @Test
    fun logs() {
        val text = ComboShareText.logs(source, set)
        assertTrue(text, text.trimEnd().endsWith("0xB0CD 290a"))
    }

    @Test
    fun fileNames() {
        val parts = ComboShareText.parts(set, ComboScope.FOUND, found)
        assertEquals("combos_Model-1_2026-11-25_EN-DC_found", ComboShareText.fileName("Model-1", at, parts, ComboScope.FOUND))
        assertEquals("combos_Pixel-9_2026-11-25", ComboShareText.fileName("Pixel 9", at, ComboShareText.parts(set, ComboScope.ALL, null), ComboScope.ALL))
        assertEquals("combos_Model-1_2026-11-25_NR-CA", ComboShareText.fileName("Model-1", at, listOf(ComboPart("NR CA", emptyList())), ComboScope.LIST))
        assertEquals("combos_Model-1_2026-11-25_modem-logs", ComboShareText.fileName("Model-1", at, parts, ComboScope.FOUND, "modem-logs"))
    }

    @Test
    fun captionCountsTheLists() {
        assertEquals("Maker Model 1 · LTE CA 3 · EN-DC 2 · NR CA 0", ComboShareText.caption(source, ComboShareText.parts(set, ComboScope.ALL, null)))
    }
}
