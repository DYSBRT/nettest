package com.efira.app.modem.sec

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The helper's answer on a phone without the modem's engineering menu. The wording is an Exynos 2200 Galaxy's; its
 * first request is the frequency lock, which is not a menu screen.
 */
class EngMenuReplyTest {
    private val galaxy = "the phone has no engineering HAL of the modem (neither " +
        "vendor.samsung_slsi.telephony.hardware.radioExternal.IOemSlsiRadioExternal/default nor " +
        "vendor.samsung_slsi.telephony.hardware.radioExternal@1.0::IOemSlsiRadioExternal/rilExternal: NoSuchElementException)"

    @Test
    fun aMissingHalIsNoMenuWhicheverRequestFoundItOut() {
        // The helper's answer there to "lock", and to a menu screen alike.
        val reply = JSONObject().put("ok", false).put("error", galaxy)
        try {
            reply.orNoMenu()
            fail("a phone without the HAL passed for one that refused a request")
        } catch (failure: NoMenu) {
            // The user-facing sentence in the message, the helper's words in the detail.
            assertEquals(NO_MENU, failure.message)
            assertEquals(galaxy, failure.detail)
        }
    }

    @Test
    fun anyOtherAnswerStaysAsItIs() {
        val lock = JSONObject().put("ok", true).put("lock", listOf(0, 3, 65535, -1, 65535, 65535, 0))
        assertSame(lock, lock.orNoMenu())
        // A modem refusal and a telephony one: not a missing menu.
        val busy = JSONObject().put("ok", false).put("error", "the modem did not answer in 800 ms")
        assertSame(busy, busy.orNoMenu())
        val bare = JSONObject().put("ok", false)
        assertSame(bare, bare.orNoMenu())
        // The same words in a successful answer aren't a refusal either.
        val fine = JSONObject().put("ok", true).put("error", galaxy)
        assertSame(fine, fine.orNoMenu())
    }

    @Test
    fun aRilWithoutTheLockRequestReportsNoLockRecord() {
        // RadioError.REQUEST_NOT_SUPPORTED, the Exynos 5123's answer to request 25: no record, not a failure.
        assertNull(JSONObject().put("ok", false).put("error", "the modem refused (6)").lockRecord())
        assertArrayEquals(intArrayOf(1, 3, 143, 9285, 65535, 65535, 0), JSONObject("""{"ok":true,"lock":[1,3,143,9285,65535,65535,0]}""").lockRecord())
        // Any other refusal, or no answer, still fails the read.
        for (error in listOf("the modem refused (2)", "the modem did not answer")) {
            try {
                JSONObject().put("ok", false).put("error", error).lockRecord()
                fail("«$error» passed for a RIL without the request")
            } catch (failure: java.io.IOException) {
                assertEquals(error, failure.message)
            }
        }
    }

    @Test
    fun aReadThatEndedWithEitherWordingIsAPhoneWithoutTheMenu() {
        assertTrue(saysNoMenu(NO_MENU))
        assertTrue(saysNoMenu(galaxy))
        assertFalse(saysNoMenu(null))
        assertFalse(saysNoMenu(""))
        assertFalse(saysNoMenu("the menu did not answer"))
        assertFalse(saysNoMenu("no «Network Setting» in «Menu»"))
    }
}
