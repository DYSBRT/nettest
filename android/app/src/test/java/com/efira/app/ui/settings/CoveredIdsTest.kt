package com.efira.app.ui.settings

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoveredIdsTest {
    private fun unmark(text: String) = unmark(AnnotatedString(text))

    private fun ids(text: String) = unmark(text)!!.let { marked -> marked.ids.map { marked.text.text.substring(it.start, it.end) } }

    @Test
    fun marksComeOff() {
        assertNull(unmark("1300 / 494"))
        val marked = unmark("1300 / " + CoveredIds.mark("494"))!!
        assertEquals("1300 / 494", marked.text.text)
        assertEquals(listOf(TextRange(7, 10)), marked.ids)
        assertEquals("1300 / –", marked.dashed().text)
    }

    @Test
    fun severalInOneText() {
        val text = "EARFCN 1300 · PCI ${CoveredIds.mark("7")} · eNB ${CoveredIds.mark("105005/0")}"
        assertEquals(listOf("7", "105005/0"), ids(text))
        assertEquals("EARFCN 1300 · PCI – · eNB –", unmark(text)!!.dashed().text)
    }

    @Test
    fun cutAndEmptyOnes() {
        // Cut before its end mark: an identity to the text's end.
        assertEquals(listOf("10500"), ids("eNB " + CoveredIds.mark("105005/0").take(6)))
        assertEquals(emptyList<String>(), ids("–" + CoveredIds.mark("")))
        assertEquals("–", unmark("–" + CoveredIds.mark(""))!!.text.text)
    }

    @Test
    fun partsKeepTheirStyle() {
        val marked = unmark(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(CoveredIds.mark("Site 12")) }
                append("  210°")
            },
        )!!
        assertEquals("Site 12  210°", marked.text.text)
        val span = marked.text.spanStyles.single()
        assertEquals(0 to 7, span.start to span.end)
    }

    @Test
    fun coverLeavesWhatAPanelHides() {
        val spot = Rect(10f, 10f, 50f, 30f)
        assertEquals(spot, spot.without(Rect(0f, 40f, 100f, 60f)))
        assertNull(spot.without(Rect(0f, 0f, 100f, 100f)))
        assertEquals(Rect(10f, 10f, 50f, 20f), spot.without(Rect(0f, 20f, 100f, 60f)))
        assertEquals(Rect(30f, 10f, 50f, 30f), spot.without(Rect(0f, 0f, 30f, 60f)))
        // Over a corner, or a band through the middle: the whole of it stays covered.
        assertEquals(spot, spot.without(Rect(40f, 20f, 100f, 60f)))
        assertEquals(spot, spot.without(Rect(0f, 15f, 100f, 20f)))
    }
}
