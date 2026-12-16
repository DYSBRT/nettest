package com.efira.app.modem.log

import com.efira.app.modem.CellRole
import com.efira.app.modem.ModemProcessor
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.RadioSnapshot
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import com.efira.app.modem.Sample
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.sec.SdmState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Indoor steps in a modem log: plan and pins written and read back, the walks they form, readings between pins. */
class IndoorLogTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }
    private val meta = LogMeta(1_000_000, "test", "Maker Model", 31, "Europe/Kyiv")
    private val picture = ByteArray(40_000) { (it * 31 % 251).toByte() }
    private val plan = IndoorStep.Plan(0x1234_5678_0000_9C40L, "Floor 2", 1200, 800, picture, route = "Corridor")

    private fun temp(): File = Files.createTempDirectory("indoor").toFile().apply { deleteOnExit() }

    private fun snapshot(at: Long, rsrp: Double) = RadioSnapshot(
        SourceKind.ANDROID, at,
        listOf(SimRadio(7, 0, "Telekom.de", NetworkMode.LTE, listOf(RadioCell(
            rat = Rat.LTE, role = CellRole.PRIMARY, mcc = "262", mnc = "01", tac = 1, cellId = 1, pci = 51, arfcn = 1300,
            band = 3, bandwidthKhz = 20_000, rsrp = rsrp, rsrq = -10.0, rssi = null, sinr = 10.0, cqi = 10, timingAdvance = 1,
        )))),
    )

    @Test
    fun stepsComeBackFromTheLog() {
        val file = File(temp(), "walk.mlog")
        val live = ModemSession.live(file, meta, ModemProcessor(decoder), SdmState())
        var at = 1_000_000L
        live.addIndoor(at, plan)
        for (second in 0 until 30) {
            at += 1_000
            val snapshot = snapshot(at, -80.0 - second)
            live.addReading(CellsRecord(snapshot), Reading.Cells(snapshot))
            when (second) {
                0 -> live.addIndoor(at, IndoorStep.Pin(plan.id, 100f, 200f, 0))
                10 -> live.addIndoor(at, IndoorStep.Pin(plan.id, 600.5f, 200f, 1))
                12 -> live.addIndoor(at, IndoorStep.Pin(plan.id, 650f, 250f))
                13 -> live.addIndoor(at, IndoorStep.Unpin(2))
                20 -> live.addIndoor(at, IndoorStep.Pin(plan.id, 600.5f, 700f, 2))
                25 -> live.addIndoor(at, IndoorStep.End)
            }
        }
        live.close()

        val read = ModemSession.load(file, decoder)
        val steps = read.indoorUpTo()
        assertEquals(7, steps.size)
        val back = steps.first().value as IndoorStep.Plan
        assertEquals(plan.id, back.id)
        assertEquals("Floor 2", back.name)
        assertEquals(1200, back.width)
        assertEquals(800, back.height)
        assertEquals("Corridor", back.route)
        assertArrayEquals(picture, back.image)
        val pin = steps[2].value as IndoorStep.Pin
        assertEquals(600.5f, pin.x)
        assertEquals(1, pin.point)

        val walks = IndoorWalk.of(steps)
        assertEquals(1, walks.size)
        val walk = walks.single()
        // The undone pin is dropped; the other three stay in order.
        assertEquals(listOf(100f, 600.5f, 600.5f), walk.pins.map { it.x })
        assertEquals(listOf(200f, 200f, 700f), walk.pins.map { it.y })
        assertEquals(1_026_000L, walk.endAt)

        // Readings from the first pin to the last, placed by time; none after the last pin.
        val dots = walk.dots(read.samplesUpTo(0)) { 0 }
        assertEquals(20, dots.size)
        assertEquals(100f, dots.first().x)
        assertEquals(1_001_000L, dots.first().at)
        // Halfway in time between pins 1 and 2 (0 s and 10 s), so halfway along.
        val middle = dots.first { it.at == 1_006_000L }
        assertEquals(350.25f, middle.x, 0.01f)
        assertEquals(200f, middle.y, 0.01f)
        // Between pins 2 and 3 (10 s and 20 s) the path goes down.
        val down = dots.first { it.at == 1_016_000L }
        assertEquals(600.5f, down.x, 0.01f)
        assertEquals(450f, down.y, 0.01f)
        assertTrue(dots.all { it.at < 1_021_000L })

        assertEquals(350.25f to 200f, walk.placeAt(1_006_000L))
        assertNull(walk.placeAt(1_022_000L))
    }

    @Test
    fun anotherPlanEndsTheWalk() {
        val other = IndoorStep.Plan(9, "Floor 3", 10, 10, ByteArray(4))
        val steps = listOf<Timed<IndoorStep>>(
            Timed(1L, plan),
            Timed(2L, IndoorStep.Pin(plan.id, 1f, 1f)),
            Timed(3L, IndoorStep.Pin(plan.id, 2f, 2f)),
            Timed(4L, other),
            Timed(5L, IndoorStep.Pin(other.id, 3f, 3f)),
            // Back on the first plan: a new walk (the plan is already known).
            Timed(6L, IndoorStep.Pin(plan.id, 4f, 4f)),
        )
        val walks = IndoorWalk.of(steps)
        assertEquals(listOf("Floor 2", "Floor 3", "Floor 2"), walks.map { it.plan.name })
        assertEquals(listOf(2, 1, 1), walks.map { it.pins.size })
        assertEquals(listOf(4L, 6L, null), walks.map { it.endAt })
        assertTrue(walks[0].covers(3L))
        assertTrue(!walks[0].covers(4L))
    }

    @Test
    fun aPlanAloneIsShown() {
        val walks = IndoorWalk.of(listOf(Timed<IndoorStep>(1L, plan)))
        assertEquals(1, walks.size)
        assertTrue(walks.single().pins.isEmpty())
        assertTrue(walks.single().dots(listOf(Sample(2L, 1L, -90.0, null, null, null, null, null, null, null, null, null, null, null, null, null))) { 0 }.isEmpty())
    }

    @Test
    fun theAnonymousCopyLeavesThePlanOut() {
        val file = File(temp(), "walk.mlog")
        val live = ModemSession.live(file, meta, ModemProcessor(decoder), SdmState())
        var at = 1_000_000L
        live.addIndoor(at, plan)
        for (second in 0 until 5) {
            at += 1_000
            val snapshot = snapshot(at, -80.0 - second)
            live.addReading(CellsRecord(snapshot), Reading.Cells(snapshot))
            live.addIndoor(at, IndoorStep.Pin(plan.id, second * 10f, 5f))
        }
        live.close()
        val copy = File(file.parentFile, "copy.mlog")
        AnonymousLog.make(file, copy, decoder)
        assertTrue(ModemSession.load(copy, decoder).indoorUpTo().isEmpty())
        assertEquals(5, ModemSession.load(copy, decoder).readingCount)
    }
}
