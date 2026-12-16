package com.efira.app.modem

import com.efira.app.modem.shizuku.NetworkTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Android's network type preference: mapping a choice to the phone's own type bits, and parsing `service call phone`
 * answers. The Galaxy mask is the one a Galaxy's telephony (SM8850) keeps sending to the modem.
 */
class AndroidTypesTest {
    /** GPRS, EDGE, GSM; UMTS and the HSPAs; LTE with and without aggregation; NR. No CDMA, no TD-SCDMA. */
    private val galaxy = 0xCD387L
    private val all = Rat.entries.toSet()

    @Test
    fun aChoiceIsSpeltInThePhonesOwnTypes() {
        assertEquals(0x80000L, NetworkTypes.within(galaxy, setOf(Rat.NR)))
        // LTE_CA is included: the phone uses it for LTE.
        assertEquals(0xC1000L, NetworkTypes.within(galaxy, setOf(Rat.LTE, Rat.NR)))
        assertEquals(0x4384L, NetworkTypes.within(galaxy, setOf(Rat.WCDMA)))
        assertEquals(0x8003L, NetworkTypes.within(galaxy, setOf(Rat.GSM)))
        assertEquals(galaxy, NetworkTypes.within(galaxy, all))
        // Types missing from the phone's mask are added in its own bits (5G turned off in the phone's settings).
        val no5g = galaxy and 0x80000L.inv()
        assertEquals(0x80000L, NetworkTypes.within(no5g, setOf(Rat.NR)))
        assertEquals(0x81000L or 0x40000L, NetworkTypes.within(no5g, setOf(Rat.LTE, Rat.NR)))
        // whole = true: nothing is removed, missing types are added.
        assertEquals(galaxy, NetworkTypes.within(no5g, all, whole = true))
        assertEquals(galaxy, NetworkTypes.within(galaxy, setOf(Rat.WCDMA, Rat.LTE, Rat.NR), whole = true))
    }

    @Test
    fun thePhonesOwnChoiceIsKeptAndGoesBack() {
        // First change: the current mask is the phone's own.
        val first = AndroidTypes.plan(galaxy, ours = null, before = null, wanted = setOf(Rat.NR), ask = AndroidTypes.Ask.THESE)
        assertEquals(0x80000L, first.mask)
        assertEquals(galaxy, first.own)
        // Next change while Android still holds ours: built from the phone's own mask, not the narrowed one.
        val next = AndroidTypes.plan(0x80000L, ours = 0x80000L, before = galaxy, wanted = setOf(Rat.LTE, Rat.NR), ask = AndroidTypes.Ask.THESE)
        assertEquals(0xC1000L, next.mask)
        assertEquals(galaxy, next.own)
        // Ask.OWN restores the phone's own mask.
        val back = AndroidTypes.plan(0xC1000L, ours = 0xC1000L, before = galaxy, wanted = all, ask = AndroidTypes.Ask.OWN)
        assertEquals(galaxy, back.mask)
        assertEquals(galaxy, back.own)
        // Changed elsewhere since (phone settings: LTE and below): that becomes the phone's own.
        val settings = galaxy and 0x80000L.inv()
        val after = AndroidTypes.plan(settings, ours = 0x80000L, before = galaxy, wanted = setOf(Rat.LTE), ask = AndroidTypes.Ask.THESE)
        assertEquals(0x41000L, after.mask)
        assertEquals(settings, after.own)
        // All technologies while the phone's own mask lacks 5G: 5G is added, the rest stays.
        val wider = AndroidTypes.plan(settings, ours = null, before = null, wanted = all, ask = AndroidTypes.Ask.ALL)
        assertEquals(galaxy, wider.mask)
        // Ask.OWN there: 5G stays out, as the phone had it.
        assertEquals(settings, AndroidTypes.plan(settings, ours = null, before = null, wanted = all, ask = AndroidTypes.Ask.OWN).mask)
        // All but 2G (off by Android's own switch): the phone's mask is left whole.
        val noTwoG = AndroidTypes.plan(galaxy, ours = null, before = null, wanted = setOf(Rat.WCDMA, Rat.LTE, Rat.NR), ask = AndroidTypes.Ask.ALL)
        assertEquals(galaxy, noTwoG.mask)
    }

    @Test
    fun telephonysAnswers() {
        assertEquals(galaxy, AndroidTypes.maskIn("Result: Parcel(00000000 000cd387 00000000  '............')"))
        assertEquals(0x1_0000_0001L, AndroidTypes.maskIn("Result: Parcel(00000000 00000001 00000001  '............')"))
        assertNull(AndroidTypes.maskIn("Result: Parcel(fffffffc 00000000  '........')"))
        assertNull(AndroidTypes.maskIn("service: not found"))

        assertNull(AndroidTypes.taken("Result: Parcel(00000000 00000001   '........')"))
        assertEquals("refused", AndroidTypes.taken("Result: Parcel(00000000 00000000   '........')"))
        assertEquals("exception -4", AndroidTypes.taken("Result: Parcel(fffffffc 00000000  '........')"))
        assertEquals("no answer", AndroidTypes.taken(""))
        assertEquals("su: invalid uid/gid '2000'", AndroidTypes.taken("su: invalid uid/gid '2000'\n"))
    }
}
