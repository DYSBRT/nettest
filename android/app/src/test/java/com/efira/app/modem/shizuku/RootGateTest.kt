package com.efira.app.modem.shizuku

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Binder calls written as the shell's `service call` and parsed back ([ServiceCall]), as used for the shell user on a
 * rooted phone without Shizuku ([RootGate]). Outputs are real, from Android 12 and Android 17, which format their
 * lines differently.
 */
class RootGateTest {
    /**
     * Builds a parcel as Android does: little-endian words; a string as its length, UTF-16 characters and a zero,
     * padded to a whole word.
     */
    private class Packed {
        private val bytes = ByteArrayOutputStream()

        fun word(value: Int) = apply { for (byte in 0 until 4) bytes.write(value ushr (byte * 8) and 0xFF) }

        fun long(value: Long) = word(value.toInt()).word((value ushr 32).toInt())

        fun text(value: String) = apply {
            word(value.length)
            for (char in value) {
                bytes.write(char.code and 0xFF)
                bytes.write(char.code ushr 8)
            }
            bytes.write(0)
            bytes.write(0)
            while (bytes.size() % 4 != 0) bytes.write(0)
        }

        fun done(): ByteArray = bytes.toByteArray()
    }

    private val telephony = "com.android.internal.telephony.ITelephony"

    /** A call header from Android 11 on: strict-mode policy, work source (none), system marker, interface name. */
    private fun opened(name: String = telephony) = Packed().word(0x80000000.toInt()).word(-1).word(0x53595354).text(name)

    @Test
    fun whatACallCarriesStartsAfterItsOpening() {
        val call = opened().word(3).word(0).done()
        assertEquals(telephony, ServiceCall.interfaceIn(call))
        assertEquals(call.size - 8, ServiceCall.carriedFrom(call))
        // A call with no arguments ends after its header.
        val bare = opened("com.android.internal.telephony.ISub").done()
        assertEquals(bare.size, ServiceCall.carriedFrom(bare))
        // Android 10 has no marker yet; Android 9 only the strict-mode policy.
        val ten = Packed().word(0).word(-1).text(telephony).word(7).done()
        assertEquals(telephony, ServiceCall.interfaceIn(ten))
        assertEquals(ten.size - 4, ServiceCall.carriedFrom(ten))
        val nine = Packed().word(0).text(telephony).word(7).done()
        assertEquals(nine.size - 4, ServiceCall.carriedFrom(nine))
        // An OEM interface, and a nested one.
        assertEquals("com.android.internal.telephony.ISemTelephony", ServiceCall.interfaceIn(opened("com.android.internal.telephony.ISemTelephony").word(0).done()))
        assertEquals("a.b.Outer\$IInner", ServiceCall.interfaceIn(opened("a.b.Outer\$IInner").done()))
    }

    @Test
    fun bytesThatDoNotOpenAsACallAreNotSent() {
        assertNull(ServiceCall.carriedFrom(ByteArray(0)))
        assertNull(ServiceCall.carriedFrom(Packed().word(1).word(2).done()))
        // A truncated name, an unterminated one, and one that is no interface.
        assertNull(ServiceCall.carriedFrom(opened().done().copyOf(40)))
        assertNull(ServiceCall.carriedFrom(Packed().word(0).word(-1).word(0x53595354).word(2).word(0x00620061).word(0x00630063).done()))
        assertNull(ServiceCall.interfaceIn(opened("rm -rf /; echo").done()))
        assertNull(ServiceCall.interfaceIn(opened("it's").done()))
    }

    @Test
    fun aCallGoesOutWordByWord() {
        // getAllowedNetworkTypesForReason(subscription 2, the user reason).
        val read = opened().word(2).word(0).done()
        assertEquals("service call phone 107 i32 2 i32 0", ServiceCall.command("phone", 107, read, ServiceCall.carriedFrom(read)!!))
        // setAllowedNetworkTypesForReason(2, user reason, Galaxy-specific types): a long is two words, low one first.
        val write = opened().word(2).word(0).long(0xCD387L).done()
        assertEquals("service call phone 108 i32 2 i32 0 i32 840583 i32 0", ServiceCall.command("phone", 108, write, ServiceCall.carriedFrom(write)!!))
        // The command reads numbers as signed: a word with the top bit set is passed as negative.
        val signed = opened().word(-1).word(0x80000000.toInt()).word(0x7FFFFFFF).done()
        assertEquals("service call phone 5 i32 -1 i32 -2147483648 i32 2147483647", ServiceCall.command("phone", 5, signed, ServiceCall.carriedFrom(signed)!!))
        // A string goes as its words: the length, then two characters per word.
        val named = opened().word(1).text("abc").done()
        assertEquals("service call phone 9 i32 1 i32 3 i32 6422625 i32 99", ServiceCall.command("phone", 9, named, ServiceCall.carriedFrom(named)!!))
        // No arguments: just the call code.
        val bare = opened().done()
        assertEquals("service call isub 4", ServiceCall.command("isub", 4, bare, bare.size))
        // A service name is one shell word whatever it contains.
        assertEquals("service call 'a b' 1", ServiceCall.command("a b", 1, bare, bare.size))
    }

    @Test(expected = IllegalArgumentException::class)
    fun halfAWordIsNotSent() {
        val call = opened().word(1).done()
        ServiceCall.command("phone", 1, call.copyOf(call.size - 2), ServiceCall.carriedFrom(call)!!)
    }

    @Test
    fun aShortAnswerIsOneLine() {
        // No exception, then a two-word long (0xCD387).
        val answer = ServiceCall.answer("Result: Parcel(00000000 000cd387 00000000 '................')\n")
        assertNull(answer.problem)
        assertArrayEquals(Packed().word(0).long(0xCD387L).done(), answer.bytes)
        // No exception, then true.
        assertArrayEquals(Packed().word(0).word(1).done(), ServiceCall.answer("Result: Parcel(00000000 00000001   '........')").bytes)
    }

    @Test
    fun aLongAnswerComesInLinesLedByTheirPlace() {
        // Android 12: each line indented.
        val twelve = """
            |Result: Parcel(
            |  0x00000000: 00000029 006f0063 002e006d 006e0061 ')...c.o.m...a.n.'
            |  0x00000010: 00720064 0069006f 002e0064 006e0069 'd.r.o.i.d...i.n.'
            |  0x00000020: 00650074 006e0072 006c0061 0074002e 't.e.r.n.a.l...t.'
            |  0x00000030: 006c0065 00700065 006f0068 0079006e 'e.l.e.p.h.o.n.y.'
            |  0x00000040: 0049002e 00650054 0065006c 00680070 '..I.T.e.l.e.p.h.'
            |  0x00000050: 006e006f 00000079                   'o.n.y...        ')
            |""".trimMargin()
        val named = Packed().text(telephony).done()
        assertArrayEquals(named, ServiceCall.answer(twelve).bytes)
        // Android 17: a tab after the bracket, no indent.
        val seventeen = "Result: Parcel(\t\n" + twelve.lines().drop(1).joinToString("\n") { it.trim() }
        assertArrayEquals(named, ServiceCall.answer(seventeen).bytes)
    }

    @Test
    fun theCharactersBesideTheWordsAreNotWords() {
        // The ASCII column may look like hex words, contain a quote, or look like an offset.
        val out = """
            |Result: Parcel(
            |  0x00000000: 00000000 00000008 00610064 00640061 '........d.a.a.d.'
            |  0x00000010: 30303030 30303030 27272727 3a307830 '00000000''''0x0:'
            |  0x00000020: 00000000                            '....            ')
            |""".trimMargin()
        val bytes = ServiceCall.answer(out).bytes
        assertNotNull(bytes)
        assertEquals(36, bytes!!.size)
        assertArrayEquals(Packed().word(0).word(8).word(0x00610064).word(0x00640061).word(0x30303030).word(0x30303030).word(0x27272727).word(0x3a307830).word(0).done(), bytes)
    }

    @Test
    fun anExceptionComesBackAsTheAnswerItIs() {
        // SecurityException (−1) with its message: the proxy unpacking the answer throws it, as over a binder.
        val out = "Result: Parcel(\n  0x00000000: ffffffff 00000002 0070006f 00000000 '........o.p.....')\n"
        assertArrayEquals(Packed().word(-1).text("op").done(), ServiceCall.answer(out).bytes)
    }

    @Test
    fun anAnswerWithNothingInItIsEmpty() {
        val answer = ServiceCall.answer("Result: Parcel(NULL)\n")
        assertNull(answer.problem)
        assertEquals(0, answer.bytes!!.size)
    }

    @Test
    fun theObjectsAnAnswerHoldsAreLeftOut() {
        val out = """
            |Result: Parcel(
            |  0x00000000: 00000000 73682a85 00000113 00000001 '.....*hs........'
            |  0x00000010: 00000000 00000000 00000000 0000000c '................'
            |Object #0 @ 0x4: 0x73682a85 = 0x1)
            |""".trimMargin()
        assertEquals(32, ServiceCall.answer(out).bytes!!.size)
    }

    @Test
    fun theCommandsOwnComplaintIsAProblem() {
        val missing = ServiceCall.answer("service: Service isemtelephony does not exist\n")
        assertNull(missing.bytes)
        assertEquals("service: Service isemtelephony does not exist", missing.problem)
        // Root not granted, or a `su` that takes no user: the first thing it printed.
        assertEquals("Permission denied", ServiceCall.answer("\nPermission denied\n").problem)
        assertEquals("no answer", ServiceCall.answer("").problem)
        // The call could not be sent to the service at all.
        val failed = ServiceCall.answer("Result: Parcel(Error: 0xffffffffffffffb6 \"Not a data message\")\n")
        assertNull(failed.bytes)
        assertEquals("Error: 0xffffffffffffffb6 \"Not a data message\"", failed.problem)
    }

    @Test
    fun aServiceIsFoundOrNot() {
        assertTrue(ServiceCall.found("Service phone: found\n"))
        assertFalse(ServiceCall.found("Service isemtelephony: not found\n"))
        assertTrue(ServiceCall.missing("Service isemtelephony: not found\n"))
        assertFalse(ServiceCall.missing("Service phone: found\n"))
        // Neither: the command didn't run.
        for (nothing in listOf("", "/system/bin/sh: service: inaccessible or not found\n", "Permission denied\n")) {
            assertFalse(ServiceCall.found(nothing))
            assertFalse(ServiceCall.missing(nothing))
        }
    }

    /** A `su` that answers [answer] to every command and records which user it was asked to run as. */
    private class Su(val takesUser: Boolean = true, val answer: (String) -> String) {
        val asked = ArrayList<String>()

        val run: (String?, String, Long) -> String = { user, command, _ ->
            asked += (user ?: "root") + ": " + command
            when {
                command == "id -u" -> if (user == null) "0\n" else if (takesUser) "$user\n" else "su: invalid uid/gid '-c'\n"
                else -> answer(command)
            }
        }
    }

    @Test
    fun aMissingServiceIsAskedForAgainAndAFoundOneIsNot() {
        var there = false
        val su = Su { "Service isemtelephony: ${if (there) "found" else "not found"}\n" }
        val gate = RootGate(su.run)
        // binder() returns a real Android binder; only the service lookup runs here.
        assertNull(gate.binder("isemtelephony"))
        assertNull(gate.binder("isemtelephony"))
        assertEquals(listOf("2000: id -u", "2000: service check isemtelephony", "2000: service check isemtelephony"), su.asked)
        there = true
        assertNotNull(gate.binder("isemtelephony"))
        assertNotNull(gate.binder("isemtelephony"))
        assertEquals(4, su.asked.size)
        assertFalse(gate.hears)
        assertTrue(gate.asShellUser)
        assertEquals("com.android.shell", gate.caller)
    }

    @Test
    fun whereSuNamesNoUserTheCallsAreRootsOwn() {
        val su = Su(takesUser = false) { "Service phone: found\n" }
        val gate = RootGate(su.run)
        assertNotNull(gate.binder("phone"))
        assertEquals(listOf("2000: id -u", "root: service check phone"), su.asked)
        assertFalse(gate.asShellUser)
        assertEquals("root", gate.caller)
        assertEquals("Service phone: found\n", gate.shell("service check phone", 1_000))
    }

    @Test
    fun aShellThatDidNotRunIsNotAMissingService() {
        val gate = RootGate(Su { "Permission denied\n" }.run)
        try {
            gate.binder("phone")
            throw AssertionError("a su that ran nothing passed for a phone without telephony")
        } catch (failure: IOException) {
            assertEquals("root's shell did not run `service`: Permission denied", failure.message)
        }
    }
}
