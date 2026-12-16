package com.efira.app.modem.shizuku

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemCallsTest {
    private val int = Integer.TYPE
    private val long = java.lang.Long.TYPE
    private val flag = java.lang.Boolean.TYPE
    private val text = String::class.java

    private fun laid(types: Array<Class<*>>, vararg given: Any?): Array<Any?>? = laidOut(types, given) { "the.caller" }

    @Test
    fun valuesTakeTheFirstPlacesAndWhoCallsIsFilledIn() {
        // A release appended caller and feature parameters: the first gets the package, the second null.
        assertArrayEquals(arrayOf<Any?>(5, "the.caller", null), laid(arrayOf(int, text, text), 5))
        // No values at all: every parameter gets its default.
        assertArrayEquals(arrayOf<Any?>(0, false, 0L), laid(arrayOf(int, flag, long)))
        assertArrayEquals(arrayOf<Any?>(), laid(arrayOf()))
    }

    @Test
    fun aParameterAddedInTheMiddleIsSteppedOver() {
        val request = listOf("a")
        // (subscription, a new flag, the request, caller) given only the subscription and the request.
        assertArrayEquals(arrayOf<Any?>(7, false, request, "the.caller"), laid(arrayOf(int, flag, List::class.java, text), 7, request))
        // An activity start given only the calling package and the intent (here: a list).
        val start = laid(arrayOf(Runnable::class.java, text, text, List::class.java, text, int, int), "com.android.shell", request)
        assertArrayEquals(arrayOf<Any?>(null, "com.android.shell", null, request, null, 0, 0), start)
    }

    @Test
    fun aTextGivenIsNotTakenForTheCaller() {
        assertArrayEquals(arrayOf<Any?>("capability", null, 0), laid(arrayOf(text, text, int), "capability"))
        assertArrayEquals(arrayOf<Any?>("a.package", "a.permission", 0), laid(arrayOf(text, text, int), "a.package", "a.permission"))
    }

    @Test
    fun numbersAreShapedToTheirPlaces() {
        val values = laid(arrayOf(int, long), 1L, 2)!!
        assertTrue(values[0] is Int && values[1] is Long)
        assertArrayEquals(arrayOf<Any?>(1, 2L), values)
    }

    @Test
    fun aValueWithNoPlaceMakesTheFormUnfit() {
        assertNull(laid(arrayOf(int), 1, 2))
        // Strictly in order: a string can't wait for a number given after it.
        assertNull(laid(arrayOf(int, text), "x", 1))
        assertNull(laid(arrayOf(flag), 1))
        assertNull(laid(arrayOf(int), null))
    }

    @Suppress("unused")
    private class Telephony {
        fun mode(subscription: Int): Int = subscription * 2
        fun mode(subscription: Int, caller: String, feature: String?): String = "$subscription $caller $feature"
        fun named(subscription: Int, caller: String, feature: String?): String = "$subscription $caller $feature"
        fun set(subscription: Int, mask: Long): Boolean = subscription == 1 && mask == 5L
        fun refuse(): Int = throw IllegalStateException("not now")
    }

    @Test
    fun aCallGoesToTheShortestFormThatTakesItsValues() {
        val telephony = Remote(Telephony()) { "the.caller" }
        assertEquals(6, telephony.call("mode", 3))
        assertEquals("3 the.caller null", telephony.call("named", 3))
        assertEquals("3 other null", telephony.call("mode", 3, "other"))
        assertEquals(true, telephony.call("set", 1, 5))
        assertTrue(telephony.has("mode") && telephony.has("mode", 3) && !telephony.has("mode", 2) && !telephony.has("gone"))
    }

    @Test
    fun whatACallThrowsComesOutAsItself() {
        val telephony = Remote(Telephony()) { "the.caller" }
        assertEquals("not now", (runCatching { telephony.call("refuse") }.exceptionOrNull() as IllegalStateException).message)
        assertEquals("gone", (runCatching { telephony.call("gone", 1) }.exceptionOrNull() as NoSuchCall).call)
        // No signature of "set" takes a string.
        assertTrue(runCatching { telephony.call("set", "text") }.exceptionOrNull() is NoSuchCall)
    }

    @Test
    fun aWordForTheShellIsQuotedOnlyWhenItHasTo() {
        assertEquals("/data/app/base.apk", "/data/app/base.apk".asShellWord())
        assertEquals("com.efira.app/.Main", "com.efira.app/.Main".asShellWord())
        assertEquals("'a b'", "a b".asShellWord())
        assertEquals("''", "".asShellWord())
        assertEquals("'it'\\''s'", "it's".asShellWord())
        assertEquals("'\$HOME;ls'", "\$HOME;ls".asShellWord())
    }

    @Test
    fun anAtAnswerIsItsLinesWithoutTheEchoAndEndsInAVerdict() {
        assertEquals(listOf("+CSQ: 21,99", "OK"), atLines("AT+CSQ\r\r\n+CSQ: 21,99\r\n\r\nOK\r\n", "AT+CSQ"))
        assertEquals(emptyList<String>(), atLines("\r\n", "AT"))
        for (verdict in listOf("OK", "ERROR", "+CME ERROR: 100", "+CMS ERROR: 500", "+CME ERROR")) assertTrue(verdict, isAtVerdict(verdict))
        for (other in listOf("+CSQ: 21,99", "OKAY", "NO ERROR", "")) assertFalse(other, isAtVerdict(other))
    }

    @Test
    fun aMakersClassNamesTheJarItIsLikelyIn() {
        assertEquals(setOf("mediatek", "telephony", "mtk"), MakerFramework.words("com.mediatek.internal.telephony.IMtkTelephonyEx\$Stub"))
        assertEquals(setOf("telephony", "oplus"), MakerFramework.words("com.android.internal.telephony.IOplusTelephonyExt"))
    }

    @Test
    fun aMaskIsWrittenWithItsGenerations() {
        assertEquals("not said", NetworkTypes.text(null))
        assertEquals("0x81000: LTE NR", NetworkTypes.text(0x81000L))
        assertEquals("0x20000000: nothing known", NetworkTypes.text(0x20000000L))
    }
}
