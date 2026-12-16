package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Test

class ComboRateTest {
    private fun lte(band: Int, cls: Char, layers: List<Int>, ul: Char? = null, qam: List<Int> = emptyList()) =
        ComboBand(band = band, nr = false, dlClass = cls, dlLayers = layers, ulClass = ul, ulLayers = if (ul != null) listOf(1) else emptyList(), ulQam = qam)

    private fun nr(band: Int, layers: List<Int>, mhz: List<Int> = emptyList(), ul: Char? = null, ulLayers: List<Int> = listOf(1), dlQam: List<Int> = emptyList()) =
        ComboBand(band = band, nr = true, dlClass = 'A', dlLayers = layers, ulClass = ul, ulLayers = if (ul != null) ulLayers else emptyList(), dlMhz = mhz, dlQam = dlQam)

    @Test
    fun anLteCarrierOf20MhzFourLayers256QamIsAbout400() {
        // 3GPP peak for 20 MHz, 4×4, 256-QAM is 391.7 Mbit/s; the app's factors give 398.
        assertEquals(397.6, ComboRate.dlMbps(CaCombo(listOf(lte(3, 'A', listOf(4))))), 0.5)
    }

    @Test
    fun twoLayersOnTwentyMhz() {
        assertEquals(211.7, ComboRate.dlMbps(CaCombo(listOf(lte(20, 'A', listOf(2))))), 0.5)
    }

    @Test
    fun aClassCCarrierAddsEachOfItsCarriers() {
        val one = ComboRate.dlMbps(CaCombo(listOf(lte(3, 'A', listOf(4)))))
        val c = ComboRate.dlMbps(CaCombo(listOf(lte(3, 'C', listOf(4, 2)))))
        assertEquals(one + 211.7, c, 0.5)
    }

    @Test
    fun n78Of100MhzFourLayersIsAbout1700ByTheUsualFrame() {
        // 74 % downlink (DDDSU or DDDDDDDSUU, counting the special slot's DL symbols).
        assertEquals(1685.2, ComboRate.dlMbps(CaCombo(listOf(nr(78, listOf(4), listOf(100))))), 1.0)
        // Unknown width: the band's widest common one.
        assertEquals(1685.2, ComboRate.dlMbps(CaCombo(listOf(nr(78, listOf(4))))), 1.0)
    }

    @Test
    fun aCarrierWith1024QamCountsTenBitsASymbol() {
        // A UE capability's n78 with pdsch-1024QAM-FR1-r17: 25 % more than at 256-QAM; n1 beside it stays at 256.
        val at256 = ComboRate.dlMbps(CaCombo(listOf(nr(78, listOf(4), listOf(100)))))
        val at1024 = ComboRate.dlMbps(CaCombo(listOf(nr(78, listOf(4), listOf(100), dlQam = listOf(1024)))))
        assertEquals(at256 * 1.25, at1024, 0.5)
        val combo = CaCombo(listOf(nr(1, listOf(4), listOf(20)), nr(78, listOf(4), listOf(100), dlQam = listOf(1024))))
        assertEquals(listOf(1024, 256), ComboRate.summary(listOf(combo)).dlQam)
    }

    @Test
    fun ltePeakKeeps1024QamWithinThePhonesLimit() {
        // 1A⁴ 3A⁴ 7A⁴ 20A² 28A² with 1024-QAM on all: 16 layers. Scaling 1.25, 18 weighted layers: 1.25·W + (16 − W) ≤ 18
        // lets W = 8 layers switch — both two-layer carriers and one four-layer one, as LTE layers add up less than
        // linearly (two give 1.91×, four 3.59×).
        fun qam(band: Int, layers: Int) = ComboBand(band = band, nr = false, dlClass = 'A', dlLayers = listOf(layers), ulClass = null, ulLayers = emptyList(), dlQam = listOf(1024))
        val bands = listOf(qam(1, 4), qam(3, 4), qam(7, 4), qam(20, 2), qam(28, 2))
        val four = ComboRate.carrier(ComboRate.Rat.LTE, true, null, 20, 4, 256)
        val two = ComboRate.carrier(ComboRate.Rat.LTE, true, null, 20, 2, 256)
        val plain = 3 * four + 2 * two
        val limited = CaCombo(bands, qam1024Limit = Qam1024Limit(1.25, 18))
        assertEquals(plain + (four + 2 * two) * 0.25, ComboRate.dlMbps(limited), 0.01)
        // More layers than the weighted ones: no carrier can take 1024-QAM.
        assertEquals(plain, ComboRate.dlMbps(CaCombo(bands, qam1024Limit = Qam1024Limit(1.25, 14))), 0.01)
        // Scaling 1: all or none by the sum of layers alone.
        assertEquals(plain * 1.25, ComboRate.dlMbps(CaCombo(bands, qam1024Limit = Qam1024Limit(1.0, 16))), 0.01)
        // No limit stated: every carrier.
        assertEquals(plain * 1.25, ComboRate.dlMbps(CaCombo(bands)), 0.01)
        try {
            Qam1024.use = Qam1024Use.ALL
            assertEquals(plain * 1.25, ComboRate.dlMbps(limited), 0.01)
            Qam1024.use = Qam1024Use.NONE
            assertEquals(plain, ComboRate.dlMbps(limited), 0.01)
        } finally {
            Qam1024.use = Qam1024Use.LIMIT
        }
    }

    @Test
    fun anNrCarrierOn1024QamTakesItsScalingFactorWhereThatGains() {
        val at256 = ComboRate.dlMbps(CaCombo(listOf(nr(78, listOf(4), listOf(100)))))
        fun scaled(scale: Double) = ComboRate.dlMbps(CaCombo(listOf(nr(78, listOf(4), listOf(100), dlQam = listOf(1024)).copy(qam1024Scale = scale))))
        // 0.8 × 10 bits is 8: no more than 256-QAM; 0.4 would be less, so 256-QAM stays.
        assertEquals(at256, scaled(0.8), 0.5)
        assertEquals(at256, scaled(0.4), 0.5)
        try {
            Qam1024.use = Qam1024Use.ALL
            assertEquals(at256 * 1.25, scaled(0.8), 0.5)
        } finally {
            Qam1024.use = Qam1024Use.LIMIT
        }
    }

    @Test
    fun theWholeFrameCountsEverySlot() {
        TddFrames.chosen = mapOf("n78" to TddFrame.MAX, "B41" to TddFrame.MAX)
        try {
            assertEquals(2426.8, ComboRate.dlMbps(CaCombo(listOf(nr(78, listOf(4), listOf(100))))), 1.0)
            assertEquals(397.6, ComboRate.dlMbps(CaCombo(listOf(lte(41, 'A', listOf(4))))), 0.5)
            assertEquals(61.6, ComboRate.ulMbps(CaCombo(listOf(lte(41, 'A', listOf(4), ul = 'A')))), 0.5)
        } finally {
            TddFrames.chosen = emptyMap()
        }
    }

    @Test
    fun aTddBandTakesItsFramesShareEachWay() {
        TddFrames.chosen = mapOf("B41" to TddFrame.LTE_2, "n41" to TddFrame.NR_DDDSUDDSUU)
        try {
            // Config 2: 6 DL and 2 special subframes of 10 (special config 7: a 0.75 transport block); 2 UL.
            assertEquals(397.6 * 0.75, ComboRate.dlMbps(CaCombo(listOf(lte(41, 'A', listOf(4))))), 0.5)
            assertEquals(98.0 * 0.2, ComboRate.ulMbps(CaCombo(listOf(lte(41, 'A', listOf(4), ul = 'A')))), 0.5)
            // DDDSUDDSUU: 5 DL and 2 special of 10, 3 UL.
            assertEquals(2268.5 * (5 + 20 / 14.0) / 10, ComboRate.dlMbps(CaCombo(listOf(nr(41, listOf(4), listOf(100))))), 1.0)
        } finally {
            TddFrames.chosen = emptyMap()
        }
    }

    @Test
    fun laaAndFddTakeNoFrame() {
        // LTE band 46 (LAA) is downlink-only beside a licensed carrier: no frame of its own.
        assertEquals(null, ComboRate.frame(lte(46, 'A', listOf(4))))
        assertEquals(397.6, ComboRate.dlMbps(CaCombo(listOf(lte(46, 'A', listOf(4))))), 0.5)
        assertEquals(null, ComboRate.frame(lte(3, 'A', listOf(4))))
        assertEquals(TddFrame.LTE_2.rat, ComboRate.frame(lte(41, 'A', listOf(4)))?.rat)
        // A band's choices: its RAT's frames plus the whole frame.
        assertEquals(listOf(TddFrame.FR2_DDDSU, TddFrame.FR2_DDSU, TddFrame.MAX), TddFrames.choices(nr(260, listOf(2))))
    }

    @Test
    fun eachBandStartsFromWhatOperatorsRunMost() {
        assertEquals(TddFrame.NR_DDDSU, TddFrames.of(nr(78, listOf(4))))
        assertEquals(TddFrame.NR_7D2U, TddFrames.of(nr(41, listOf(4))))
        assertEquals(TddFrame.NR_7D2U, TddFrames.of(nr(77, listOf(4))))
        assertEquals(TddFrame.NR_DDDSUDDSUU, TddFrames.of(nr(79, listOf(4))))
        assertEquals(TddFrame.LTE_2, TddFrames.of(lte(48, 'A', listOf(4))))
        assertEquals(TddFrame.FR2_DDDSU, TddFrames.of(nr(258, listOf(2))))
        // Every common operator pattern gives about 3/4 downlink; China's dual-period one about 2/3.
        for (frame in listOf(TddFrame.LTE_2, TddFrame.NR_DDDSU, TddFrame.NR_7D2U, TddFrame.FR2_DDDSU)) assertEquals(frame.title, 0.745, frame.down, 0.006)
        assertEquals(0.643, TddFrame.NR_DDDSUDDSUU.down, 0.001)
    }

    @Test
    fun theUplinkTakesOnlyTheBandsGoingUp() {
        val combo = CaCombo(listOf(lte(3, 'A', listOf(4), ul = 'A'), lte(7, 'A', listOf(4))))
        // 20 MHz, one layer, 256-QAM when the modem doesn't say.
        assertEquals(98.0, ComboRate.ulMbps(combo), 0.5)
    }

    @Test
    fun theUplinkTakesTheModemsModulation() {
        val combo = CaCombo(listOf(lte(3, 'A', listOf(4), ul = 'A', qam = listOf(64))))
        assertEquals(73.5, ComboRate.ulMbps(combo), 0.5)
        assertEquals(listOf(64), ComboRate.summary(listOf(combo)).ulQam)
    }

    @Test
    fun aSwitchedUplinkIsItsBestBandAlone() {
        // The SM8850's n3A-n78A with UL Tx switching, 2T2T: n3 at 50 MHz with two layers transmits alone, not
        // alongside n78's two.
        val bands = listOf(nr(3, listOf(4), listOf(50), ul = 'A', ulLayers = listOf(2)), nr(78, listOf(4), listOf(100), ul = 'A', ulLayers = listOf(2)))
        val switched = CaCombo(bands, ulSwitched = true)
        val together = CaCombo(bands)
        val n3 = ComboRate.ulMbps(CaCombo(bands.take(1)))
        val n78 = ComboRate.ulMbps(CaCombo(bands.drop(1)))
        assertEquals(n3 + n78, ComboRate.ulMbps(together), 0.01)
        assertEquals(maxOf(n3, n78), ComboRate.ulMbps(switched), 0.01)
        assertEquals(527.0, ComboRate.ulMbps(switched), 0.5)
        assertEquals(1, switched.ulCarriers)
        assertEquals(2, switched.ulStreams)
        assertEquals(2, together.ulCarriers)
        assertEquals(4, together.ulStreams)
        // n78's 100 MHz × 2 layers, not both bands' 300.
        assertEquals(200, ComboRate.ulCapacity(switched))
        assertEquals(300, ComboRate.ulCapacity(together))
        val summary = ComboRate.summary(listOf(switched))
        assertEquals(1, summary.ulCarriers)
        assertEquals(2, summary.ulLayers)
        assertEquals(527.0, summary.ulPeak, 0.5)
        // Switching holds whatever the band order.
        assertEquals(true, CaCombo(bands.reversed(), ulSwitched = true).ordered().ulSwitched)
    }

    @Test
    fun aRateIsWrittenShort() {
        assertEquals("398M", ComboRate.short(397.6))
        assertEquals("1.2G", ComboRate.short(1218.0))
        assertEquals("1.0G", ComboRate.short(999.6))
        assertEquals("2.4G", ComboRate.short(2426.8))
        assertEquals("1.7G", ComboRate.short(1685.2))
    }

    @Test
    fun theSummaryTakesTheMostOfEach() {
        val a = CaCombo(listOf(lte(3, 'A', listOf(4), ul = 'A'), lte(7, 'A', listOf(4))))
        val b = CaCombo(listOf(lte(1, 'A', listOf(2)), nr(78, listOf(4), ul = 'A', ulLayers = listOf(2))))
        val summary = ComboRate.summary(listOf(a, b))
        assertEquals(2, summary.count)
        assertEquals(2, summary.dlCarriers)
        assertEquals(8, summary.dlLayers)
        assertEquals(listOf(256), summary.dlQam)
        assertEquals(listOf(256), summary.ulQam)
        // n78 at 100 MHz × 4 layers and B1 at 20 × 2.
        assertEquals(440, summary.dlCapacity)
        assertEquals(ComboRate.dlMbps(b), summary.dlPeak, 0.01)
    }
}
