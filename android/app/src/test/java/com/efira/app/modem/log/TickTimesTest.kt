package com.efira.app.modem.log

import com.efira.app.modem.qc.QcLogRaw
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Signalling timed by the modem's clock: what it kept from before the session, live messages left alone. Made-up data. */
class TickTimesTest {
    private val start = 1_800_000_000_000L
    private var number = 0L

    /** A message that happened at [real] and arrived at [arrived]; the modem clock read [base] at [start]. */
    private fun raw(real: Long, arrived: Long = real, base: Long = 1_000_000L, sim: Int = 1) =
        QcLogRaw(number++, arrived, sim, 0x6108, byteArrayOf(), ((base + (real - start) * TickTimes.TICKS_A_SECOND / 1000) and 0xFFFF_FFFFL))

    @Test
    fun keptMessagesGetTheirOwnTimesOnceALiveOneArrives() {
        val times = TickTimes()
        // Handed over by kind (SIM 2 first), all stamped at the start; the oldest an hour back.
        val kept = listOf(raw(start - 40_000, start, sim = 2), raw(start - 3_600_000, start), raw(start - 61_000, start), raw(start - 1_500, start))
        assertTrue(times.signals(kept).isEmpty())
        assertTrue(times.reading(start + 1_000).isEmpty())
        val out = times.signals(listOf(raw(start + 1_200)))
        assertEquals(listOf(start - 3_600_000, start - 61_000, start - 40_000, start - 1_500, start + 1_200), out.map { it.at })
        // Later live messages, up to half a second late, keep their arrival times.
        val next = listOf(raw(start + 5_000, start + 5_400), raw(start + 5_100))
        assertEquals(listOf(start + 5_400, start + 5_100), times.signals(next).map { it.at })
        // A kept one later in the session (the helper restarted) is timed by the clock already read.
        assertEquals(listOf(start - 20_000), times.signals(listOf(raw(start - 20_000, start + 9_000))).map { it.at })
    }

    @Test
    fun withNothingLiveTheKeptOnesStayAsTheyCame() {
        val times = TickTimes()
        // A registration 22 s before the session: its newest message would set the clock 22 s wrong.
        val kept = listOf(raw(start - 23_000, start), raw(start - 22_500, start))
        assertTrue(times.signals(kept).isEmpty())
        assertTrue(times.reading(start + 4_000).isEmpty())
        assertEquals(listOf(start, start), times.reading(start + 5_000).map { it.at })
        // The next batch before a live message comes as it came too.
        assertEquals(listOf(start + 600), times.signals(listOf(raw(start - 10_000, start + 600))).map { it.at })
        // A live one minutes later sets the clock for what follows.
        assertEquals(listOf(start + 300_000), times.signals(listOf(raw(start + 300_000))).map { it.at })
        assertEquals(listOf(start + 290_000), times.signals(listOf(raw(start + 290_000, start + 305_000))).map { it.at })
    }

    @Test
    fun whatIsHeldAtTheEndIsGivenOutAsItCame() {
        val times = TickTimes()
        times.signals(listOf(raw(start - 10_000, start), raw(start, start)))
        assertEquals(listOf(start, start), times.rest().map { it.at })
    }

    @Test
    fun theClockWrapsEvery2To32Ticks() {
        val times = TickTimes()
        // The clock passes 2³² between the kept message and the live one.
        val base = (1L shl 32) - TickTimes.TICKS_A_SECOND
        val kept = raw(start - 2_000, start, base)
        val live = raw(start + 1_500, base = base)
        assertTrue(kept.tick!! > live.tick!!)
        times.signals(listOf(kept))
        assertEquals(listOf(start - 2_000, start + 1_500), times.signals(listOf(live)).map { it.at })
    }

    @Test
    fun aRestartedModemClockIsTakenAsNewNotAsOld() {
        val times = TickTimes()
        times.signals(listOf(raw(start, start, base = 2_000_000_000), raw(start + 1_500, base = 2_000_000_000)))
        // The modem restarted: its clock starts over, 17 hours behind the one read before.
        val restarted = listOf(raw(start + 60_000, base = 100), raw(start + 60_200, base = 100))
        assertEquals(listOf(start + 60_000, start + 60_200), times.signals(restarted).map { it.at })
        // And is read from now on.
        assertEquals(listOf(start + 50_000), times.signals(listOf(raw(start + 50_000, start + 61_000, base = 100))).map { it.at })
    }

    @Test
    fun theHelpersClockTimesTheHandOverAtOnce() {
        val times = TickTimes()
        // The modem's answer at the session's start, read live by the helper: no message.
        val clock = raw(start + 30)
        val reading = com.efira.app.modem.sec.SdmRaw.clock(clock.at, clock.tick!!)
        assertEquals(null, com.efira.app.modem.qc.QcDecode.log(reading))
        // A registration 22 s back, handed over with nothing live after it (flight mode).
        val kept = listOf(raw(start - 23_000, start), raw(start - 22_500, start))
        assertEquals(listOf(start - 23_000, start - 22_500, start + 30), times.signals(listOf(reading) + kept).map { it.at })
    }

    @Test
    fun messagesWithoutATickPassAsTheyCame() {
        val times = TickTimes()
        val plain = QcLogRaw(1, start, 1, 0xB0C0, byteArrayOf())
        assertEquals(listOf(plain), times.signals(listOf(plain)))
    }
}
