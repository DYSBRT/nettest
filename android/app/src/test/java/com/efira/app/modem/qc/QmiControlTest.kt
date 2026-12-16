package com.efira.app.modem.qc

import com.efira.app.modem.BandFamily
import com.efira.app.modem.ForcingCommand
import com.efira.app.modem.NrMode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Forcing steps against a fake helper and modem: what is sent, in what order, with what waits. */
class QmiControlTest {
    private fun value(type: Int, bytes: String) = "%02x%02x%02x".format(type, (bytes.length / 2) and 0xFF, (bytes.length / 2) shr 8) + bytes

    private val done = "02040000000000"

    /** A reply to [message] with these values, as the helper hands it over. */
    private fun answer(message: Int, values: String): QmiReply =
        QmiReply.parse(hexToBytes("020100%02x%02x%02x%02x".format(message and 0xFF, message shr 8, (values.length / 2) and 0xFF, (values.length / 2) shr 8) + values))
    private fun refusal(error: Int) = "020400010000".dropLast(2) + "%02x00".format(error)

    /** A modem with a few bands, NR among them, that answers each NR list like the real phone. */
    private val bits = "d5000808200100000030".padEnd(128, '0')
    private val selection = done + value(0x11, "5c00") + value(0x12, "8001e80e00000200") + value(0x23, "df000888a0010000".padEnd(64, '0')) +
        value(0x2B, "00000000") + value(0x2C, bits) + value(0x2D, bits)
    private val capability = done + value(0x01, "8001e80e00000200") + value(0x10, "df000888a0010000") + value(0x13, "0300" + "0100" + "0300" + "4e00")

    /**
     * The fake helper: every line it got, and every message sent as "service/client message", with "w" where the line
     * allowed changes. Each message gets the next reply queued for it ([says]; the last repeats), null meaning no
     * reply, or "done" when none was queued.
     */
    private inner class Modem(known: QmiNrLists? = null) {
        val lines = ArrayList<JSONObject>()
        val sent = ArrayList<String>()
        val waits = ArrayList<Long>()
        private val said = HashMap<String, ArrayDeque<String?>>()
        var helperFails: String? = null

        init {
            says("0034", selection)
            says("0045", capability)
            says("00d7", done + value(0x10, "00"))
            says("010f", done + value(0x10, "02000000"))
        }

        fun says(message: String, vararg values: String?) {
            said[message] = ArrayDeque(values.toList())
        }

        fun exchange(line: JSONObject): JSONObject {
            lines += line
            helperFails?.let { return JSONObject().put("ok", false).put("error", it) }
            val got = org.json.JSONArray()
            val messages = line.optJSONArray("send") ?: return JSONObject().put("ok", true)
            for (index in 0 until messages.length()) {
                val wire = messages.getString(index)
                sent += "${line.getInt("svc")}/${line.optInt("chan")} " + (if (line.optBoolean("write")) "w " else "") + wire
                val message = wire.take(4)
                val queue = said[message]
                val values = if (queue == null) done else if (queue.size > 1) queue.removeFirst() else queue.first()
                got.put(
                    if (values == null) JSONObject().put("err", "timeout")
                    else JSONObject().put("rx", "020100" + message.substring(2) + message.substring(0, 2) + "%02x%02x".format((values.length / 2) and 0xFF, (values.length / 2) shr 8) + values),
                )
            }
            return JSONObject().put("ok", true).put("got", got)
        }

        val journal = ArrayList<String>()

        /** What the app saved of the modem's answers about its NR band lists. */
        val kept = ArrayList<QmiNrLists>()
        val control = QmiControl(QmiPipe(::exchange), pause = { waits += it }, journal = { sim, text -> journal += "$sim $text" }, known = known, keep = { kept += it })

        /** Messages sent since the last check, excluding reads of the modem's state. */
        fun written(): List<String> = sent.filter { " w " in it }.also { sent.clear() }
    }

    private val read = listOf("3/1 0034", "3/1 00d7", "3/1 010f")

    /** The two NR lists written back unchanged, for SIM 1 or 2. */
    private fun probes(sim: Int) = listOf("3/$sim w 0033:170100012f4000$bits", "3/$sim w 0033:17010001304000$bits")

    /** The NR lists as previously reported by a modem that accepts them separately (saved by the app). */
    private val apart = QmiNrLists(true, true)

    @Test
    fun readingWritesNothing() {
        val modem = Modem(known = apart)
        val (held, failure) = modem.control.control(1)
        assertNull(failure)
        assertEquals(read + "2/0 0045" + read, modem.sent)
        assertTrue(modem.waits.isEmpty())
        assertEquals(setOf(1, 3, 78), held.hardware!!.nr)
        assertEquals(NrMode.BOTH, held.selection!!.nrMode)
        assertTrue(held.nrLock!!.none)
        // The SIM's client: bound when opened and confirmed before Forcing reads through it; SIM 2 has its own.
        val first = modem.lines.first()
        assertEquals("[\"0045:01010000\"]", first.getJSONArray("open").toString())
        assertEquals(1, first.getInt("renew"))
        assertEquals(QmiControl.REBIND_MS, modem.lines.last().getInt("renew"))
        assertFalse(modem.lines.any { it.optBoolean("write") })
        // Hardware bands: a client just for that query, asked once.
        assertTrue(modem.lines[1].getBoolean("close"))
        modem.sent.clear()
        modem.control.control(2)
        assertEquals(listOf("3/2 0034", "3/2 00d7", "3/2 010f", "3/2 0034", "3/2 00d7", "3/2 010f"), modem.sent)
        assertEquals("[\"0045:01010001\"]", modem.lines.last().getJSONArray("open").toString())
    }

    @Test
    fun theFirstReadAsksWhetherTheNrListsAreApart() {
        val modem = Modem()
        // Each NR list written back unchanged on the SIM's client after reading the modem's state, and only once
        // (it is the modem's answer, not the SIM's): SA and NSA are separate from the first read.
        val (held, failure) = modem.control.control(1)
        assertNull(failure)
        assertEquals(read + "2/0 0045" + probes(1) + read, modem.sent)
        assertTrue(modem.waits.isEmpty())
        assertEquals(true, held.nrLists!!.separate)
        assertEquals(true, held.forcing()!!.nrSeparate)
        assertEquals(listOf(true to true), modem.kept.map { it.sa to it.nsa })
        assertEquals(listOf("1 NR band lists: SA and NSA apart"), modem.journal)
        modem.sent.clear()
        modem.control.control(1)
        modem.control.control(2)
        assertTrue(modem.written().isEmpty())
        assertEquals(1, modem.kept.size)
        // Saved from an earlier app start: not asked at all.
        val known = Modem(known = apart)
        assertTrue(known.control.control(1).first.forcing()!!.nrSeparate!!)
        assertTrue(known.written().isEmpty())
        assertTrue(known.kept.isEmpty())
    }

    @Test
    fun onlyALastingAnswerAboutTheNrListsIsKept() {
        // "No effect" means the modem accepted the list (unchanged).
        val same = Modem()
        same.says("0033", refusal(QMI_NO_EFFECT))
        assertEquals(true, same.control.control(1).first.nrLists!!.separate)
        assertEquals(1, same.kept.size)
        // A busy modem: one list for now, asked again at the next start, not saved.
        val busy = Modem()
        busy.says("0033", done, refusal(3))
        assertEquals(false, busy.control.control(1).first.nrLists!!.separate)
        assertTrue(busy.kept.isEmpty())
        assertEquals(listOf("1 NR band lists: one for both — SA: taken, NSA: the modem refused (QMI error 3)"), busy.journal)
        // No reply to one of them: unknown either way.
        val silent = Modem()
        silent.says("0033", done, null)
        assertNull(silent.control.control(1).first.nrLists!!.separate)
        assertTrue(silent.kept.isEmpty())
        // A modem that reports no NSA list: that one isn't written, and nothing is saved.
        val alone = Modem()
        alone.says("0034", done + value(0x11, "5c00") + value(0x12, "8001e80e00000200") + value(0x2C, bits))
        assertNull(alone.control.control(1).first.nrLists!!.separate)
        assertEquals(probes(1).take(1), alone.written())
        assertTrue(alone.kept.isEmpty())
        assertEquals(listOf("1 NR band lists: not known — SA: taken, NSA: not reported"), alone.journal)
    }

    @Test
    fun aChangeIsWrittenThenReadBack() {
        val modem = Modem()
        val lte = "3/1 w " + QmiForcing.lteBands(setOf(3, 7)).wire
        val (_, failure) = modem.control.control(1) { held -> QmiForcing.requests(ForcingCommand.Bands(BandFamily.LTE, setOf(3, 7)), held) }
        assertNull(failure)
        // The first change is also the first read: the modem is probed for separate NR lists first.
        val all = modem.sent.toList()
        val written = modem.written()
        assertEquals(probes(1) + lte, written)
        // Its state is read before anything is written, and again after.
        assertEquals(read + "2/0 0045" + written + read, all)
        assertEquals(listOf(QmiControl.SETTLE_MS), modem.waits)
        assertEquals(true, modem.control.nrLists!!.separate)
        // Probed once: the next change goes out on its own.
        modem.sent.clear()
        modem.control.control(1) { held -> QmiForcing.requests(ForcingCommand.Bands(BandFamily.LTE, setOf(3, 7)), held) }
        assertEquals(listOf(lte), modem.written())
    }

    @Test
    fun aModemThatTakesOneNrListPutsItsBandsBackSo() {
        val modem = Modem()
        // It refuses each list alone (error 17) and accepts the one for both.
        modem.says("0033", refusal(17), refusal(17), done)
        // The last state read: the SIM held to LTE only, with none of its LTE bands allowed.
        val narrowed = QmiHeld(QmiSelection.of(answer(0x0034, done + value(0x11, "1000"))), QmiHardware.of(answer(0x0045, capability)), null, null, null)
        val (held, failure) = modem.control.control(1) { now -> QmiForcing.requests(ForcingCommand.ClearAll(narrowed.forcing()!!), now) }
        assertNull(failure)
        assertEquals(false, held.nrLists!!.separate)
        // The modem's code for a value it never takes (X52): final, so it is saved.
        assertEquals(listOf(false to false), modem.kept.map { it.sa to it.nsa })
        val written = modem.written().map { it.substringAfter(" w ").take(16) }
        // Then the two probes, technologies, the GSM/WCDMA word, LTE, NR as one list, and no separate list.
        assertEquals(listOf("0033:170100012f4", "0033:17010001304", "0033:17010001110", "0033:17010001120", "0033:17010001150", "0033:170100012b4"), written)
    }

    @Test
    fun aBusyModemIsAskedAgain() {
        val modem = Modem()
        modem.control.control(1) { emptyList() }
        modem.sent.clear()
        modem.says("0033", refusal(3), refusal(3), done)
        val change = { held: QmiHeld -> QmiForcing.requests(ForcingCommand.Mode(NrMode.SA), held) + QmiForcing.requests(ForcingCommand.LockCells(1300, listOf(429)), held) }
        val (_, failure) = modem.control.control(1, change)
        assertNull(failure)
        val mode = "3/1 w " + QmiForcing.mode(NrMode.SA).wire
        assertEquals(listOf(mode, mode, mode, "3/1 w " + QmiForcing.lteLock(1300, listOf(429)).wire), modem.written())
        assertEquals(listOf(QmiControl.RETRY_MS, QmiControl.RETRY_MS, QmiControl.SETTLE_MS), modem.waits)
        // A request that keeps being refused is abandoned, the rest left unsent, and the state read anyway.
        modem.waits.clear()
        modem.says("0033", refusal(3))
        val (held, refused) = modem.control.control(1, change)
        assertEquals("the modem refused (QMI error 3)", refused)
        assertEquals(List(QmiControl.ATTEMPTS) { mode }, modem.written())
        assertEquals(List(QmiControl.ATTEMPTS - 1) { QmiControl.RETRY_MS } + QmiControl.SETTLE_MS, modem.waits)
        assertEquals(NrMode.BOTH, held.selection!!.nrMode)
        // No reply at all is a failure too.
        modem.says("0033", null)
        assertEquals("no answer from the modem (timeout)", modem.control.control(1, change).second)
    }

    @Test
    fun aLockRefusedWithTheRadioOnIsSentWithItOff() {
        val modem = Modem()
        modem.control.control(2) { emptyList() }
        modem.sent.clear()
        modem.journal.clear()
        val lock = "3/2 w " + QmiForcing.lteLock(3150, listOf(24)).wire
        val lowPower = "2/0 w 002e:01010001"
        val online = "2/0 w 002e:01010000"
        val change = { held: QmiHeld -> QmiForcing.requests(ForcingCommand.LockCells(3150, listOf(24)), held) }
        // As an SM8150 replies: "incompatible state" with the radio on; retried in low power instead.
        modem.says("002d", done + value(0x01, "00"))
        modem.says("00d8", refusal(90), done)
        modem.sent.clear()
        val (_, failure) = modem.control.control(2, change)
        assertNull(failure)
        val all = modem.sent.toList()
        assertEquals(listOf(lock, lowPower, lock, online), modem.written())
        // The mode is read first on its own client; the lock goes on the SIM's client, confirmed.
        assertTrue(all.indexOf("2/0 002d") in all.indexOf(lock) until all.indexOf(lowPower))
        assertTrue(modem.lines.filter { it.getInt("svc") == 2 }.all { it.optBoolean("close") })
        assertEquals(1, modem.lines.filter { it.optBoolean("write") && it.getInt("svc") == 3 }.last().getInt("renew"))
        assertEquals(listOf(QmiControl.LOW_POWER_SETTLE_MS, QmiControl.SETTLE_MS), modem.waits)
        assertEquals(listOf("2 LTE cell lock: QMI error 90 with the radio on; sent with the radio off for a moment — taken"), modem.journal)

        // Refused in low power too: retried there, then back online anyway, and the error reported.
        modem.waits.clear()
        modem.journal.clear()
        modem.says("00d8", refusal(90))
        val (_, refused) = modem.control.control(2, change)
        assertEquals("the modem refused (QMI error 90) with the radio off too", refused)
        assertEquals(listOf(lock, lowPower) + List(QmiControl.ATTEMPTS) { lock } + online, modem.written())
        assertEquals(listOf(QmiControl.LOW_POWER_SETTLE_MS) + List(QmiControl.ATTEMPTS - 1) { QmiControl.LOW_POWER_RETRY_MS } + QmiControl.SETTLE_MS, modem.waits)
        assertEquals(listOf("2 LTE cell lock: QMI error 90 with the radio on; sent with the radio off for a moment — the modem refused (QMI error 90)"), modem.journal)

        // A modem that isn't online (airplane mode) isn't put online by the app: the refusal stands.
        modem.says("002d", done + value(0x01, "01"))
        assertEquals("the modem refused (QMI error 90), and the modem is not online to be put in low power for it", modem.control.control(2, change).second)
        assertEquals(listOf(lock), modem.written())

        // Online requested until the modem confirms; "no effect" means already online.
        modem.says("002d", done + value(0x01, "00"))
        modem.says("00d8", refusal(90), done)
        modem.says("002e", done, refusal(3), refusal(QMI_NO_EFFECT))
        assertNull(modem.control.control(2, change).second)
        assertEquals(listOf(lock, lowPower, lock, online, online), modem.written())
        // Never back online: reported, so the radio can be restored by hand.
        modem.says("00d8", refusal(90), done)
        modem.says("002e", done, refusal(3))
        val stranded = modem.control.control(2, change).second!!
        assertTrue(stranded, stranded.startsWith("the modem did not go online again (the modem refused (QMI error 3)): airplane mode"))
        assertEquals(listOf(lock, lowPower, lock) + List(QmiControl.ATTEMPTS) { online }, modem.written())
    }

    @Test
    fun whatDoesNotFitTheModemIsNotSent() {
        val modem = Modem(known = apart)
        val (held, failure) = modem.control.control(1) { now -> QmiForcing.requests(ForcingCommand.Bands(BandFamily.LTE, setOf(3, 99)), now) }
        assertEquals("LTE bands the modem does not have: 99", failure)
        assertTrue(modem.written().isEmpty())
        assertTrue(modem.waits.isEmpty())
        assertEquals(setOf(1, 3, 78), held.hardware!!.nr)
        // A modem that doesn't report its state isn't asked to change it.
        modem.says("0034", refusal(3))
        val silent = modem.control.control(1) { now -> QmiForcing.requests(ForcingCommand.Mode(NrMode.SA), now) }
        assertEquals("the modem does not tell what it holds: the modem refused (QMI error 3)", silent.second)
        assertNull(silent.first.forcing())
        assertTrue(modem.written().isEmpty())
    }

    @Test
    fun theNrLockIsReadUntilTheModemAnswers() {
        val modem = Modem()
        modem.control.control(1) { emptyList() }
        modem.sent.clear()
        // The read before, then two refusals after the change, then the lock.
        val locked = done + value(0x10, "01000000") + value(0x12, "01" + "98930600" + "00000000")
        modem.says("010f", done + value(0x10, "02000000"), refusal(3), refusal(3), locked)
        val (held, failure) = modem.control.control(1) { now -> QmiForcing.requests(ForcingCommand.LockNrCell(431000, null), now) }
        assertNull(failure)
        assertEquals(431000, held.nrLock!!.cells.single().earfcn)
        assertEquals(4, modem.sent.count { it == "3/1 010f" } - 1)
        assertEquals(listOf(QmiControl.SETTLE_MS, QmiControl.RETRY_MS, QmiControl.RETRY_MS), modem.waits)
    }

    @Test
    fun detachingAndAttachingAgain() {
        val modem = Modem()
        val detach = "3/1 w 0023:10010002"
        val attach = "3/1 w 0023:10010001"
        assertNull(modem.control.reattach(1))
        assertEquals(listOf(detach, attach), modem.sent)
        assertEquals(listOf(QmiControl.REATTACH_PAUSE_MS), modem.waits)
        assertEquals(1, modem.lines.first().getInt("renew"))
        // The attach changes nothing (the modem reattached by itself): sent once more, fine either way.
        modem.sent.clear()
        modem.says("0023", done, refusal(QMI_NO_EFFECT), refusal(QMI_NO_EFFECT))
        assertNull(modem.control.reattach(1))
        assertEquals(listOf(detach, attach, attach), modem.sent)
        // The detach changes nothing: attach anyway, without the wait.
        modem.sent.clear()
        modem.waits.clear()
        modem.says("0023", refusal(QMI_NO_EFFECT), done)
        assertNull(modem.control.reattach(1))
        assertEquals(listOf(detach, attach), modem.sent)
        assertTrue(modem.waits.isEmpty())
        // A detach refused outright stops it; an attach refused after it is reported as such.
        modem.says("0023", refusal(3))
        assertEquals("the detach: the modem refused (QMI error 3)", modem.control.reattach(1))
        modem.says("0023", done, refusal(3))
        assertEquals("detached, but the attach after it: the modem refused (QMI error 3)", modem.control.reattach(1))
    }

    @Test
    fun nrBarredAndLetBack() {
        val modem = Modem()
        val bar = "3/2 w 00de:100400307500000105000601010000"
        assertNull(modem.control.nrCycle(2, 262, 1, false))
        assertEquals(listOf(bar, "3/2 w 005d", "3/2 w 00e0"), modem.sent)
        assertEquals(listOf(1_000L), modem.waits)
        // The bar is lifted on the third try.
        modem.sent.clear()
        modem.waits.clear()
        modem.says("00e0", refusal(3), null, done)
        assertNull(modem.control.nrCycle(2, 262, 1, false))
        assertEquals(listOf(bar, "3/2 w 005d", "3/2 w 00e0", "3/2 w 00e0", "3/2 w 00e0"), modem.sent)
        assertEquals(listOf(1_000L, 500L, 500L), modem.waits)
        // Never lifted: it expires by itself, which is reported. A bar the modem refuses stops there.
        modem.says("00e0", refusal(3))
        assertEquals("the NR bar was not lifted (the modem refused (QMI error 3)): it ends by itself within 30 s", modem.control.nrCycle(2, 262, 1, false))
        modem.sent.clear()
        modem.says("00de", refusal(3))
        assertEquals("the modem did not take the NR bar: the modem refused (QMI error 3)", modem.control.nrCycle(2, 262, 1, false))
        assertEquals(listOf(bar), modem.sent)
        // LTE detach refused, bar lifted: reported as the detach's failure.
        modem.says("00de", done)
        modem.says("00e0", done)
        modem.says("005d", refusal(3))
        assertEquals("the detach from LTE: the modem refused (QMI error 3)", modem.control.nrCycle(2, 262, 1, false))
    }

    @Test
    fun aHelperThatFindsNoModem() {
        val modem = Modem()
        // Before the modem has ever replied this is an error: the phone has no such modem.
        modem.helperFails = "the modem has no such service"
        assertEquals("the modem has no such service", assertThrows(IOException::class.java) { modem.control.control(1) }.message)
        // Once it has, the modem is just away for a while (restarting): nothing read, nothing thrown.
        modem.helperFails = null
        modem.control.control(1)
        modem.helperFails = "the modem has no such service"
        val away = modem.control.control(1)
        assertNull(away.first.selection)
        assertEquals("the modem does not tell what it holds: no answer from the modem (the modem has no such service)", away.second)
    }

    @Test
    fun aRequestThatAnswersLate() {
        val lines = ArrayList<JSONObject>()
        var state = JSONObject().put("ok", true).put("id", 7)
        val pipe = QmiPipe { line -> lines += line; state }
        assertEquals(7, pipe.start(QmiService.NAS, qmiRequest(0x0021) { value(0x10) { u8(7) } }, open = listOf(QmiForcing.bind(2)), write = true, waitMs = 240_000))
        val started = lines.single()
        assertEquals("later", started.getString("cmd"))
        assertEquals("0021:10010007", started.getString("send"))
        assertEquals("[\"0045:01010001\"]", started.getJSONArray("open").toString())
        assertTrue(started.getBoolean("write"))
        assertFalse(started.has("chan"))
        state = JSONObject().put("ok", true).put("state", "waiting").put("ms", 4100)
        assertEquals("waiting", pipe.late(7).state)
        assertEquals(7, lines.last().getInt("id"))
        state = JSONObject().put("ok", true).put("state", "done").put("ms", 61250).put("rx", "0201002100070002040000000000")
        val done = pipe.late(7)
        assertEquals(61250, done.ms)
        assertEquals(14, done.answer!!.size)
        pipe.drop(7)
        assertEquals("drop", lines.last().getString("cmd"))
        state = JSONObject().put("ok", false).put("error", "refused")
        assertThrows(IOException::class.java) { pipe.start(QmiService.NAS, QmiRequest(0x0021)) }
    }
}
