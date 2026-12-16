package com.efira.app.modem.mtk

import com.efira.app.modem.CellRole
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.RadioSnapshot
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import com.efira.app.modem.qc.hexToBytes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How long a carrier is held after the modem stops measuring it (MtkNr.measuring), on Dimensity 8400 measurements
 * (vodafone.de: NR n3 598 + n78 625 on NSA; LTE 9460/318 + 1801/108).
 */
class MtkHoldTest {
    private val nrPrimary = "114c0000180a01902956019031d2080fa201a7d8065602000eb0c500010000009a170000020100009bff9bff99ff0000f5f4f500a7ffa7ffa5ff0000070407009bff99ffa7ffa5fff4f50407"
    private val nrSecondary = "114c0000180a01902956019045d2080fa201aad806718a0040988913010000009c0f0000000100008dff8dff8cff0000f4f4f2009aff9aff9aff0000020200008fff8cff9bff9afff4f20400"
    private val ltePrimary = "11dc0000180a017029e601704cfe0a0fa201d2cd083e0100f42400102e9b6003fff3f3f39aff9aff97ffa5ffa5ffa2ff0a0a0800b5ffb9ffff7fff7f0000ffff8eff8eff8eff00008eff8eff8cff99ff99ff95fff3f3f300a6ffa6ffa2ff0a0a09008eff8eff8cff99ff99ff95fff3f3f300a5ffa5ffa2ff0a0a090034936003fff4f4f49aff9aff97ffa4ffa4ffa1ff0a0a0900adffafffff7fff7f0000ffff8dff8dff8cff00008cff8cff8cff99ff99ff95fffafaf7009fff9fff9dff0c0c09008cff8cff8bff97ff97ff95fff4f4f300a3ffa3ffa2ff0a0a0900"
    private val lteSecondary = "117c0000180a0170298601704cfe0a0fa201d3cd086c02000907000834076405fff4f4f490ff8cff90ff9bff97ff9bff28282800ff7fff7fff7fff7f0000ffff87ff86ff87ff000087ff86ff87ff8fff8bff8ffff4f4f4009bff97ff9bff07050700ff00ff00ff00ff00ff00ff00ffffff00ff00ff00ff00ffffff00"

    /** "ERRC CA Config Info" for 1801/108: configured, and active. */
    private val caConfigured = "11400000180a0571294a0571c0020b0fa20168ea03010301f42400003e011c000303ff00446b0000090700006c00030005000000ff010000ffffffff01000000"
    private val caActive = "11400000180a0571294a0571ad010b0fa20177e3030102019c180000810014000303ff00ec5e0000090700006c00030005010000ff010000ffffffff01000000"

    /** [count] measurements of a cell every [every] ms, the newest [newest] ms old. */
    private fun measured(hex: String, newest: Long, every: Long, count: Int = 6) = (0 until count).map { MtkNr.record(newest + it * every, hexToBytes(hex))!! }

    private fun nrCells(json: JSONObject?) = json?.optJSONArray("nr")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getInt("pci") } }.orEmpty()

    private fun lteCells(json: JSONObject?) = json?.optJSONArray("carriers")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getInt("pci") } }.orEmpty()

    @Test
    fun theRecordsAreTheCarriersTheyAreTakenFor() {
        assertEquals(listOf(0, 1), listOf(nrPrimary, nrSecondary).map { MtkNr.serving(MtkNr.record(0, hexToBytes(it))!!.body)!!.carrier })
        assertEquals(listOf("0 9460 318", "1 1801 108"), listOf(ltePrimary, lteSecondary).map { h ->
            MtkLte.serving(MtkNr.record(0, hexToBytes(h))!!.body)!!.let { "${it.carrier} ${it.earfcn} ${it.pci}" }
        })
        assertEquals(listOf("1801 108 false", "1801 108 true"), listOf(caConfigured, caActive).map { h ->
            MtkLte.scells(MtkNr.record(0, hexToBytes(h))!!.body)!!.single().let { "${it.earfcn} ${it.pci} ${it.active}" }
        })
    }

    @Test
    fun aCellStandsTwiceItsRhythm() {
        // Every 100 ms: held at least 1 s (a deactivated SCell is measured every 0.8 s instead), …
        assertTrue(MtkNr.measuring(listOf(900, 1000, 1100)))
        assertFalse(MtkNr.measuring(listOf(1100, 1200, 1300)))
        // … or 0.5 s where active SCells are known (LTE).
        assertTrue(MtkNr.measuring(listOf(450, 550, 650), least = 500))
        assertFalse(MtkNr.measuring(listOf(600, 700, 800), least = 500))
        // Every 700 ms: held 1.4 s.
        assertTrue(MtkNr.measuring(listOf(1300, 2000)))
        assertFalse(MtkNr.measuring(listOf(1500, 2200)))
        // Once per paging cycle (1.3 s): capped at 2 s.
        assertTrue(MtkNr.measuring(listOf(1500, 2800)))
        assertFalse(MtkNr.measuring(listOf(2100, 3400)))
        // Measured once: 2 s.
        assertTrue(MtkNr.measuring(listOf(1900)))
        assertFalse(MtkNr.measuring(listOf(2100)))
        // Records a few ms apart are one measurement: the rhythm is the 700 ms between measurements.
        assertTrue(MtkNr.measuring(listOf(1300, 1302, 1305, 2000)))
        assertFalse(MtkNr.measuring(listOf(1450, 1452, 2150)))
    }

    @Test
    fun anNrSecondaryCellGoesWithItsMeasuring() {
        // Both measured every 400 ms: both kept.
        assertEquals(listOf(598, 625), nrCells(MtkNr.statistics(measured(nrPrimary, 100, 400) + measured(nrSecondary, 300, 400))))
        // SCell not measured for 1.2 s (released by RRC): dropped, though its last record is under 2 s old.
        assertEquals(listOf(598), nrCells(MtkNr.statistics(measured(nrPrimary, 100, 400) + measured(nrSecondary, 1200, 400))))
        // The PCell is held 2 s regardless of rhythm (idle measures it once per paging cycle).
        assertEquals(listOf(598), nrCells(MtkNr.statistics(measured(nrPrimary, 1900, 400))))
        // An SCell measured once a second (deactivated) is held until its next measurement.
        assertEquals(listOf(598, 625), nrCells(MtkNr.statistics(measured(nrPrimary, 100, 400) + measured(nrSecondary, 1500, 1000))))
    }

    @Test
    fun anLteSecondaryCellGoesWithItsMeasuring() {
        assertEquals(listOf(318, 108), lteCells(MtkLte.statistics(measured(ltePrimary, 50, 100) + measured(lteSecondary, 50, 100))))
        // Measured every 100 ms, then not for 700 ms: dropped.
        assertEquals(listOf(318), lteCells(MtkLte.statistics(measured(ltePrimary, 50, 100) + measured(lteSecondary, 700, 100))))
        // PCell 1.5 s after its last measurement: still kept.
        assertEquals(listOf(318), lteCells(MtkLte.statistics(measured(ltePrimary, 1500, 100))))
        // The newest CA record marks the SCell configured but inactive: measured every 0.8 s from now on, held 2 s.
        val asleep = MtkNr.record(400, hexToBytes(caConfigured))!!
        assertEquals(listOf(318, 108), lteCells(MtkLte.statistics(measured(ltePrimary, 50, 100) + measured(lteSecondary, 1500, 100) + asleep)))
        assertEquals(listOf(318), lteCells(MtkLte.statistics(measured(ltePrimary, 50, 100) + measured(lteSecondary, 2100, 100) + asleep)))
        // Active again: its rhythm applies.
        val awake = MtkNr.record(300, hexToBytes(caActive))!!
        assertEquals(listOf(318), lteCells(MtkLte.statistics(measured(ltePrimary, 50, 100) + measured(lteSecondary, 1500, 100) + asleep + awake)))
    }

    @Test
    fun aCellPushedOutOfTheHelpersRecordsStaysGone() {
        val seen = MtkNr.Measurings()
        val primary = measured(ltePrimary, 50, 100)
        // A round: SCell measured every 100 ms, last 600 ms ago: released.
        var round = primary + measured(lteSecondary, 600, 100)
        seen.on(round, 10_000)
        assertEquals(listOf(318), lteCells(MtkLte.statistics(round, seen)))
        // A second later the helper has one of its records left (the PCell's pushed out the rest). Alone it looks like
        // a cell measured once, held 2 s; with the previous round it stays dropped.
        round = primary + measured(lteSecondary, 1600, 100, count = 1)
        assertEquals(listOf(318, 108), lteCells(MtkLte.statistics(round)))
        seen.on(round, 11_000)
        assertEquals(listOf(318), lteCells(MtkLte.statistics(round, seen)))
        // Same for NR.
        val nrSeen = MtkNr.Measurings()
        var nrRound = measured(nrPrimary, 100, 100) + measured(nrSecondary, 1100, 100)
        nrSeen.on(nrRound, 20_000)
        assertEquals(listOf(598), nrCells(MtkNr.statistics(nrRound, nrSeen)))
        nrRound = measured(nrPrimary, 100, 100) + measured(nrSecondary, 1900, 100, count = 1)
        nrSeen.on(nrRound, 20_800)
        assertEquals(listOf(598), nrCells(MtkNr.statistics(nrRound, nrSeen)))
    }

    /** Android's view of a SIM on LTE 9460/318 (the PCell of [ltePrimary]) plus [nr] cells, in [mode]. */
    private fun android(mode: NetworkMode, vararg nr: RadioCell): Reading.Cells {
        val lte = RadioCell(rat = Rat.LTE, role = CellRole.PRIMARY, pci = 318, arfcn = 9460)
        return Reading.Cells(RadioSnapshot(SourceKind.MEDIATEK, 0, listOf(SimRadio(1, 0, "SIM", mode, listOf(lte) + nr))))
    }

    private val androidLeg = RadioCell(rat = Rat.NR, role = CellRole.SECONDARY, pci = 598, arfcn = 372750)

    private fun SimRadio.nr() = cells.filter { it.rat == Rat.NR }.joinToString { "${it.pci} ${it.role}" }

    @Test
    fun theCellsTakeTheModemsLevels() {
        // Android's NR leg has stale RSRP/RSRQ and no SS-SINR, its LTE cell its own SINR (as on a Dimensity 8400,
        // Telekom.de B3); the modem's levels replace them.
        val reading = android(NetworkMode.NR_NSA, androidLeg.copy(rsrp = -75.0, rsrq = -11.0, sinr = null)).let { r ->
            r.copy(snapshot = r.snapshot.copy(sims = r.snapshot.sims.map { s -> s.copy(cells = s.cells.map { if (it.rat == Rat.LTE) it.copy(rsrp = -96.0, rsrq = -9.0, sinr = 27.0) else it }) }))
        }
        val sim = MediatekSource.withRecords(reading, measured(ltePrimary, 50, 100) + measured(nrPrimary, 100, 400)).snapshot.sims.single()
        val leg = sim.cells.single { it.rat == Rat.NR }
        assertEquals("SECONDARY -101.0 -11.0 7.0 2", "${leg.role} ${leg.rsrp} ${leg.rsrq} ${leg.sinr} ${leg.beam}")
        val lte = sim.cells.single { it.rat == Rat.LTE }
        assertEquals("-102.0 -12.0 10.0", "${lte.rsrp} ${lte.rsrq} ${lte.sinr}")
        // The modem measures only an NR serving cell: SA, whatever Android still reports (it lags 1–2 s).
        val quiet = MediatekSource.withRecords(reading, measured(nrPrimary, 100, 400)).snapshot.sims.single()
        assertEquals(NetworkMode.NR_SA, quiet.mode)
        assertEquals("598 PRIMARY", quiet.nr())
        assertEquals(emptyList<RadioCell>(), quiet.cells.filter { it.rat == Rat.LTE })
    }

    @Test
    fun theLegBesideLteIsTheModems() {
        val lte = measured(ltePrimary, 50, 100)
        // The modem measures 598 as NR serving cell before Android reports the leg: the leg is shown.
        var sim = MediatekSource.withRecords(android(NetworkMode.LTE, androidLeg.copy(role = CellRole.NEIGHBOUR)), lte + measured(nrPrimary, 100, 400)).snapshot.sims.single()
        assertEquals(NetworkMode.NR_NSA, sim.mode)
        assertEquals("598 SECONDARY", sim.nr())
        // Android doesn't list the cell at all: the modem's carrier is used, with its band and bandwidth.
        sim = MediatekSource.withRecords(android(NetworkMode.LTE), lte + measured(nrPrimary, 100, 400)).snapshot.sims.single()
        assertEquals("598 SECONDARY", sim.nr())
        assertEquals(372750, sim.cells.single { it.rat == Rat.NR }.arfcn)
        // The modem stopped measuring it 1.2 s ago (every 400 ms before) while Android still reports the leg: dropped,
        // and not kept as an Android neighbour (the modem's neighbour measurements list it if heard).
        sim = MediatekSource.withRecords(android(NetworkMode.NR_NSA, androidLeg), lte + measured(nrPrimary, 1200, 400)).snapshot.sims.single()
        assertEquals(NetworkMode.LTE, sim.mode)
        assertEquals("", sim.nr())
        // A modem whose log has no NR serving cell at all: Android's state is kept.
        sim = MediatekSource.withRecords(android(NetworkMode.NR_NSA, androidLeg), lte).snapshot.sims.single()
        assertEquals(NetworkMode.NR_NSA, sim.mode)
        assertEquals("598 SECONDARY", sim.nr())
        // Across rounds: once the leg's records are pushed out of the helper's 16, it stays dropped.
        val longer = measured(ltePrimary, 50, 100, count = 20)
        val seen = HashMap<Int, MtkNr.Measurings>()
        MediatekSource.withRecords(android(NetworkMode.NR_NSA, androidLeg), longer + measured(nrPrimary, 1100, 100), now = 30_000, measured = seen)
        sim = MediatekSource.withRecords(android(NetworkMode.NR_NSA, androidLeg), longer + measured(nrPrimary, 1900, 100, count = 1)).snapshot.sims.single()
        assertEquals("598 SECONDARY", sim.nr())
        sim = MediatekSource.withRecords(android(NetworkMode.NR_NSA, androidLeg), longer + measured(nrPrimary, 1900, 100, count = 1), now = 30_800, measured = seen).snapshot.sims.single()
        assertEquals("", sim.nr())
        // Leg PCell measured every 100 ms: kept 900 ms later (measuring pauses during SCG reconfiguration), dropped at
        // 1.1 s.
        sim = MediatekSource.withRecords(android(NetworkMode.NR_NSA, androidLeg), longer + measured(nrPrimary, 900, 100)).snapshot.sims.single()
        assertEquals("598 SECONDARY", sim.nr())
        sim = MediatekSource.withRecords(android(NetworkMode.NR_NSA, androidLeg), longer + measured(nrPrimary, 1100, 100)).snapshot.sims.single()
        assertEquals("", sim.nr())
        // Signalling ended the leg 200 ms ago (RRC Connection Release), last measured 300 ms ago: dropped at once …
        sim = MediatekSource.withRecords(android(NetworkMode.NR_NSA, androidLeg), lte + measured(nrPrimary, 300, 400), now = 50_000, legEnded = mapOf(1 to 49_800)).snapshot.sims.single()
        assertEquals(NetworkMode.LTE, sim.mode)
        assertEquals("", sim.nr())
        // … and a leg measured after that is a new one.
        sim = MediatekSource.withRecords(android(NetworkMode.LTE), lte + measured(nrPrimary, 100, 400), now = 50_000, legEnded = mapOf(1 to 49_800)).snapshot.sims.single()
        assertEquals("598 SECONDARY", sim.nr())
        // An SA cell measured until the move to LTE (600 ms ago; LTE measured for 550 ms): no leg.
        sim = MediatekSource.withRecords(android(NetworkMode.LTE, androidLeg.copy(role = CellRole.NEIGHBOUR)), lte + measured(nrPrimary, 600, 400)).snapshot.sims.single()
        assertEquals(NetworkMode.LTE, sim.mode)
        assertEquals("", sim.nr())
    }
}
