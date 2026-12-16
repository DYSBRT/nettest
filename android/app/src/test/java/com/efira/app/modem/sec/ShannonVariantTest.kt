package com.efira.app.modem.sec

import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.qc.ComboBand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An Exynos 5300's hardware variant checked against what the phone sent: a smaller variant (bit 3) and a bigger one
 * (bit 1) sharing most combinations, as a series file has them.
 */
class ShannonVariantTest {
    /** "B1A^" = LTE band 1, class A, with uplink; "n78A" = NR n78, class A, downlink only. */
    private fun combo(vararg bands: String) = CaCombo(bands.map { text ->
        val ul = text.endsWith("^")
        val core = text.removeSuffix("^")
        ComboBand(core.drop(1).dropLast(1).toInt(), core.startsWith("n"), core.last(), listOf(2), if (ul) 'A' else null, if (ul) listOf(1) else emptyList())
    })

    private val both = 1L shl 1 or (1L shl 3)
    private val bigOnly = 1L shl 1
    private val smallOnly = 1L shl 3

    private val endc = listOf(
        combo("B1A^", "B3A", "n78A") to both,
        combo("B1A", "B3A^", "n78A") to both,
        combo("B3A^", "n78A") to both,
        combo("B1A^", "n78A") to both,
        combo("B20A^", "n78A") to smallOnly,
        combo("B1A^", "B3A", "B7A", "n78A") to bigOnly,
    )
    private val nrca = listOf(
        combo("n78A^") to both,
        combo("n1A^", "n78A") to both,
        combo("n1A^", "n3A", "n78A") to bigOnly,
    )

    private fun log(endc: List<Pair<CaCombo, Long>>, nrca: List<Pair<CaCombo, Long>>) =
        UeCapConfig.NrFile(1, 16, endc.map { it.first }, nrca.map { it.first }, emptySet(), endc.map { it.second }, nrca.map { it.second })

    /** What the smaller variant sends: every combination of its own that isn't another's fallback, and some fallbacks. */
    private val sentEndc = listOf(combo("B1A^", "B3A", "n78A"), combo("B1A", "B3A^", "n78A"), combo("B20A^", "n78A"), combo("B3A^", "n78A"))
    private val sentNrca = listOf(combo("n1A^", "n78A"), combo("n78A^"))

    @Test
    fun theVariantThatSentTheListsFits() {
        assertTrue(ShannonVariant.confirms(log(endc, nrca), 3, sentEndc, sentNrca, emptyList(), emptyList()))
    }

    @Test
    fun aBiggerVariantDoesNotFit() {
        // Its 4-band EN-DC and 3-band NR CA would have been sent, and it has no B20 + n78.
        assertFalse(ShannonVariant.confirms(log(endc, nrca), 1, sentEndc, sentNrca, emptyList(), emptyList()))
        // Even with the B20 combination its own too: what it has beyond was not sent.
        val shared = endc.map { (combo, variants) -> combo to if (variants == smallOnly) both else variants }
        assertFalse(ShannonVariant.confirms(log(shared, nrca), 1, sentEndc, sentNrca, emptyList(), emptyList()))
    }

    @Test
    fun aSmallerVariantDoesNotFit() {
        val smaller = endc.map { (combo, variants) -> combo to if (combo.bands.size == 2) variants or (1L shl 5) else variants }
        assertFalse(ShannonVariant.confirms(log(smaller, nrca), 5, sentEndc, sentNrca, emptyList(), emptyList()))
    }

    @Test
    fun onlyTheBandsTheNetworkAskedAboutCount() {
        // Asked about B1, B3 and n78: the B20, B7 and n1 combinations are out of it on both sides.
        val endcAsked = sentEndc.filter { combo -> combo.bands.none { it.band == 20 } } + combo("B1A^", "n78A")
        val nrcaAsked = listOf(combo("n78A^"))
        assertTrue(ShannonVariant.confirms(log(endc, nrca), 3, endcAsked, nrcaAsked, listOf(1, 3), listOf(78)))
        // There the bigger variant looks the same: telling them apart is left to the model code.
        assertTrue(ShannonVariant.confirms(log(endc, nrca), 1, endcAsked, nrcaAsked, listOf(1, 3), listOf(78)))
        // Unless it has a combination of the asked bands that wasn't sent.
        val more = endc + (combo("B1A^", "B3C", "n78A") to bigOnly)
        assertFalse(ShannonVariant.confirms(log(more, nrca), 1, endcAsked, nrcaAsked, listOf(1, 3), listOf(78)))
    }

    @Test
    fun aListTheAnswerDoesNotCarryIsNotCompared() {
        // An answer with NR alone (the network asked no EN-DC): the EN-DC side isn't held against the variant.
        val nr = listOf(combo("n1A^", "n78A"), combo("n78A^"), combo("n1A", "n78A^"), combo("n1A^"), combo("n78A", "n1A"))
        val nrLog = nr.map { it to smallOnly }
        assertTrue(ShannonVariant.confirms(log(endc, nrLog), 3, emptyList(), nr, emptyList(), emptyList()))
    }

    @Test
    fun tooFewCombinationsTellNothing() {
        assertFalse(ShannonVariant.confirms(log(endc, nrca), 3, sentEndc.take(2), sentNrca.take(1), emptyList(), emptyList()))
    }

    @Test
    fun aFallbackIsWithinTheCombinationItComesFrom() {
        assertTrue(ShannonVariant.within(combo("B3A^", "n78A"), combo("B1A", "B3A^", "n78A")))
        // Uplink on another band: a combination of its own, not a fallback.
        assertFalse(ShannonVariant.within(combo("B3A^", "n78A"), combo("B1A^", "B3A", "n78A")))
        assertTrue(ShannonVariant.within(combo("B3A", "n78A"), combo("B3C", "n78A")))
        assertFalse(ShannonVariant.within(combo("B3C", "n78A"), combo("B3A", "n78A")))
        assertEquals(3, ShannonVariant.maximal(sentEndc).size)
    }

    @Test
    fun modelCodesAreGoogleFiveCharacterCodesWithTheBitsInUse() {
        val used = setOf(0, 1, 2, 3, 4, 5, 8, 9, 10, 11, 12, 13, 14)
        for ((code, bit) in ShannonVariant.BIT) {
            assertTrue(code, Regex("G[0-9A-Z]{4}").matches(code))
            assertTrue("$code → $bit", bit in used)
        }
    }
}
