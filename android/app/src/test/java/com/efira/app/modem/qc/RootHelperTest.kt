package com.efira.app.modem.qc

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** Unreadable helper replies, and helper failures as the reading loop maps them: none crashes the app. */
class RootHelperTest {
    @Test
    fun aReplyIsReadAsJson() {
        assertEquals(42, helperReply("efira-sdmd", """{"ok":true,"n":42}""").optInt("n"))
    }

    /** Raw stream bytes read as a line: an I/O failure that doesn't echo the bytes. */
    @Test
    fun aReplyThatIsNotJsonIsAnIoFailure() {
        for (line in listOf("\u0000\u0010ÿ  \u0007", "", "[1,2]", "ok")) {
            try {
                helperReply("efira-sdmd", line)
                fail("read: $line")
            } catch (failure: IOException) {
                assertTrue(failure.message!!.startsWith("efira-sdmd sent a reply that is not JSON (${line.length} characters)"))
                assertFalse(line.isNotBlank() && line in failure.message!!)
            }
        }
    }

    @Test
    fun aHelperThatBrokeOffIsLost() {
        val lost = asRootFailure(IOException("efira-sdmd not connected")) as RootFailure
        assertEquals(RootFailure.Reason.LOST, lost.reason)
        assertEquals("efira-sdmd not connected", lost.message)
        assertEquals(RootFailure.Reason.LOST, (asRootFailure(IOException()) as RootFailure).reason)
        assertEquals(RootFailure.Reason.LOST, (asRootFailure(JSONException("No value for nr")) as RootFailure).reason)
    }

    @Test
    fun aRootFailureStaysWhatItWas() {
        val busy = RootFailure(RootFailure.Reason.BUSY, "com.efira.app reads the modem")
        assertSame(busy, asRootFailure(busy))
        val none = RootFailure(RootFailure.Reason.NO_HELPER, "efira-sdmd unreachable")
        assertSame(none, asRootFailure(none))
    }

    /** A bug isn't a lost helper: it propagates unchanged (and the crash record captures it). */
    @Test
    fun anythingElseIsLetThrough() {
        val bug = IllegalStateException("decoder")
        assertSame(bug, asRootFailure(bug))
    }
}
