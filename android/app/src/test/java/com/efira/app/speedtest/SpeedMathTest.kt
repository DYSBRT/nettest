package com.efira.app.speedtest

import com.efira.app.modem.Rat
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class SpeedMathTest {
    @Test
    fun interquartileMeanLeavesOutAQuarterAtEachEnd() {
        // 8 pings: the 2 best and the 2 worst are left out.
        val sorted = listOf(10.0, 11.0, 12.0, 13.0, 14.0, 15.0, 90.0, 400.0)
        assertEquals(13.5, Meter.interquartileMean(sorted), 1e-9)
    }

    @Test
    fun interquartileMeanOfAFewIsTheirMean() {
        assertEquals(20.0, Meter.interquartileMean(listOf(10.0, 20.0, 30.0)), 1e-9)
        assertEquals(7.0, Meter.interquartileMean(listOf(7.0)), 1e-9)
    }

    /** Readings every [Meter.STEP_MS] up to [endMs] at [early] bit/s, from [changeMs] on at [late]. */
    private fun points(endMs: Long, changeMs: Long, early: Double, late: Double): List<Pair<Long, Long>> =
        (0..endMs step Meter.STEP_MS).map { at ->
            val bits = minOf(at, changeMs) / 1000.0 * early + maxOf(0L, at - changeMs) / 1000.0 * late
            at to (bits / 8).toLong()
        }

    @Test
    fun aTestOfSpeedtestsLengthShowsTheResultSoFar() {
        // A usual 5–15 s test: past the first second, the result leaves out the warm-up (a quarter, up to 5 s).
        for (now in 1400L..20_000L step Meter.STEP_MS) {
            val from = minOf(now / 4, 5_000L)
            assertEquals(null, Meter.shownFrom(now, from, 0L, ownFigure = false))
            assertEquals(null, Meter.shownFrom(now, from, 0L, ownFigure = true))
        }
        // In the first second: that second's own speed, except with a provider's own figure.
        assertEquals(0L, Meter.shownFrom(1000L, 250L, 0L, ownFigure = false))
        assertEquals(null, Meter.shownFrom(1000L, 250L, 0L, ownFigure = true))
    }

    @Test
    fun aLongTestShowsTheLastFifteenSeconds() {
        // On Vodafone: B8 alone ~21 Mbit/s for 48 s, then B3 + B8 ~215 Mbit/s.
        val points = points(62_000L, 48_000L, 21e6, 215e6)
        val from = 5_000L
        val shownFrom = Meter.shownFrom(62_000L, from, 0L, ownFigure = false)
        assertEquals(62_000L - Meter.SHOWN_MS, shownFrom)
        // 1 s at 21 and 14 s at 215: 202 Mbit/s, while the cumulative result is still 68.6.
        assertEquals((21e6 + 14 * 215e6) / 15, Meter.result(points, shownFrom!!, 0L), 1e5)
        assertEquals((43 * 21e6 + 14 * 215e6) / 57, Meter.result(points, from, 0L), 1e5)
        // Same for a provider's long tests.
        assertEquals(62_000L - Meter.SHOWN_MS, Meter.shownFrom(62_000L, from, 0L, ownFigure = true))
    }

    @Test
    fun shortCurvesAreKept() {
        val curve = List(150) { it.toFloat() }
        assertEquals(curve, SpeedResult.squeeze(curve))
    }

    @Test
    fun longCurvesAreSqueezedKeepingTheUnknownStart() {
        // Two minutes of upload: the first second (5 points) has no speed.
        val curve = List(5) { Meter.UNKNOWN } + List(595) { 40f }
        val squeezed = SpeedResult.squeeze(curve)
        assertEquals(150, squeezed.size)
        assertEquals(Meter.UNKNOWN, squeezed[0])
        // The second bucket has one unknown and three known points: the mean of the known.
        assertEquals(40f, squeezed[1])
        assertEquals(40f, squeezed.last())
    }

    @Test
    fun aResultStoppedByHandKeepsItsMark() {
        fun result(stopped: Boolean) = SpeedResult(
            at = 1L, server = "Test", serverKind = ServerKind.CLOUDFLARE, where = null, transport = Transport.CELLULAR,
            pingMs = 20.0, jitterMs = 1.0, downBps = 100e6, upBps = null, downPingMs = null, downJitterMs = null,
            upPingMs = null, upJitterMs = null, downPeakBps = null, upPeakBps = null, downAverageBps = null, upAverageBps = null,
            bytes = 1, streams = 4, upStreams = null, autoStreams = false, downMs = 1_800_000, upMs = null, cell = null,
            cellCount = 0, downCurve = emptyList(), upCurve = emptyList(), stopped = stopped,
        )
        assertEquals(true, SpeedResult.fromJson(result(true).toJson())!!.stopped)
        // Not written for a completed test; older history reads as not stopped.
        assertEquals(null, result(false).toJson()["stopped"])
        assertEquals(false, SpeedResult.fromJson(result(false).toJson())!!.stopped)
    }

    private fun cell(pci: Int, cellId: Long?) = TestCell(
        rat = Rat.LTE, mode = "LTE", slot = 0, operator = null, band = "B3", nrBand = null, arfcn = 1300, pci = pci,
        enb = null, localCell = null, cellId = cellId, rsrp = null, sinr = null, station = null,
    )

    @Test
    fun eachCellKeepsItsTimeAndTrafficEachWay() {
        var now = 0L
        val moved = AtomicLong()
        val timeline = CellTimeline(moved) { now }
        val a = cell(120, 1001)
        val b = cell(121, 1002)
        // The download: 10 s on A (1 MB), 10 s on B (2 MB).
        timeline.on(a.key)
        timeline.measure(upload = false)
        now = 10_000; moved.set(1_000_000)
        timeline.on(b.key)
        now = 20_000; moved.set(3_000_000)
        timeline.measure(null)
        // Upload, counted from 0 again: 4 s on B (0.5 MB), 5 s back on A (0.3 MB).
        now = 21_000; moved.set(0)
        timeline.measure(upload = true)
        now = 25_000; moved.set(500_000)
        timeline.on(a.key)
        now = 30_000; moved.set(800_000)
        timeline.measure(null)

        val shares = timeline.shares(mapOf(a.key to a, b.key to b), withUpload = true)
        assertEquals(listOf(a.key, b.key), shares.map { it.cell.key })
        val (onA, onB) = shares
        assertEquals(10_000L, onA.downMs)
        assertEquals(1_000_000L, onA.downBytes)
        assertEquals(5_000L, onA.upMs)
        assertEquals(300_000L, onA.upBytes)
        assertEquals(10_000L, onB.downMs)
        assertEquals(2_000_000L, onB.downBytes)
        assertEquals(4_000L, onB.upMs)
        assertEquals(500_000L, onB.upBytes)
        assertEquals(1.6e6, onB.downBps!!, 1.0)
        assertEquals(0.48e6, onA.upBps!!, 1.0)
        // Stopped before the upload had a speed: download only.
        val down = timeline.shares(mapOf(a.key to a, b.key to b), withUpload = false)
        assertEquals(listOf(0L, 0L), down.map { it.upMs })
        assertEquals(null, down[0].upBps)
    }

    @Test
    fun aCellReadBeforeItsIdentityGoesWithIt() {
        var now = 0L
        val timeline = CellTimeline(AtomicLong()) { now }
        val early = cell(120, null)
        val known = cell(120, 1001)
        timeline.measure(upload = false)
        timeline.on(early.key)
        now = 2_000
        timeline.on(known.key)
        now = 10_000
        timeline.measure(null)
        val shares = timeline.shares(mapOf(early.key to early, known.key to known), withUpload = true)
        assertEquals(1, shares.size)
        assertEquals(known.key, shares[0].cell.key)
        assertEquals(10_000L, shares[0].downMs)
    }

    @Test
    fun theCellsGoIntoTheHistoryAndBack() {
        val shares = listOf(CellShare(cell(120, 1001), 10_000, 1_000_000, 5_000, 300_000), CellShare(cell(121, 1002), 4_000, 500_000, 0, 0))
        val result = SpeedResult(
            at = 1L, server = "Test", serverKind = ServerKind.CLOUDFLARE, where = null, transport = Transport.CELLULAR,
            pingMs = 20.0, jitterMs = 1.0, downBps = 100e6, upBps = 10e6, downPingMs = null, downJitterMs = null,
            upPingMs = null, upJitterMs = null, downPeakBps = null, upPeakBps = null, downAverageBps = null, upAverageBps = null,
            bytes = 1, streams = 4, upStreams = null, autoStreams = false, downMs = 14_000, upMs = 5_000, cell = shares[0].cell,
            cellCount = 2, downCurve = emptyList(), upCurve = emptyList(), cells = shares,
        )
        val back = SpeedResult.fromJson(result.toJson())!!.cells
        assertEquals(shares.map { it.cell.key }, back.map { it.cell.key })
        assertEquals(listOf(10_000L, 4_000L), back.map { it.downMs })
        assertEquals(listOf(300_000L, 0L), back.map { it.upBytes })
        // A result stored before this list existed: empty.
        assertEquals(emptyList<CellShare>(), SpeedResult.fromJson(result.toJson().let { JsonObject(it - "cellShares") })!!.cells)
    }

    @Test
    fun aCellIsTitledAsTheModemsTitleNamesItsMode() {
        fun title(rat: Rat, mode: String?, vararg bands: String) = com.efira.app.ui.speedtest.cellTitle(
            TestCell(
                rat = rat, mode = mode, slot = 0, operator = null, band = bands.firstOrNull(), nrBand = null, arfcn = 1300, pci = 1,
                enb = null, localCell = null, cellId = 1, rsrp = null, sinr = null, station = null, bands = bands.toList(),
            ),
        )
        assertEquals("LTE 3xCA · B3 + B20 + B7", title(Rat.LTE, "LTE-A", "B3", "B20", "B7"))
        assertEquals("LTE · B3", title(Rat.LTE, "LTE", "B3"))
        // Android reports aggregation but the carriers are unread (no root).
        assertEquals("LTE CA · B3", title(Rat.LTE, "LTE-A", "B3"))
        assertEquals("NR-NSA 1+2CA · B3 + B20 + n78", title(Rat.LTE, "5G NSA", "B3", "B20", "n78"))
        // NR-DC: the master group's carriers, then the secondary group's (Verizon: n77 and seven n261).
        val dc = TestCell(
            rat = Rat.NR, mode = "5G SA", slot = 0, operator = null, band = "n77", nrBand = null, arfcn = 647328, pci = 522, enb = null, localCell = null,
            cellId = 1, rsrp = null, sinr = null, station = null, bands = listOf("n77") + List(7) { "n261" }, scg = 7,
        )
        assertEquals("NR-DC 1+7CA · n77 + n261 + n261 + n261 + n261 + n261 + n261 + n261", com.efira.app.ui.speedtest.cellTitle(dc))
        assertEquals(7, TestCell.fromJson(dc.toJson())?.scg)
        // One carrier in each group: no count.
        val single = TestCell(
            rat = Rat.NR, mode = "5G SA", slot = 0, operator = null, band = "n77", nrBand = null, arfcn = 647328, pci = 522, enb = null, localCell = null,
            cellId = 1, rsrp = null, sinr = null, station = null, bands = listOf("n77", "n261"), scg = 1,
        )
        assertEquals("NR-DC · n77 + n261", com.efira.app.ui.speedtest.cellTitle(single))
        assertEquals("NR-NSA · B3 + n78", title(Rat.LTE, "5G NSA", "B3", "n78"))
        // NR leg unread.
        assertEquals("NR-NSA 1+2CA · B3 + B20", title(Rat.LTE, "5G NSA", "B3", "B20"))
        assertEquals("NR-SA 2xCA · n78 + n28", title(Rat.NR, "5G SA", "n78", "n28"))
        assertEquals("NR-SA · n78", title(Rat.NR, "5G SA", "n78"))
        assertEquals("WCDMA", title(Rat.WCDMA, "3G"))
    }
}
