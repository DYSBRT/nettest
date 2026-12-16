package com.efira.app.modem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** App lines for the modem log are queued until a log is open and never repeated back to back. */
class ModemJournalTest {
    @Test
    fun linesWaitForALogAndAreNotRepeated() {
        val taken = ArrayList<String>()
        var open = false
        ModemJournal.attach { line -> if (open) taken += "${line.slot} ${line.text}"; open }
        ModemJournal.drain()

        // No log open yet (helpers start before the first reading): lines are queued.
        ModemJournal.add("journal test: efira-qmid started")
        ModemJournal.add("journal test: DIAG lost", slot = 1)
        // A repeated line is kept once.
        ModemJournal.add("journal test: DIAG lost", slot = 1)
        assertTrue(taken.isEmpty())
        assertEquals(listOf("-1 journal test: efira-qmid started", "1 journal test: DIAG lost"), ModemJournal.drain().map { "${it.slot} ${it.text}" })
        assertTrue(ModemJournal.drain().isEmpty())

        // With a log open, lines go straight into it.
        open = true
        ModemJournal.add("journal test: MBN read failed: no list")
        ModemJournal.add("journal test: MBN read failed: no list")
        assertEquals(listOf("-1 journal test: MBN read failed: no list"), taken)
        assertTrue(ModemJournal.drain().isEmpty())
    }
}
