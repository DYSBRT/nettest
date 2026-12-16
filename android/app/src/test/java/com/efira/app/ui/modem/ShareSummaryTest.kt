package com.efira.app.ui.modem

import com.efira.app.modem.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Shares under a chart: averaged over its span, each reading weighted by the time since the previous one. */
class ShareSummaryTest {
    private fun sample(at: Long, mods: List<Long>?) = Sample(
        at = at, cellId = null, rsrp = null, rsrq = null, sinr = null, rssi = null, s1Rsrp = null, s1Sinr = null, s1Rssi = null,
        pusch = null, down = null, up = null, rbs = null, mods = mods, ulMods = null, ranks = null,
    )

    private val qam64 = listOf(0L, 0, 10, 0, 0)
    private val qam256 = listOf(0L, 0, 0, 10, 0)
    private val parts = listOf<(Sample) -> Double?>({ share(it.mods, 2) }, { share(it.mods, 3) })

    @Test
    fun halfAMinuteOfEachIsHalfOfEach() {
        // One reading per second: 256QAM for the first 30 s of the minute, then 64QAM.
        val history = (0..60).map { second -> sample(second * 1000L, if (second <= 30) qam256 else qam64) }
        val (share64, share256) = averageShares(history, 0, parts)!!
        assertEquals(50.0, share64, 1e-9)
        assertEquals(50.0, share256, 1e-9)
    }

    @Test
    fun readingsWeighByTheirTime() {
        // Four readings per second on 64QAM, one per 5 s on 256QAM before: time counts, not the number of readings.
        val history = (0..6).map { sample(it * 5_000L, qam256) } + (1..120).map { sample(30_000 + it * 250L, qam64) }
        val (share64, share256) = averageShares(history, 0, parts)!!
        assertEquals(50.0, share64, 1e-9)
        assertEquals(50.0, share256, 1e-9)
    }

    @Test
    fun onlyTheTimeInSightCounts() {
        // Two minutes of history, the chart spans the last one: the first minute's 256QAM is out of range.
        val history = (0..120).map { second -> sample(second * 1000L, if (second <= 60) qam256 else qam64) }
        val (share64, share256) = averageShares(history, 60_000, parts)!!
        assertEquals(100.0, share64, 1e-9)
        assertEquals(0.0, share256, 1e-9)
        // A reading straddling the edge counts only for its part after it.
        val (edge64, edge256) = averageShares(listOf(sample(0, qam256), sample(4_000, qam256), sample(5_000, qam64)), 3_000, parts)!!
        assertEquals(50.0, edge64, 1e-9)
        assertEquals(50.0, edge256, 1e-9)
    }

    @Test
    fun idleReadingsAndGapsWeighNothing() {
        // No readings for 20 s, then 10 s of 64QAM: those 10 s are the whole.
        val history = listOf(sample(0, qam64)) + (1..10).map { sample(it * 1000L, qam64) } +
            (11..30).map { sample(it * 1000L, listOf(0L, 0, 0, 0, 0)) } + sample(40_000, qam256)
        val (share64, share256) = averageShares(history, 0, parts)!!
        assertEquals(100.0, share64, 1e-9)
        assertEquals(0.0, share256, 1e-9)
        assertNull(averageShares(listOf(sample(0, null), sample(1_000, null)), 0, parts))
        assertNull(averageShares(listOf(sample(0, qam64)), 0, parts))
    }
}
