package com.efira.app.modem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Parses `service call` output (Pixel 9, Android 17 beta). */
class SimControlTest {
    @Test
    fun oneLine() {
        // ISub.getDefaultDataSubId: no exception, sub 24.
        assertEquals(listOf(0, 24), SimControl.parcelWords("Result: Parcel(\t00000000 00000018   '........')"))
        // A void call.
        assertEquals(listOf(0), SimControl.parcelWords("Result: Parcel(\t00000000    '....')"))
    }

    @Test
    fun theProfilesTheHelperLists() {
        assertEquals(SimControl.Esim(2, 1, 0, 1, true, "vf unlim"), SimControl.esimOf("esim|2|1|0|1|0|1|vf unlim"))
        // Inactive profile with applications disabled; the name contains the separator.
        assertEquals(SimControl.Esim(5, 1, -1, -1, false, "a|b"), SimControl.esimOf("esim|5|1|-1|-1|0|0|a|b"))
        assertNull(SimControl.esimOf("esim|7|1|0|1|1|1|Satellite"))
        assertNull(SimControl.esimOf("error|SecurityException: no"))
        assertNull(SimControl.esimOf(""))
    }

    @Test
    fun notAnAnswer() {
        assertNull(SimControl.parcelWords("service: Service isub does not exist"))
    }

    @Test
    fun exceptionOverLinesWithAQuote() {
        // setUiccApplicationsEnabled(true, 99999): IllegalArgumentException (-3); "doesn't" adds a quote to the text.
        val out = """
            Result: Parcel(
            0x00000000: fffffffd 00000043 00650073 00550074 '....C...s.e.t.U.'
            0x00000010: 00630069 00410063 00700070 0069006c 'i.c.c.A.p.p.l.i.'
            0x00000020: 00610063 00690074 006e006f 00450073 'c.a.t.i.o.n.s.E.'
            0x00000030: 0061006e 006c0062 00640065 0020003a 'n.a.b.l.e.d.:. .'
            0x00000040: 00750053 00730062 00720063 00700069 'S.u.b.s.c.r.i.p.'
            0x00000050: 00690074 006e006f 00640020 0065006f 't.i.o.n. .d.o.e.'
            0x00000060: 006e0073 00740027 00650020 00690078 's.n.'.t. .e.x.i.'
            0x00000070: 00740073 0020002e 00750073 00490062 's.t... .s.u.b.I.'
            0x00000080: 003d0064 00390039 00390039 00000039 'd.=.9.9.9.9.9...'
            0x00000090: 00000000                            '....            ')
        """.trimIndent()
        val words = SimControl.parcelWords(out)!!
        assertEquals(37, words.size)
        assertEquals(-3, words[0])
        assertEquals("setUiccApplicationsEnabled: Subscription doesn't exist. subId=99999", SimControl.exceptionMessage(words))
    }
}
