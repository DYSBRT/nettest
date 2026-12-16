package com.efira.app.map

import com.efira.app.modem.LatLon
import com.efira.app.modem.Sample
import com.efira.app.modem.log.Timed
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackLabelsTest {
    /** One fix per second, moving [north] and [east] degrees per step (0.0001° north ≈ 11 m). */
    private fun walk(count: Int, north: Double, east: Double, from: Long = 0): List<Timed<LatLon>> =
        List(count) { Timed(from + it * 1_000L, LatLon(50.44 + it * north, 8.52 + it * east)) }

    private fun points(json: String) = JSONObject(json).getJSONArray("features").let { array -> List(array.length()) { array.getJSONObject(it).getJSONObject("properties") } }

    private fun sample(at: Long, down: Double?, up: Double?, rsrp: Double?) = Sample(
        at = at, cellId = 1L, rsrp = rsrp, rsrq = null, sinr = null, rssi = null, s1Rsrp = null, s1Sinr = null, s1Rssi = null,
        pusch = null, down = down, up = up, rbs = null, mods = null, ulMods = null, ranks = null,
    )

    @Test
    fun aMovingLabelIsTheReadingOnItsDot() {
        val places = walk(6, north = 0.0001, east = 0.0)
        // A reading a second, each with its own rate: none is averaged with the others.
        val rates = listOf(1.5, 2.0, 200.0, 1166.4, 1123.0, 9.96)
        val samples = rates.mapIndexed { index, rate -> sample(index * 1_000L, rate, if (index == 3) 4.92 else null, null) }
        val points = points(TrackLabels.geoJson(places, samples))
        assertEquals(listOf("1.5", "2", "200", "1166", "1123", "10"), points.map { it.getString("d") })
        // The first reading counts too, and each label is when the phone was there.
        assertEquals(listOf(0L, 1_000L, 2_000L, 3_000L, 4_000L, 5_000L), points.map { it.getLong("t") })
        assertEquals("4.9", points[3].getString("u"))
        assertTrue(points.none { it.has("u") && it !== points[3] })
        assertTrue(points.none { it.has("s") || it.has("v") })
        // Heading north: vertical on the map.
        assertTrue(points.all { it.getDouble("h") < 0 })
    }

    @Test
    fun readingsSharingAFixLabelTheOneDrawnOnTop() {
        val places = listOf(Timed(0L, LatLon(50.44, 8.52)), Timed(2_000L, LatLon(50.4402, 8.52)))
        // Readings every 500 ms: four on the first fix, two on the second; the later dot covers the earlier.
        val samples = listOf(0L, 500L, 1_000L, 1_500L, 2_000L, 2_500L).mapIndexed { index, at -> sample(at, 10.0 + index, null, null) }
        val points = points(TrackLabels.geoJson(places, samples))
        assertEquals(listOf(1_500L, 2_500L), points.map { it.getLong("t") })
        assertEquals(listOf("13", "15"), points.map { it.getString("d") })
    }

    @Test
    fun onlyWhatIsAskedAndMovingDataIsLabelled() {
        val places = walk(5, north = 0.0, east = 0.0002)
        val samples = listOf(
            sample(0L, 80.0, 5.0, -90.0),
            // Idle: background traffic under 0.1 Mbps each way is not a test.
            sample(1_000L, 0.05, 0.02, null),
            sample(2_000L, null, null, null),
            sample(3_000L, 0.05, 30.0, -100.25),
        )
        val points = points(TrackLabels.geoJson(places, samples, { it.rsrp }, down = true, up = false))
        assertEquals(listOf(0L, 3_000L), points.map { it.getLong("t") })
        assertEquals("80", points[0].getString("d"))
        assertEquals("−90.0", points[0].getString("v"))
        assertEquals("−100.3", points[1].getString("v"))
        // UL is not asked for, and the second label has no DL.
        assertTrue(points.none { it.has("u") })
        assertTrue(!points[1].has("d"))
        // Heading east: horizontal on the map.
        assertTrue(points[0].getDouble("h") > 0)
        // No test and no value: no labels.
        assertEquals(MapEngine.EMPTY, TrackLabels.geoJson(places, List(4) { sample(it * 1_000L, 0.01, null, -90.0) }))
    }

    @Test
    fun aStopIsOneLabelWithItsAverages() {
        // Walk in (about 22 m a second), stand for a minute and a half (the fix wanders a couple of metres, unmoved ones
        // are not written for 20 s), walk on.
        val walkIn = walk(3, north = 0.0002, east = 0.0)
        val here = walkIn.last().value
        val standing = listOf(23_000L, 43_000L, 63_000L, 83_000L).mapIndexed { index, at ->
            Timed(at, LatLon(here.lat + 0.00001 * (index % 2), here.lon + 0.00002))
        }
        val walkOut = List(3) { Timed(93_000L + it * 1_000L, LatLon(here.lat + (it + 1) * 0.0002, here.lon)) }
        val places = walkIn + standing + walkOut
        val samples = ArrayList<Sample>()
        for (second in 0..95) {
            val at = second * 1_000L
            val down = when (second) {
                in 10..39 -> 100.0 + (second % 2) * 50.0
                in 60..74 -> 600.0
                else -> 0.02
            }
            samples += sample(at, down, null, if (second in 3..92) -90.0 - (second % 3) else -80.0)
        }
        val points = points(TrackLabels.geoJson(places, samples, { it.rsrp }))
        val stops = points.filter { it.has("s") }
        assertEquals(1, stops.size)
        val stop = stops[0]
        // From the first reading at the fix where the phone stopped to the last before it moved again.
        assertEquals(2_000L, stop.getLong("t"))
        assertEquals("1:30", stop.getString("s"))
        // DL over the time it moved data only: 30 s at 100 and 150 by turns, 15 s at 600, (3 750 + 9 000) / 45.
        assertEquals("283", stop.getString("d"))
        assertEquals(0.0, stop.getDouble("h"), 0.0)
        // Standing labels nothing else; walking does.
        assertTrue(points.filter { !it.has("s") }.all { it.getLong("t") < 2_000L || it.getLong("t") > 92_000L })
        // A stop is placed before a moving label of its zoom.
        assertEquals(stop.getInt("z") * 2, stop.getInt("k"))
    }

    @Test
    fun zoomingInOnlyAddsLabels() {
        // 0.0001° north a second (about 11.1 m) for ten minutes.
        val places = walk(600, north = 0.0001, east = 0.0)
        val samples = List(600) { sample(it * 1_000L, 100.0 + it, null, null) }
        val points = points(TrackLabels.geoJson(places, samples))
        // The first label shows at every zoom. Spacing halves with each zoom: at 50.44° 45 dp is about 34 m at zoom 16,
        // 69 m at 15, so the 6.7 km get about 190 and 98 labels.
        assertEquals(4, points[0].getInt("z"))
        assertTrue(points.count { it.getInt("z") <= 16 } in 184..194)
        assertTrue(points.count { it.getInt("z") <= 15 } in 94..100)
        // Every reading has a label by zoom 19, written as at any zoom: its own rate.
        assertEquals(600, points.size)
        assertTrue(points.all { it.getString("d") == (100 + it.getLong("t") / 1_000).toString() })
        // A recording growing at its end leaves the labels before it as they were.
        val shorter = points(TrackLabels.geoJson(places.take(400), samples.take(400)))
        for (index in shorter.indices) {
            assertEquals(shorter[index].getLong("t"), points[index].getLong("t"))
            assertEquals(shorter[index].getInt("z"), points[index].getInt("z"))
        }
    }

    @Test
    fun textsOfNumbers() {
        assertEquals("−95.3", TrackLabels.valueText(-95.25))
        assertEquals("0.0", TrackLabels.valueText(-0.04))
        assertEquals("14.0", TrackLabels.valueText(14.0))
        assertEquals("10", TrackLabels.rateText(9.96))
        assertEquals("2", TrackLabels.rateText(2.0))
        assertEquals("2.4", TrackLabels.rateText(2.44))
        assertEquals("0.1", TrackLabels.rateText(0.1))
        assertEquals("1166", TrackLabels.rateText(1166.4))
        assertEquals("0:20", TrackLabels.durationText(20_400L))
        assertEquals("1:40", TrackLabels.durationText(100_000L))
        assertEquals("1:02:05", TrackLabels.durationText(3_725_000L))
    }

    @Test
    fun aCellsLabelIsInTheMiddleOfItsStretch() {
        val places = walk(9, north = 0.0001, east = 0.0)
        fun cellSample(at: Long, cell: Long) = Sample(
            at = at, cellId = cell, rsrp = -90.0, rsrq = null, sinr = null, rssi = null, s1Rsrp = null, s1Sinr = null, s1Rssi = null,
            pusch = null, down = null, up = null, rbs = null, mods = null, ulMods = null, ranks = null,
        )
        // Cell 7 for five readings, 8 for three, 7 again for one.
        val cells = listOf(7L, 7L, 7L, 7L, 7L, 8L, 8L, 8L, 7L)
        val view = ModemTrack.build(places, cells.mapIndexed { index, cell -> cellSample(index * 1_000L, cell) }, com.efira.app.core.TrackMetric.CELL, { _, _ -> 0 }, 0)
        assertEquals(listOf(7L, 8L, 7L), view.runs.map { it.cell })
        assertEquals(listOf(5, 3, 1), view.runs.map { it.readings })
        // The first stretch's middle: its third reading's place.
        assertEquals(places[2].value.lat, view.runs[0].lat, 1e-9)
        assertEquals(listOf(0, 1, 0), view.runs.map { it.index })
        val json = JSONObject(TrackLabels.cellsJson(view.runs) { "cell $it" }).getJSONArray("features")
        assertEquals("cell 8", json.getJSONObject(1).getJSONObject("properties").getString("n"))
        assertEquals(3, json.getJSONObject(1).getJSONObject("properties").getInt("k"))
        // When the phone was there: the middle reading's moment, matching the dot under the label.
        assertEquals(listOf(2_000L, 6_000L, 8_000L), List(3) { json.getJSONObject(it).getJSONObject("properties").getLong("t") })
        // Dots know their cells: a box around the first four holds only cell 7.
        assertEquals(setOf(0), view.points.cellsWithin(doubleArrayOf(8.51, 50.43, 8.53, places[3].value.lat)))
        assertEquals(setOf(0, 1), view.points.cellsWithin(doubleArrayOf(8.51, 50.43, 8.53, 50.45)))
    }

    @Test
    fun theSpeedIsTheStraightWayOverTheLastSeconds() {
        // 0.0001° north a second: about 11.1 m/s.
        val places = walk(10, north = 0.0001, east = 0.0)
        val speed = ModemTrack.speedAt(places, 9_500L)
        assertNotNull(speed)
        assertEquals(11.1, speed!!, 0.2)
        // A fix 5–25 s old and none since: the phone stood still (the session writes no unmoved fix).
        assertEquals(0.0, ModemTrack.speedAt(places, 20_000L)!!, 0.0)
        // Older, or before any fix: unknown.
        assertNull(ModemTrack.speedAt(places, 40_000L))
        assertNull(ModemTrack.speedAt(places, -1L))
        // A held moment mid-walk uses the fixes before it.
        assertEquals(11.1, ModemTrack.speedAt(places, 4_000L)!!, 0.2)
    }

    @Test
    fun theWayAtAFix() {
        assertEquals(1.0, TrackLabels.axisAt(walk(9, north = 0.0, east = 0.0002), 4), 1e-6)
        assertEquals(-1.0, TrackLabels.axisAt(walk(9, north = 0.0002, east = 0.0), 4), 1e-6)
        // Diagonal (on the ground, not in degrees): neither.
        val diagonal = walk(9, north = 0.0001, east = 0.0001 / Math.cos(Math.toRadians(50.44)))
        assertEquals(0.0, TrackLabels.axisAt(diagonal, 4), 0.01)
        // Standing (GPS wander of a metre): no direction.
        val standing = List(9) { Timed(it * 1_000L, LatLon(50.44 + (it % 2) * 0.000005, 8.52)) }
        assertEquals(0.0, TrackLabels.axisAt(standing, 4), 1e-9)
    }
}
