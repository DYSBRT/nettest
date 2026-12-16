package com.efira.app.modem.asn1

import com.efira.app.modem.SipText
import com.efira.app.modem.qc.L3
import com.efira.app.modem.qc.L3Layer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** SMS TPDUs (TS 23.040) and SMS in IMS SIP, on made-up messages (numbers and texts invented). */
class SmsTpduTest {
    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun tpdu(hex: String, fromPhone: Boolean, error: Boolean = false) = SmsTpdu.decode("tpdu", bytes(hex), fromPhone, error)

    private fun AsnNode.at(path: String): String? = path.split('/').fold(this as AsnNode?) { node, name -> node?.children?.firstOrNull { it.name == name } }?.value

    @Test
    fun aSubmitGivesItsRecipientAndText() {
        val submit = tpdu("01 0f 03 81 88f8 00 00 04 d4f29c0e", fromPhone = true)
        assertEquals("1 (SMS-SUBMIT)", submit.at("tpMessageType"))
        assertEquals("15", submit.at("tpMessageReference"))
        assertEquals("888", submit.at("tpDestinationAddress/digits"))
        assertEquals("0x00 (default)", submit.at("tpProtocolIdentifier"))
        assertEquals("0x00 (GSM 7-bit)", submit.at("tpDataCodingScheme"))
        assertEquals("not present", submit.at("tpValidityPeriodFormat"))
        assertEquals("4 septets", submit.at("tpUserDataLength"))
        assertEquals("Test", submit.at("text"))
        // Relative validity (VPF 10): 167 is 12 h + 24 half hours; the extension table's escapes.
        val valid = tpdu("11 01 03 81 88f8 00 00 a7 06 1bdea6bcf101", fromPhone = true)
        assertEquals("24 h", valid.at("tpValidityPeriod"))
        assertEquals("[€]", valid.at("text"))
    }

    @Test
    fun aDeliverGivesItsSenderTimeAndText() {
        // From a name (packed GSM 7-bit), "Hi".
        val named = tpdu("04 0d d0 d432bbbc7eb701 00 00 62111211213340 02 c834", fromPhone = false)
        assertEquals("0 (SMS-DELIVER)", named.at("tpMessageType"))
        assertEquals("no", named.at("tpMoreMessagesToSend"))
        assertEquals("Telekom", named.at("tpOriginatingAddress/name"))
        assertEquals("2026-11-21 11:12:33 UTC+1", named.at("tpServiceCentreTimeStamp"))
        assertEquals("Hi", named.at("text"))
        // From an international number, in UCS-2 and as a flash message (class 0).
        val wide = tpdu("04 0b 91 9421436587f9 00 18 62111211213340 04 041f0440", fromPhone = false)
        assertEquals("1 (international)", wide.at("tpOriginatingAddress/typeOfNumber"))
        assertEquals("49123456789", wide.at("tpOriginatingAddress/digits"))
        assertEquals("0x18 (UCS-2, class 0: flash)", wide.at("tpDataCodingScheme"))
        assertEquals("\u041f\u0440", wide.at("text"))
        // Silent SMS: type 0, 8-bit data.
        val silent = tpdu("04 03 81 88f8 40 04 62111211213340 02 0102", fromPhone = false)
        assertEquals("0x40 (short message type 0)", silent.at("tpProtocolIdentifier"))
        assertEquals("0102", silent.at("data"))
    }

    @Test
    fun aConcatenatedPartStartsItsTextAfterTheHeader() {
        // Part 2 of 3, reference 42: the 6-octet header and one fill bit take 7 septets of the 12.
        val part = tpdu("44 03 81 88f8 00 00 62111211213340 0c 0500032a0201906536fb0d", fromPhone = false)
        assertEquals("part 1 of 2, reference 42", part.find("userDataHeader")?.at("concatenated"))
        assertEquals("12 septets", part.at("tpUserDataLength"))
        assertEquals("Hello", part.at("text"))
        // 8-bit data to WAP Push (an MMS notification): the port is named, the data stays bytes.
        val push = tpdu("44 03 81 88f8 00 04 62111211213340 08 0605040b8423f0 01", fromPhone = false)
        assertEquals("destination 2948 (WAP Push), origin 9200", push.find("userDataHeader")?.at("applicationPorts"))
        assertEquals("01", push.at("data"))
    }

    @Test
    fun reportsNameTheirOutcome() {
        val status = tpdu("06 0f 03 81 88f8 62111211213340 62111211213540 00", fromPhone = false)
        assertEquals("2 (SMS-STATUS-REPORT)", status.at("tpMessageType"))
        assertEquals("2026-11-21 11:12:53 UTC+1", status.at("tpDischargeTime"))
        assertEquals("0x00 (completed: received by the recipient)", status.at("tpStatus"))
        assertEquals("0x46 (permanent error: validity period expired)", tpdu("06 0f 03 81 88f8 62111211213340 62111211213540 46", fromPhone = false).at("tpStatus"))
        // A submit refused in RP-ERROR carries a failure cause before its parameter indicator and time stamp.
        val refused = tpdu("01 c3 00 62111211213340", fromPhone = false, error = true)
        assertEquals("1 (SMS-SUBMIT-REPORT)", refused.at("tpMessageType"))
        assertEquals("0xc3 (invalid SME address)", refused.at("tpFailureCause"))
        assertEquals("2026-11-21 11:12:33 UTC+1", refused.at("tpServiceCentreTimeStamp"))
        assertEquals("0 (SMS-DELIVER-REPORT)", tpdu("00 00", fromPhone = true).at("tpMessageType"))
        // Cut short: what was read stays, nothing throws.
        val cut = tpdu("01 0f 03 81", fromPhone = true)
        assertEquals("15", cut.at("tpMessageReference"))
        assertNull(cut.at("text"))
    }

    @Test
    fun cpDataDecodesItsTpdu() {
        val data = NasGsm.decode(bytes("39 01 18  00 19 00 06 91 2143658709  0d 010f038188f8000004d4f29c0e"), uplink = true)!!
        assertEquals("Test", data.find("tpdu")?.at("text"))
        assertEquals(listOf(MessageFact(FactKind.SMS_TO, "888")), MessageFacts().of(cp(true, "39 01 18  00 19 00 06 91 2143658709  0d 010f038188f8000004d4f29c0e")) { NasGsm.decode(it.pdu, it.uplink) })
    }

    private fun cp(uplink: Boolean, hex: String) = com.efira.app.modem.qc.L3Message(1, 0, 1, L3Layer.SMS, uplink, null, "CP-Data", null, null, null, bytes(hex))

    // ── SMS over IMS ──────────────────────────────────────────────────────

    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }

    /** A Qualcomm IMS SIP log (0x156E) around [message], with the modem's trailing NUL. */
    private fun imsLog(message: ByteArray, uplink: Boolean): ByteArray {
        val callId = "1@example.invalid".toByteArray()
        val size = message.size + 1
        val head = byteArrayOf(1, if (uplink) 1 else 0, 0, callId.size.toByte(), (size - 1).toByte(), ((size - 1) shr 8).toByte(), size.toByte(), (size shr 8).toByte(), 11, 0, 0, 0, 0xFF.toByte(), 0, 0, 0)
        return head + callId + message + byteArrayOf(0)
    }

    private fun sipMessage(body: ByteArray) =
        ("MESSAGE sip:anonymous@example.invalid SIP/2.0\r\nCall-ID: 1@example.invalid\r\nCSeq: 1 MESSAGE\r\nContent-Type: application/vnd.3gpp.sms\r\n" +
            "Content-Length: ${body.size}\r\n\r\n").toByteArray() + body

    @Test
    fun anImsSmsKeepsItsBinaryBody() {
        // RP-DATA to the phone: SMS-DELIVER from +491234567890, "Hallo!", octets above 0x7F throughout.
        val body = bytes("010707919471016700f00019040c9194214365870900006221318095314006c8309bfd0e01")
        val message = L3.parse(1, 0, 1, L3.IMS_SIP, imsLog(sipMessage(body), uplink = false))!!
        assertArrayEquals(sipMessage(body), message.pdu)
        val tree = decoder.decode(message)!!
        val rp = tree.children.first { it.name == "rpMessage" }
        assertEquals("1 (RP-DATA, network to MS)", rp.at("rpMessageType"))
        assertEquals("491234567890", rp.find("tpOriginatingAddress")?.at("digits"))
        assertEquals("2026-12-13 08:59:13 UTC+1", rp.find("tpdu")?.at("tpServiceCentreTimeStamp"))
        assertEquals("Hallo!", rp.find("tpdu")?.at("text"))
        assertEquals(
            listOf(MessageFact(FactKind.SMS_IMS), MessageFact(FactKind.SMS_FROM, "+491234567890")),
            MessageFacts().of(message) { decoder.decode(it) },
        )
        // RP-ACK from the phone: its report ends in zeros, which stay (Content-Length 6); the log's NUL goes.
        val ack = bytes("02 07 41 02 00 00")
        val acked = L3.parse(2, 0, 1, L3.IMS_SIP, imsLog(sipMessage(ack), uplink = true))!!
        assertArrayEquals(sipMessage(ack), acked.pdu)
        assertEquals("0 (SMS-DELIVER-REPORT)", decoder.decode(acked)!!.children.first { it.name == "rpMessage" }.find("tpdu")?.at("tpMessageType"))
    }

    @Test
    fun exactCutsPaddingButNotTheBody() {
        val text = "SIP/2.0 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray()
        assertArrayEquals(text, SipText.exact(text + byteArrayOf(0, 0)))
        val sms = sipMessage(bytes("03 07"))
        assertArrayEquals(sms, SipText.exact(sms + byteArrayOf(0)))
        assertEquals(sms.size - 2, SipText.bodyAt(sms))
    }
}
