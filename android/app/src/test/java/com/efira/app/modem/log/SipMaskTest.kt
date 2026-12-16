package com.efira.app.modem.log

import com.efira.app.modem.SipText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** SipMask: SIP rebuilt only from parts that identify neither the subscriber nor the location. */
class SipMaskTest {
    private val mask = IdMask(Random(1), KnownIds())

    private fun masked(text: String): String = SipMask.masked(text.trimIndent().replace("\n", "\r\n"), mask)!!.also { assertNull(it, SipMask.leak(it)) }

    private val invite = """
        INVITE tel:+4915112345678;phone-context=ims.example.net SIP/2.0
        Via: SIP/2.0/TCP [2a01:598:abcd::1]:5060;branch=z9hG4bK12345
        Max-Forwards: 70
        Route: <sip:pcscf.example.net;lr>
        P-Access-Network-Info: 3GPP-E-UTRAN-FDD;utran-cell-id-3gpp=262011234567890ab
        From: <sip:+4917012345678@ims.example.net>;tag=abc123
        To: <tel:+4915112345678;phone-context=ims.example.net>
        Call-ID: 9f8e7d6c5b4a@[2a01:598:abcd::1]
        CSeq: 8412345 INVITE
        Contact: <sip:262011234567890@[2a01:598:abcd::1]:5060>;+sip.instance="<urn:gsma:imei:35209900-176148-0>"
        User-Agent: Maker Model/35209900
        P-Preferred-Identity: <sip:+4917012345678@ims.example.net>
        Security-Verify: ipsec-3gpp;q=0.5;alg=hmac-sha-1-96;ealg=aes-cbc;spi-c=123456789;port-c=5064
        Authorization: Digest username="262011234567890@private.example.net"
        Supported: 100rel, timer, precondition
        Content-Type: application/sdp
        Content-Length: 300

        v=0
        o=- 1234567 1234567 IN IP6 2a01:598:abcd::1
        s=-
        c=IN IP6 2a01:598:abcd::1
        t=0 0
        m=audio 49152 RTP/AVP 104 110
        b=AS:49
        a=rtpmap:104 EVS/16000/1
        a=fmtp:104 br=5.9-24.4; bw=nb-swb
        a=rtpmap:110 telephone-event/16000
        a=candidate:1 1 UDP 2130706431 10.0.0.1 49152 typ host
        a=sendrecv
        m=video 49154 RTP/AVP 113
    """

    @Test
    fun theNumbersItNamesAreLookedForInTheRestOfTheCopy() {
        val known = KnownIds()
        SipMask.learn(invite.trimIndent(), known)
        // The callee, the caller, the IMSI (as user and in the digest) and the IMEI.
        assertEquals(setOf("4915112345678", "4917012345678", "262011234567890", "352099001761480"), known.digits)
    }

    @Test
    fun aCallKeepsItsShape() {
        val text = masked(invite)
        for (secret in listOf("49151", "49170", "26201", "example", "2a01", "352099", "z9hG", "12345", "49152", "10.0.0.1", "Maker")) assertFalse(secret, secret in text)
        val sip = SipText(text)
        assertEquals("INVITE", sip.method)
        assertEquals("INVITE", sip.cseqMethod)
        assertEquals("call1@anonymous.invalid", sip.callId)
        assertEquals("3GPP-E-UTRAN-FDD", sip.header("P-Access-Network-Info"))
        assertEquals("ipsec-3gpp;q=0.5;alg=hmac-sha-1-96;ealg=aes-cbc", sip.header("Security-Verify"))
        assertEquals("100rel, timer, precondition", sip.header("Supported"))
        assertEquals(mapOf(104 to "EVS/16000/1", 110 to "telephone-event/16000"), sip.codecs)
        assertTrue(sip.video)
        // An in-dialog request keeps its tag; the same call keeps the same masked Call-ID.
        assertTrue(";tag=" in SipText(masked(invite.replace("ims.example.net>\n        Call", "ims.example.net>;tag=77\n        Call"))).header("To")!!)
        assertEquals("call1@anonymous.invalid", SipText(masked(invite)).callId)
    }

    @Test
    fun answersKeepTheirCodeNotTheirWords() {
        val text = masked("""
            SIP/2.0 403 Forbidden 11030030325 node7.example.net
            From: <sip:a@b>
            To: <sip:a@b>;tag=1
            Call-ID: x
            CSeq: 5 REGISTER
            Contact: <sip:a@1.2.3.4>;expires=600000
            Reason: Q.850;cause=16;text="Normal call clearing"
            P-Associated-URI: <tel:+4917012345678>
        """)
        assertEquals("403 Forbidden", SipText(text).statusText)
        assertTrue(";expires=600000" in text)
        assertEquals("Q.850;cause=16;text=\"Normal call clearing\"", SipText(text).header("Reason"))
    }

    @Test
    fun emergencyAndUssdStayWhatTheyAre() {
        assertEquals("INVITE urn:service:sos SIP/2.0", masked(invite.replace("tel:+4915112345678;phone-context=ims.example.net SIP", "urn:service:sos.police SIP")).lines().first().trim())
        val ussd = masked("""
            INFO sip:+49170@h SIP/2.0
            Call-ID: y
            Content-Type: application/vnd.3gpp.ussd+xml

            <ussd-data><ussd-string>Your balance is 12.34</ussd-string></ussd-data>
        """)
        assertFalse("balance" in ussd)
        assertTrue("<ussd-string>" in ussd)
        val registration = masked("""
            NOTIFY sip:a@b SIP/2.0
            Call-ID: z
            Content-Type: application/reginfo+xml

            <reginfo><registration aor="sip:+49170@h" id="1" state="terminated"><contact/></registration></reginfo>
        """)
        assertTrue("<registration state=\"terminated\"/>" in registration)
    }

    @Test
    fun aShortMessageIsItsKindAlone() {
        val body = intArrayOf(1, 0x2A, 7, 0x11, 0x21, 0x33, 0x44, 0x55, 0x66, 0x77, 0, 5, 2).map { it.toChar() }.joinToString("") + "hello"
        val text = SipMask.masked("MESSAGE sip:a@b SIP/2.0\r\nCall-ID: m\r\nContent-Type: application/vnd.3gpp.sms\r\n\r\n$body", mask)!!
        assertNull(SipMask.leak(text))
        // RP-DATA from the network, no addresses, one octet: a delivery report.
        assertEquals("\u0001\u0000\u0000\u0000\u0001\u0002", text.substringAfter("\r\n\r\n"))
    }

    @Test
    fun whatIsLeftInIsFound() {
        assertNotNull(SipMask.leak(invite))
        assertNotNull(SipMask.leak("INVITE tel:112 SIP/2.0"))
        assertNotNull(SipMask.leak("X: 12345"))
        assertNotNull(SipMask.leak("From: me@home"))
        assertNull(SipMask.masked("not SIP at all", mask))
    }
}
