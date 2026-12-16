package com.efira.app.modem

import android.app.ApplicationExitInfo
import com.efira.app.modem.CrashLog.Crash
import com.efira.app.modem.CrashLog.Kind
import com.efira.app.modem.log.LogStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** Crash records, Android's exit history, and finding the modem log of the crashed run. */
class CrashLogTest {
    @Test
    fun aRecordIsReadBackByItsFirstLines() {
        val text = CrashLog.head(1_795_523_343_410, 31_252, "java.lang.IllegalStateException") + "Version: 0.4\n\njava.lang.IllegalStateException: a: b\n\tat x.y(Z.kt:1)\n"
        val crash = CrashLog.parse(text.lineSequence(), File("crash.txt"))!!
        assertEquals(1_795_523_343_410, crash.at)
        assertEquals(31_252, crash.pid)
        assertEquals("java.lang.IllegalStateException", crash.what)
        assertEquals(Kind.EXCEPTION, crash.kind)
        // Empty or cut-off records (full disk, or the process died mid-write) give null.
        assertNull(CrashLog.parse("".lineSequence(), null))
        assertNull(CrashLog.parse("Crash: 17955".lineSequence(), null))
    }

    @Test
    fun aCrashBothKnowOfIsTheRecords() {
        val record = Crash(1_000_000, Kind.EXCEPTION, 10, "java.lang.Error", File("a.txt"))
        val merged = CrashLog.merged(
            listOf(record),
            listOf(
                Crash(1_003_000, Kind.EXCEPTION, 10),
                Crash(2_000_000, Kind.NATIVE, 11),
                // Same pid, reused by another process of the app a day earlier.
                Crash(1_000_000 - 86_400_000, Kind.NOT_RESPONDING, 10),
            ),
        )
        assertEquals(listOf(Kind.NATIVE, Kind.EXCEPTION, Kind.NOT_RESPONDING), merged.map { it.kind })
        assertEquals(record, merged[1])
    }

    @Test
    fun onlyTheEndsNobodyAskedForCount() {
        assertEquals(Kind.EXCEPTION, CrashLog.kindOf(ApplicationExitInfo.REASON_CRASH, 100))
        assertEquals(Kind.NATIVE, CrashLog.kindOf(ApplicationExitInfo.REASON_CRASH_NATIVE, 400))
        assertEquals(Kind.NOT_RESPONDING, CrashLog.kindOf(ApplicationExitInfo.REASON_ANR, 100))
        assertEquals(Kind.MEMORY, CrashLog.kindOf(ApplicationExitInfo.REASON_LOW_MEMORY, 100))
        assertNull(CrashLog.kindOf(ApplicationExitInfo.REASON_LOW_MEMORY, 125))
        for (reason in listOf(ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED, ApplicationExitInfo.REASON_EXIT_SELF, ApplicationExitInfo.REASON_OTHER, 16)) {
            assertNull(CrashLog.kindOf(reason, 100))
        }
    }

    @Test
    fun theLogIsTheOneWrittenWhenTheRunEnded() {
        fun log(name: String, from: Long?, to: Long?) = LogStore.Entry(null, null, false, name, 1, from, to, null)
        val minute = 60_000L
        val at = 1_000 * minute
        val before = log("before", at - 90 * minute, at - 40 * minute)
        val crashed = log("crashed", at - 30 * minute, at - 1_000)
        val after = log("after", at + minute, at + 2 * minute)
        assertEquals("crashed", CrashLog.logOf(at, listOf(after, before, crashed, log("cut", null, null)))?.name)
        // No log was open at the crash: one that ended long before belongs to another run.
        assertNull(CrashLog.logOf(at, listOf(after, before)))
    }
}
