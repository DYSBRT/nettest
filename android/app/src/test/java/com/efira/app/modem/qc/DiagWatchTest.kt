package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a DIAG helper that receives nothing is restarted: only while on a cell, at growing intervals. */
class DiagWatchTest {
    private val watch = DiagWatch()

    /** Restart seconds within [span] from [from]; silence counts from [silentSince] or the last start. */
    private fun starts(from: Long, span: Int, silentSince: Long, logs: Long = 0): List<Int> {
        var since = silentSince
        return (0 until span).filter { second ->
            val now = from + second * 1_000L
            watch.due(now, now - since, logs, onCell = true).also { if (it) since = now }
        }
    }

    @Test
    fun aModemThatLogsIsLeftAlone() {
        for (second in 0 until 600) assertFalse(watch.due(second * 1_000L, 1_200, 5_000, onCell = true))
    }

    @Test
    fun silenceOnACellStartsItAnewEverMoreRarely() {
        assertEquals(listOf(20, 80, 200, 440), starts(1_000_000, 900, silentSince = 1_000_000))
    }

    @Test
    fun logsThatCameBackMakeItQuickAgain() {
        starts(1_000_000, 300, silentSince = 1_000_000)
        assertFalse(watch.due(1_400_000, 500, 40, onCell = true))
        assertTrue(watch.due(1_500_000, 25_000, 40, onCell = true))
        assertFalse(watch.due(1_530_000, 25_000, 40, onCell = true))
        assertTrue(watch.due(1_561_000, 25_000, 40, onCell = true))
    }

    @Test
    fun withoutACellSilenceIsRight() {
        for (second in 0 until 300) assertFalse(watch.due(second * 1_000L, 300_000, 5_000, onCell = false))
        // Back on a cell, the modem gets its grace period first.
        assertFalse(watch.due(300_000, 600_000, 5_000, onCell = true))
        assertFalse(watch.due(319_000, 619_000, 5_000, onCell = true))
        assertTrue(watch.due(320_000, 620_000, 5_000, onCell = true))
    }

    @Test
    fun aHelperThatDoesNotSayIsLeftAlone() {
        for (second in 0 until 300) assertFalse(watch.due(second * 1_000L, null, 0, onCell = true))
    }

    /** Restart seconds within [span] from the first check, for a helper that reads no logs. */
    private fun retries(retry: LogsRetry, span: Int, mayHelp: Boolean = true, from: Long = 5_000_000): List<Int> =
        (0 until span step 5).filter { second -> retry.due(from + second * 1_000L, mayHelp) }

    @Test
    fun aHelperWithoutLogsIsStartedAnewEverMoreRarely() {
        assertEquals(listOf(30, 90, 210, 450, 930, 1_890, 2_850), retries(LogsRetry(), 3_600))
    }

    @Test
    fun aHelperThatCouldFindNothingElseIsLeftAlone() {
        assertEquals(emptyList<Int>(), retries(LogsRetry(), 3_600, mayHelp = false))
    }

    @Test
    fun logsThatCameMakeTheNextTryQuickAgain() {
        val retry = LogsRetry()
        assertEquals(listOf(30, 90, 210), retries(retry, 400))
        retry.reset()
        assertEquals(listOf(30, 90), retries(retry, 200, from = 9_000_000))
    }
}
