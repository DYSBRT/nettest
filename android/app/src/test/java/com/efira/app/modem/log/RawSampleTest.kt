package com.efira.app.modem.log

import com.efira.app.modem.CellRole
import com.efira.app.modem.ModemProcessor
import com.efira.app.modem.NetworkMode
import com.efira.app.modem.RadioCell
import com.efira.app.modem.RadioSnapshot
import com.efira.app.modem.Rat
import com.efira.app.modem.Reading
import com.efira.app.modem.SimRadio
import com.efira.app.modem.SourceKind
import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.sec.SdmState
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RawSample: raw diagnostic logs sampled from the helper, picked, written and read back. Made-up data. */
class RawSampleTest {
    /** The helper's reply to "raws": code → count seen and its newest payloads (time → hex). */
    private fun answer(vararg logs: Triple<String, Long, List<Pair<Long, String>>>): String {
        val list = logs.joinToString(",") { (code, seen, last) ->
            val packets = last.joinToString(",") { (at, hex) -> """{"t":$at,"sim":1,"len":${hex.length / 2},"hex":"$hex"}""" }
            """{"code":"$code","seen":$seen,"last":[$packets]}"""
        }
        return """{"ok":true,"auth":"secret","version":"efira-30","md":"on","heads":{"md":[{"len":40,"hex":"0102"}]},"logs":[$list]}"""
    }

    private fun sample(vararg logs: Triple<String, Long, List<Pair<Long, String>>>) = RawSample.parse(answer(*logs))!!

    private fun codes(logs: List<RawLog>) = logs.map { "%04X".format(it.code) to it.packets.map { packet -> packet.at } }

    @Test
    fun theHelpersAnswerIsRead() {
        val read = sample(
            Triple("B173", 812L, listOf(1_000L to "31000102", 1_020L to "310003")),
            Triple("B0A4", 0L, emptyList()),
        )
        assertEquals("efira-30", read.helper)
        assertEquals(listOf(0xB173, 0xB0A4), read.logs.map { it.code })
        assertEquals(812L, read.logs[0].seen)
        val packet = read.logs[0].packets[1]
        assertEquals(1_020L, packet.at)
        assertEquals(1, packet.sim)
        assertEquals(3, packet.length)
        assertArrayEquals(byteArrayOf(0x31, 0, 3), packet.bytes)
        assertTrue(read.logs[1].packets.isEmpty())
        // Other helper fields are kept verbatim; its reply markers (ok, auth, logs) are not.
        val extra = JSONObject(read.extra)
        assertEquals("on", extra.getString("md"))
        assertEquals(40, extra.getJSONObject("heads").getJSONArray("md").getJSONObject(0).getInt("len"))
        assertTrue(!extra.has("auth") && !extra.has("ok") && !extra.has("logs"))
        // Written back, it has the helper's shape again.
        val back = read.toJson()
        assertEquals("efira-30", back.getString("version"))
        assertEquals("on", back.getString("md"))
        val first = back.getJSONArray("logs").getJSONObject(0)
        assertEquals("B173", first.getString("code"))
        assertEquals("310003", first.getJSONArray("last").getJSONObject(1).getString("hex"))

        assertNull(RawSample.parse("""{"ok":false,"error":"busy"}"""))
        assertNull(RawSample.parse("not an answer"))
    }

    @Test
    fun onlyWhatTheLogHasNotGotGoesIn() {
        val sampler = RawSampler()
        val minute = 60_000L
        // First sample: everything the modem has written so far; a log it never wrote is absent.
        val first = sampler.pick(sample(Triple("B173", 3L, listOf(1L to "01", 2L to "02", 3L to "03")), Triple("B0A4", 0L, emptyList())), 0, all = false)
        assertEquals(listOf("B173" to listOf(1L, 2L, 3L)), codes(first))
        // A minute later: more of the same log is skipped; a log that started meanwhile goes in at once.
        val second = sampler.pick(sample(Triple("B173", 60L, listOf(58L to "01", 59L to "02", 60L to "03")), Triple("B0A4", 2L, listOf(40L to "0a", 50L to "0b"))), minute, all = false)
        assertEquals(listOf("B0A4" to listOf(40L, 50L)), codes(second))
        assertTrue(sampler.pick(sample(Triple("B173", 90L, listOf(90L to "01")), Triple("B0A4", 3L, listOf(70L to "0c"))), 2 * minute, all = false).isEmpty())
        // After ten minutes: what came since; for a log with one new payload, only that one.
        val later = sampler.pick(sample(Triple("B173", 600L, listOf(598L to "01", 599L to "02", 600L to "03")), Triple("B0A4", 3L, listOf(40L to "0a", 50L to "0b", 70L to "0c"))), 10 * minute, all = false)
        assertEquals(listOf("B173" to listOf(598L, 599L, 600L), "B0A4" to listOf(70L)), codes(later))
        // Nothing new means nothing written, even while saving.
        assertTrue(sampler.pick(sample(Triple("B173", 600L, listOf(600L to "03")), Triple("B0A4", 3L, listOf(70L to "0c"))), 11 * minute, all = true).isEmpty())
        // Saving a minute later: what came since goes in without waiting.
        val saved = sampler.pick(sample(Triple("B173", 602L, listOf(600L to "03", 601L to "04", 602L to "05")), Triple("B0A4", 3L, listOf(70L to "0c"))), 12 * minute, all = true)
        assertEquals(listOf("B173" to listOf(601L, 602L)), codes(saved))
        // The helper restarted (its count went back): all it has is new.
        val anew = sampler.pick(sample(Triple("B173", 2L, listOf(700L to "06", 701L to "07"))), 13 * minute, all = false)
        assertEquals(listOf("B173" to listOf(700L, 701L)), codes(anew))
    }

    @Test
    fun aSampleComesBackFromTheLogAsItWent() {
        val long = ByteArray(2048) { (it * 7).toByte() }
        val records = listOf(
            NoteRecord(9_000, 0, "before"),
            RawsRecord(
                10_000, "efira-30", """{"md":"on"}""",
                listOf(
                    RawLog(0xB173, 812, listOf(RawPacket(9_400, 1, 4, byteArrayOf(0x31, 0, 1, 2)), RawPacket(9_990, 2, 3, byteArrayOf(0x31, 0, 3)))),
                    // Truncated by the helper: length from the modem, bytes as kept; stamped after the sample.
                    RawLog(0xB0A4, 5_000_000_000, listOf(RawPacket(10_003, 1, 3000, long))),
                    RawLog(0xB887, 1, emptyList()),
                ),
            ),
            NoteRecord(10_020, 1, "after"),
        )
        val builder = ChunkBuilder()
        records.forEach(builder::add)
        val back = LogFormat.decode(builder.seal()!!.raw)
        assertEquals(3, back.size)
        val raws = back[1] as RawsRecord
        assertEquals(10_000, raws.at)
        assertEquals("efira-30", raws.helper)
        assertEquals("""{"md":"on"}""", raws.extra)
        assertEquals(listOf(0xB173, 0xB0A4, 0xB887), raws.logs.map { it.code })
        assertEquals(listOf(812L, 5_000_000_000L, 1L), raws.logs.map { it.seen })
        assertEquals(listOf(9_400L, 9_990L), raws.logs[0].packets.map { it.at })
        assertEquals(listOf(1, 2), raws.logs[0].packets.map { it.sim })
        assertArrayEquals(byteArrayOf(0x31, 0, 3), raws.logs[0].packets[1].bytes)
        val cut = raws.logs[1].packets.single()
        assertEquals(10_003, cut.at)
        assertEquals(3000, cut.length)
        assertArrayEquals(long, cut.bytes)
        assertTrue(raws.logs[2].packets.isEmpty())
        // The surrounding records keep their own times.
        assertEquals(10_020, back[2].at)
        assertEquals("after", (back[2] as NoteRecord).text)
    }

    @Test
    fun aRecordedLogKeepsItsSamplesAndReadsBackAsBefore() {
        val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }
        val file = File(Files.createTempDirectory("modem-raws").toFile().apply { deleteOnExit() }, "session.mlog")
        val live = ModemSession.live(file, LogMeta(1_000_000, "test", "Maker Model", 31, "Europe/Kyiv"), ModemProcessor(decoder), SdmState())
        fun reading(at: Long): RadioSnapshot {
            val cell = RadioCell(
                rat = Rat.LTE, role = CellRole.PRIMARY, mcc = "255", mnc = "03", tac = 1, cellId = 2, pci = 51, arfcn = 1500, band = 3,
                bandwidthKhz = 20_000, rsrp = -95.0, rsrq = -10.0, rssi = null, sinr = 10.0, cqi = 9, timingAdvance = 1,
            )
            return RadioSnapshot(SourceKind.QUALCOMM, at, listOf(SimRadio(1, 0, "Vodafone", NetworkMode.LTE, listOf(cell))))
        }
        var at = 1_000_000L
        // Requested at the start, every 15 s in the first minute, then once a minute.
        val asked = ArrayList<Long>()
        assertTrue(!live.sampled)
        for (second in 0 until 130) {
            at += 1_000
            live.addReading(CellsRecord(reading(at)), Reading.Cells(reading(at)))
            if (!live.sampleDue(at)) continue
            asked += at
            live.addRaws(at + 5, sample(Triple("B173", second + 1L, listOf(at - 20 to "3100%02x".format(second)))))
        }
        assertEquals(listOf(1_001_000L, 1_016_000L, 1_031_000L, 1_046_000L, 1_106_000L), asked)
        assertTrue(live.sampled)
        // At the end, what came since the first sample goes in, shortly after the last reading.
        live.addRaws(at + 9_000, sample(Triple("B173", 400L, listOf(at - 40 to "310a", at - 30 to "310b", at - 20 to "310c"))), all = true)
        val last = live.lastAt
        live.close()
        // Once closed, no more samples are due.
        assertTrue(!live.sampleDue(at + 600_000))

        val opened = LogFormat.open(file)
        val raws = opened.chunks.flatMap { LogFormat.records(file, it) }.filterIsInstance<RawsRecord>()
        assertEquals(listOf(1_001_005L, at + 9_000), raws.map { it.at })
        assertEquals(listOf(1_000_980L), raws[0].logs.single().packets.map { it.at })
        assertEquals(listOf("310a", "310b", "310c"), raws[1].logs.single().packets.map { packet -> packet.bytes.joinToString("") { "%02x".format(it) } })
        assertEquals("efira-30", raws[1].helper)

        // The timeline ends at the last reading; samples do not extend it, live or loaded.
        assertEquals(at, last)
        val loaded = ModemSession.load(file, decoder)
        assertEquals(130, loaded.readingCount)
        assertEquals(at, loaded.lastAt)
        assertEquals(at, loaded.lastReadingAt)
    }
}
