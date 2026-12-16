package com.efira.app.modem

import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a call runs over: the modem's RTP tag, the SIP access, Android's registration, the serving cell, in that order. */
class CallTechnologyTest {
    private var number = 0L

    private fun sip(text: String, up: Boolean?) = L3Message(++number, 5_000, 1, L3Layer.SIP, up, null, SipText(text).name, null, null, null, text.toByteArray())

    private fun message(first: String, id: String, cseq: String, access: String?) =
        "$first\r\nCall-ID: $id\r\nCSeq: $cseq\r\n" + (access?.let { "P-Access-Network-Info: $it\r\n" } ?: "") + "\r\n"

    @Test
    fun theModemsTagThenSipThenAndroidThenTheCell() {
        assertEquals(ImsVoice.WIFI, callTechnology(ImsVoice.WIFI, ImsVoice.LTE, null, nr = false))
        assertEquals(ImsVoice.WIFI, callTechnology(null, ImsVoice.WIFI, ImsVoice.LTE, nr = true))
        assertEquals(ImsVoice.NR, callTechnology(null, ImsVoice.NR, null, nr = false))
        assertEquals(ImsVoice.WIFI, callTechnology(null, null, ImsVoice.WIFI, nr = true))
        assertEquals(ImsVoice.CROSS_SIM, callTechnology(null, null, ImsVoice.CROSS_SIM, nr = false))
        // Android's LTE or NR is not taken: the serving cell decides.
        assertEquals(ImsVoice.NR, callTechnology(null, null, ImsVoice.LTE, nr = true))
        assertEquals(ImsVoice.LTE, callTechnology(null, null, ImsVoice.NR, nr = false))
    }

    @Test
    fun accessNetworks() {
        fun access(value: String) = SipText(message("SIP/2.0 200 OK", "a", "1 INVITE", value)).access
        assertEquals(ImsVoice.WIFI, access("IEEE-802.11;i-wlan-node-id=ffffffffffff"))
        assertEquals(ImsVoice.WIFI, access("IEEE-802.11ac;country=RU"))
        assertEquals(ImsVoice.LTE, access("3GPP-E-UTRAN-FDD;utran-cell-id-3gpp=25001123456789ab"))
        assertEquals(ImsVoice.NR, access("3GPP-NR-TDD;nrcgi=262030000000001"))
        assertNull(access("3GPP-UTRAN-FDD;utran-cell-id-3gpp=2500112345678"))
        assertNull(SipText(message("SIP/2.0 200 OK", "a", "1 INVITE", null)).access)
    }

    @Test
    fun aCallTakesItsAccessFromThePhonesOwnMessages() {
        val tracker = VolteTracker()
        tracker.on(sip(message("INVITE tel:+79161234567 SIP/2.0", "w1", "1 INVITE", "IEEE-802.11"), up = true))
        assertEquals(ImsVoice.WIFI, tracker.of(0)!!.access)
        // One in a message to the phone is not its own.
        tracker.on(sip(message("SIP/2.0 200 OK", "w1", "1 INVITE", "3GPP-E-UTRAN-FDD"), up = false))
        assertEquals(ImsVoice.WIFI, tracker.of(0)!!.access)
        // A message without the header keeps it.
        tracker.on(sip(message("ACK sip:x SIP/2.0", "w1", "1 ACK", null), up = true))
        assertEquals(ImsVoice.WIFI, tracker.of(0)!!.access)
        // The handover to LTE: a re-INVITE naming the new access.
        tracker.on(sip(message("INVITE sip:x SIP/2.0", "w1", "2 INVITE", "3GPP-E-UTRAN-FDD;utran-cell-id-3gpp=25001123456789ab"), up = true))
        assertEquals(ImsVoice.LTE, tracker.of(0)!!.access)
    }
}
