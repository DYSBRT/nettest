package com.efira.app.modem

import com.efira.app.modem.asn1.MessageDecoder
import com.efira.app.modem.qc.DiagEvents
import com.efira.app.modem.qc.L3
import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import com.efira.app.modem.qc.ModemLog
import com.efira.app.modem.qc.NrRachTrigger
import com.efira.app.modem.qc.NrRachTry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Events derived from decoded signalling (EN-DC legs, CA, LTE↔NR mobility, NR measurements, paging, IMS, calls, 2G/3G
 * mobility and RRC, NR access) and from Qualcomm event reports. RRC messages are UPER-encoded from 36.331,
 * 38.331 and 25.331 with invented values.
 */
class EventCatalogueTest {
    private val decoder = MessageDecoder { File("src/main/assets", it).inputStream() }
    private val tracker = EventTracker { decoder.decode(it) }
    private var number = 0L

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    private fun lte(channel: String, hex: String, at: Long = 5_000, earfcn: Int = 1500, pci: Int = 51) =
        L3.lteRrcMessage(++number, at, 1, channel, bytes(hex), pci, earfcn)

    private fun nr(channel: String, hex: String, arfcn: Int = 643296, pci: Int = 300) = L3.nrRrcMessage(++number, 5_000, 1, channel, bytes(hex), pci, arfcn)

    private fun emm(up: Boolean, vararg b: Int) = L3.lteNasMessage(++number, 5_000, 1, bytes(*b), up, esm = false)!!
    private fun mm5g(up: Boolean, vararg b: Int) = L3.nrNasMessage(++number, 5_000, 1, bytes(*b), up, sm = false)!!
    private fun cs(up: Boolean, vararg b: Int, at: Long = 5_000) = L3.csNasMessage(++number, at, 1, bytes(*b), up)!!

    private fun sip(text: String, up: Boolean, at: Long = 5_000): L3Message {
        val parsed = SipText(text)
        return L3Message(++number, at, 1, L3Layer.SIP, up, null, parsed.name, if (parsed.method == null) parsed.cseqMethod else null, null, null, text.toByteArray())
    }

    private fun events(vararg logs: ModemLog) = logs.flatMap(tracker::on)
    private fun titles(vararg logs: ModemLog) = events(*logs).map { it.title }

    private companion object {
        const val RECONFIGURED = "1200"
        const val SCG_ADD = "2000a4a082183058205011213001f44934dc004d2673c00000c40f0134a8"
        const val SCG_CHANGE = "2000a4a082183058205011213001f54934dc004d2673c00000c40f0134a8"
        const val SCG_RELEASE = "2000a4a0821800"
        const val SCELLS = "2000a50801217d40"
        const val SCG_FAILURE = "a04080"
        const val RELEASE_TO_NR = "28230208269b8100"
        const val RELEASE_TO_LTE = "282200a280"
        const val RELEASE_TO_UMTS = "282254ae00"
        const val REQUEST_TMSI = "412010203044"
        const val PAGING_MINE = "408550a0b0c0d0120102030480"
        const val PAGING_OTHER = "400550a0b0c0d0"
        const val NR_MEAS = "002050000204481404a300000000"
        const val NR_HANDOVER = "020c00a02042600258927438009a4ce7800001881e026950"
        const val NR_COMPLETE = "0a00"
        const val NR_REPORT = "00400005f451e029629180"
        const val NR_TO_LTE = "400038882082681452891a000014000000"
        const val NR_RELEASE_TO_LTE = "108100a280"

        fun invite(id: String) = "INVITE tel:+4915112345678 SIP/2.0\r\nCall-ID: $id\r\nCSeq: 1 INVITE\r\n\r\n"
        fun answer(id: String, status: String, method: String = "INVITE") = "SIP/2.0 $status\r\nCall-ID: $id\r\nCSeq: 1 $method\r\n\r\n"
    }

    @Test
    fun theNrLegBesideLteAddedChangedFailedAndReleased() {
        val added = events(lte("DL-DCCH", SCG_ADD)).single()
        assertEquals("NR_SCG_Addition_Attempt", added.title)
        assertEquals("ARFCN:632544, PCI: 500", added.detail)
        assertEquals(listOf("NR_SCG_Addition_Success"), titles(lte("UL-DCCH", RECONFIGURED)))
        // With an SCG up, another SpCell is a change.
        val changed = events(lte("DL-DCCH", SCG_CHANGE)).single()
        assertEquals("NR_SCG_Modify_Attempt", changed.title)
        assertEquals("ARFCN:632544, PCI: 501", changed.detail)
        val failed = events(lte("UL-DCCH", SCG_FAILURE))
        assertEquals(listOf("NR_SCG_Modify_Failure", "NR_Radio_Link_Failure"), failed.map { it.title })
        assertEquals("randomAccessProblem", failed.last().detail)
        // The failure released the SCG: setting it up again is an addition.
        assertEquals(listOf("NR_SCG_Addition_Attempt", "NR_SCG_Addition_Success"), titles(lte("DL-DCCH", SCG_ADD), lte("UL-DCCH", RECONFIGURED)))
        assertEquals(listOf("NR_SCG_Removal_Attempt", "NR_SCG_Removal_Success"), titles(lte("DL-DCCH", SCG_RELEASE), lte("UL-DCCH", RECONFIGURED)))
        assertEquals(listOf("NR_SCG_Addition_Attempt"), titles(lte("DL-DCCH", SCG_ADD)))
    }

    @Test
    fun carriersAggregatedByTheSignalling() {
        val init = events(lte("DL-DCCH", SCELLS)).single()
        assertEquals("LTE_CA_Init", init.title)
        assertEquals("EARFCN:3050, PCI: 9", init.detail)
        assertEquals(listOf("LTE_CA_Success"), titles(lte("UL-DCCH", RECONFIGURED)))
        assertTrue(titles(lte("UL-DCCH", RECONFIGURED)).isEmpty())
    }

    @Test
    fun redirectionsFromLte() {
        val toNr = events(lte("DL-DCCH", RELEASE_TO_NR))
        assertEquals(listOf("ERRC_Connection_Complete", "IRAT_LTE_to_NR_Redirect_Request"), toNr.map { it.title })
        assertEquals("ARFCN:632544", toNr.last().detail)
        assertEquals(listOf("NR_Registration_Success", "IRAT_LTE_to_NR_Redirect_Success"), titles(mm5g(false, 0x7E, 0x00, 0x42)))
        val toLte = events(lte("DL-DCCH", RELEASE_TO_LTE))
        assertEquals(listOf("ERRC_Connection_Complete", "LTE_Cell_Redirection"), toLte.map { it.title })
        assertEquals("EARFCN:1300", toLte.last().detail)
        // The modem's event report already named the redirection when the cell was taken: no duplicate.
        tracker.on(DiagEvents.parse(++number, 5_000, 1, bytes(0x4B, 0x06, 0x01, 0x14, 0x05, 0x4D, 0x00))!!)
        assertEquals(listOf("ERRC_Connection_Complete"), titles(lte("DL-DCCH", RELEASE_TO_LTE)))
    }

    @Test
    fun aPagingForThisSim() {
        assertEquals(listOf("ERRC_Connection_Attempt"), titles(lte("UL-CCCH", REQUEST_TMSI)))
        assertTrue(titles(lte("PCCH", PAGING_OTHER)).isEmpty())
        val paged = events(lte("PCCH", PAGING_MINE)).single()
        assertEquals("Paging", paged.title)
        assertEquals("CS", paged.detail)
    }

    @Test
    fun nrHandoversMeasurementsAndTheWayToLte() {
        assertTrue(titles(nr("DL-DCCH", NR_MEAS)).isEmpty())
        val reported = events(nr("UL-DCCH", NR_REPORT)).single()
        assertEquals("NRRC_Meas_Event_A3", reported.title)
        assertEquals("SpCell −97 dBm, PCI 300 −87 dBm", reported.detail)
        val ordered = events(nr("DL-DCCH", NR_HANDOVER)).single()
        assertEquals("NR_Handover_Request", ordered.title)
        assertEquals("ARFCN:643296, PCI: 300", ordered.detail)
        assertEquals(listOf("NR_Handover_Success"), titles(nr("UL-DCCH", NR_COMPLETE)))
        val toLte = events(nr("DL-DCCH", NR_TO_LTE)).single()
        assertEquals("IRAT_NR_to_LTE_HO_Request", toLte.title)
        assertEquals("EARFCN:1300, PCI: 77", toLte.detail)
        assertEquals(listOf("IRAT_NR_to_LTE_HO_Success"), titles(lte("UL-DCCH", RECONFIGURED, earfcn = 1300, pci = 77)))
        val released = events(nr("DL-DCCH", NR_RELEASE_TO_LTE))
        assertEquals(listOf("NRRC_Connection_Complete", "IRAT_NR_to_LTE_Redirect_Request"), released.map { it.title })
        assertEquals("EARFCN:1300", released.last().detail)
        assertEquals(listOf("TAU_Complete", "IRAT_NR_to_LTE_Redirect_Success"), titles(emm(false, 0x07, 0x49)))
        assertEquals(listOf("NR_Deregistration"), titles(mm5g(true, 0x7E, 0x00, 0x45, 0x01)))
    }

    @Test
    fun imsRegistrationWithItsChallenge() {
        val register = "REGISTER sip:ims.mnc002.mcc262.3gppnetwork.org SIP/2.0\r\nCall-ID: reg1\r\nCSeq: %d REGISTER\r\nExpires: %d\r\n\r\n"
        assertEquals(
            listOf("SIP_Registration_Attempt", "SIP_Registration_OK"),
            titles(
                sip(register.format(1, 600000), up = true), sip(answer("reg1", "401 Unauthorized", "REGISTER"), up = false),
                sip(register.format(2, 600000), up = true), sip(answer("reg1", "200 OK", "REGISTER"), up = false),
            ),
        )
        assertEquals(
            listOf("SIP_Deregistration_Attempt", "SIP_Deregistration"),
            titles(sip(register.format(3, 0), up = true), sip(answer("reg1", "200 OK", "REGISTER"), up = false)),
        )
        val failed = events(sip(register.format(4, 600000), up = true), sip(answer("reg1", "403 Forbidden", "REGISTER"), up = false))
        assertEquals(listOf("SIP_Registration_Attempt", "SIP_Registration_Failure"), failed.map { it.title })
        assertEquals("403 Forbidden", failed.last().detail)
    }

    @Test
    fun volteCallsCompletedDroppedAndFailed() {
        val made = events(
            sip(invite("c1"), up = true), sip(answer("c1", "100 Trying"), up = false), sip(answer("c1", "183 Session Progress"), up = false),
            sip(answer("c1", "180 Ringing"), up = false), sip(answer("c1", "200 OK"), up = false),
            sip("BYE sip:x SIP/2.0\r\nCall-ID: c1\r\nCSeq: 2 BYE\r\nReason: Q.850;cause=16;text=\"Normal call clearing\"\r\n\r\n", up = true),
        )
        assertEquals(
            listOf("Outgoing_Call_Attempt", "Outgoing_Call_Setup", "Outgoing_Call_Alerting", "Outgoing_Call_Connected", "Outgoing_Call_Complete"),
            made.map { it.title },
        )
        assertEquals("VoLTE", made.first().detail)
        assertEquals("VoLTE, by the phone, Normal call clearing", made.last().detail)
        val dropped = events(
            sip(invite("c2"), up = false), sip(answer("c2", "180 Ringing"), up = true), sip(answer("c2", "200 OK"), up = true),
            sip("BYE sip:x SIP/2.0\r\nCall-ID: c2\r\nCSeq: 2 BYE\r\nReason: RELEASE_CAUSE;cause=3;text=\"RTP-RTCP Timeout\"\r\n\r\n", up = false),
        )
        assertEquals(listOf("Incoming_Call_Attempt", "Incoming_Call_Alerting", "Incoming_Call_Connected", "Incoming_Call_Drop"), dropped.map { it.title })
        assertEquals("VoLTE, by the network, RTP-RTCP Timeout", dropped.last().detail)
        val busy = events(sip(invite("c3"), up = true), sip(answer("c3", "486 Busy Here"), up = false))
        assertEquals(listOf("Outgoing_Call_Attempt", "Outgoing_Call_Failure"), busy.map { it.title })
        assertEquals("VoLTE, 486 Busy Here", busy.last().detail)
        // The 487 answering a cancelled call is not a second failure.
        assertEquals(
            listOf("Outgoing_Call_Attempt", "Outgoing_Call_Failure"),
            titles(sip(invite("c4"), up = true), sip("CANCEL sip:x SIP/2.0\r\nCall-ID: c4\r\nCSeq: 1 CANCEL\r\n\r\n", up = true), sip(answer("c4", "487 Request Terminated"), up = false)),
        )
    }

    @Test
    fun anInviteNothingAnswersAndAVonrCall() {
        assertEquals(listOf("Outgoing_Call_Attempt"), titles(sip(invite("t1"), up = true, at = 10_000)))
        // Any log after SIP Timer B ends the call, stamped at the timer's expiry.
        val expired = events(emm(false, 0x07, 0x61).let { L3Message(it.number, 43_000, 1, it.layer, it.uplink, null, it.name, null, null, null, it.pdu) })
        assertEquals("Outgoing_Call_Failure", expired.single().title)
        assertEquals("VoLTE, SIP Timer B expired", expired.single().detail)
        assertEquals(42_000, expired.single().at)
        // A call after NR's dedicated signalling is VoNR.
        tracker.on(nr("UL-DCCH", NR_COMPLETE))
        assertEquals("VoNR", events(sip(invite("t2"), up = false)).single().detail)
    }

    /** An IMS call over Wi-Fi: named by the access the phone's own SIP gives, else by Android's registration. */
    @Test
    fun aWiFiCallHandedOverToLteAndAnIncomingOne() {
        fun with(text: String, access: String) = text.removeSuffix("\r\n") + "P-Access-Network-Info: $access\r\n\r\n"
        val made = events(
            sip(with(invite("w1"), "IEEE-802.11;i-wlan-node-id=ffffffffffff"), up = true), sip(answer("w1", "180 Ringing"), up = false),
            sip(answer("w1", "200 OK"), up = false),
            // The handover to LTE: a re-INVITE naming the new access.
            sip(with(invite("w1"), "3GPP-E-UTRAN-FDD;utran-cell-id-3gpp=25001123456789ab"), up = true),
            sip("BYE sip:x SIP/2.0\r\nCall-ID: w1\r\nCSeq: 3 BYE\r\n\r\n", up = true),
        )
        assertEquals(listOf("Outgoing_Call_Attempt", "Outgoing_Call_Alerting", "Outgoing_Call_Connected", "Outgoing_Call_Complete"), made.map { it.title })
        assertEquals(listOf("VoWiFi", "VoWiFi", "VoWiFi", "VoLTE, by the phone"), made.map { it.detail })
        // Incoming while Android has IMS voice over Wi-Fi: the INVITE's own header is the caller's side, not the phone's.
        tracker.on(com.efira.app.modem.qc.ImsVoiceLog(++number, 5_000, 1, ImsVoice.WIFI))
        val incoming = events(
            sip(with(invite("w2"), "3GPP-E-UTRAN-FDD;utran-cell-id-3gpp=25001123456789ab"), up = false),
            sip(with(answer("w2", "180 Ringing"), "IEEE-802.11"), up = true),
        )
        assertEquals(listOf("VoWiFi", "VoWiFi"), incoming.map { it.detail })
    }

    @Test
    fun aCsFallbackCallAndA2g3gCall() {
        val made = events(
            emm(true, 0x07, 0x4C, 0x00), lte("DL-DCCH", RELEASE_TO_UMTS), cs(true, 0x05, 0x24, 0x01),
            cs(true, 0x03, 0x05), cs(false, 0x83, 0x01), cs(false, 0x83, 0x07), cs(true, 0x03, 0x25, 0x02, 0xE0, 0x90),
        )
        assertEquals(
            listOf(
                "Extended_Service_Request", "Outgoing_Call_Attempt", "ERRC_Connection_Complete",
                "Outgoing_Call_Setup", "Outgoing_Call_Alerting", "Outgoing_Call_Connected", "Outgoing_Call_Complete",
            ),
            made.map { it.title },
        )
        assertEquals("CSFB", made[1].detail)
        assertEquals("CSFB, by the phone, cause 16", made.last().detail)
        // Incoming on 2G/3G, cleared by a fault.
        val answered = events(cs(false, 0x03, 0x05), cs(true, 0x83, 0x01), cs(true, 0x83, 0x07), cs(false, 0x03, 0x25, 0x02, 0xE0, 0xA9))
        assertEquals(listOf("Incoming_Call_Attempt", "Incoming_Call_Setup", "Incoming_Call_Alerting", "Incoming_Call_Connected", "Incoming_Call_Drop"), answered.map { it.title })
        assertEquals("CS, by the network, cause 41", answered.last().detail)
        // A fallback that never leaves LTE fails with T3417ext.
        assertEquals(listOf("Extended_Service_Request", "Incoming_Call_Attempt"), titles(emm(true, 0x07, 0x4C, 0x01)))
        val stuck = events(cs(true, 0x05, 0x08, at = 16_000))
        assertEquals(listOf("Incoming_Call_Failure", "LAU_Attempt"), stuck.map { it.title })
        assertEquals("CSFB, T3417ext expired", stuck.first().detail)
    }

    @Test
    fun mobilityAndRrcOf2gAnd3g() {
        assertEquals(listOf("LAU_Attempt", "LAU_Complete"), titles(cs(true, 0x05, 0x08), cs(false, 0x05, 0x02)))
        val gsm = { name: String -> L3Message(++number, 5_000, 1, L3Layer.GSM_RR, false, "DCCH", name, null, null, null, ByteArray(0)) }
        assertEquals(listOf("GSM_Handover_Attempt", "GSM_Handover"), titles(gsm("Handover Command"), gsm("Handover Complete")))
        val umts = { channel: String, hex: String -> L3.umtsRrcMessage(++number, 5_000, 1, channel, bytes(hex), 300, 10588) }
        val normal = events(umts("DL-DCCH", "3c9200")).single()
        assertEquals("RRC_Connection_Normal_Release", normal.title)
        assertEquals("normalEvent", normal.detail)
        assertEquals("RRC_Connection_Abnormal_Release", events(umts("DL-DCCH", "3c16")).single().title)
    }

    @Test
    fun theReleaseCausesOf3g() {
        val umts = { channel: String, hex: String -> L3.umtsRrcMessage(1, 0, 1, channel, bytes(hex), null, null).detail }
        assertEquals("normalEvent", umts("DL-DCCH", "3c9200"))
        assertEquals("congestion", umts("DL-DCCH", "3c16"))
        assertEquals("userInactivity", umts("DL-DCCH", "3e12c0"))
        assertEquals("pre-emptiveRelease", umts("DL-CCCH", "2048d159e090"))
        assertEquals("unspecified", umts("DL-DCCH", "ef56df77abc320"))
    }

    @Test
    fun theNrAccessLaterMessagesAndBeamFailure() {
        val trigger = NrRachTrigger(++number, 5_000, 1, reason = 6, contentionFree = false, cRnti = 0x1234)
        assertEquals(listOf("NR_Beam_Failure", "NR_RACH_Attempt"), titles(trigger))
        val won = NrRachTry(++number, 5_000, 1, 1, 3, 0, false, answered = true, resolved = true, null, 8, null, null, null, null, 0x4321, 12)
        assertEquals(listOf("NR_RACH_Msg1", "NR_RACH_Msg2", "NR_RACH_Msg3", "NR_RACH_Msg4", "NR_RACH_Success"), titles(won))
        val free = NrRachTry(++number, 5_000, 1, 1, 3, 0, true, answered = true, resolved = false, null, 8, null, null, null, null, null, 12)
        assertEquals(listOf("NR_RACH_Msg1", "NR_RACH_Msg2", "NR_RACH_Success"), titles(free))
    }

    @Test
    fun theModemsEventReports() {
        fun report(vararg b: Int) = DiagEvents.parse(++number, 5_000, 1, bytes(*b))!!
        assertFalse(tracker.reported(0))
        val reselected = events(report(0x4B, 0x06, 0x01, 0x14, 0x05, 0x4D, 0x00)).single()
        assertEquals("LTE_Cell_Reselection", reselected.title)
        assertEquals("EARFCN:1300, PCI: 77", reselected.detail)
        assertTrue(tracker.reported(0))
        assertEquals("LTE_Cell_Redirection", events(report(0x08, 0x0A, 0x03, 0x14, 0x05, 0x00, 0x00, 0x4D, 0x00)).single().title)
        // Handovers are named from the signalling, not from event reports.
        assertTrue(titles(report(0x4B, 0x06, 0x02, 0x14, 0x05, 0x4D, 0x00)).isEmpty())
        assertEquals("EARFCN:1300, PCI: 77, Forbidden TA", events(report(0x4C, 0x06, 0x14, 0x05, 0x4D, 0x00, 0x05)).single().detail)
        assertEquals("EARFCN:1300, PCI: 77", events(report(0x99, 0x08, 0x14, 0x05, 0x4D, 0x00)).single().detail)
        assertEquals("LTE → NR", events(report(0x51, 0x04, 0x24)).single().detail)
        assertEquals("T3480", events(report(0x66, 0x06, 0x75)).single().detail)
        // An X52 reports SIM 2's selection twice in one millisecond: one event.
        val twice = bytes("080a0014050000ad01")
        assertEquals(listOf("LTE_Cell_Selection"), titles(DiagEvents.parse(++number, 7_000, 2, twice)!!, DiagEvents.parse(++number, 7_000, 2, twice)!!))
    }

    @Test
    fun theModemsCauseOfALostLteLink() {
        // RRC Connection Reestablishment Request (36.331, invented C-RNTI, PCI, MAC-I): otherFailure or
        // handoverFailure.
        fun request(at: Long, hex: String = "0246833abcd8") = events(lte("UL-CCCH", hex, at)).single().also { assertEquals("LTE_Radio_Link_Failure", it.title) }.detail
        // RADIO_LINK_FAILURE_STAT: one failure since connected and since active, then the cause. The _V2 adds EARFCN
        // 1300, PCI 77 and a global identity.
        fun stat(at: Long, cause: Int) = events(DiagEvents.parse(++number, at, 1, bytes(0xCB, 0x07, 1, 0, 1, 0, cause, 0))!!).also { assertTrue(it.isEmpty()) }
        fun statV2(at: Long, cause: Int) =
            events(DiagEvents.parse(++number, at, 1, bytes(0x93, 0x0D, 1, 0, 1, 0, cause, 0, 0x14, 0x05, 0, 0, 0x4D, 0, 1, 2, 3, 4, 5, 6, 7, 8))!!).also { assertTrue(it.isEmpty()) }
        stat(5_000, 3)
        assertEquals("RACH problem, EARFCN:1500, PCI: 51", request(5_400))
        // Used once: the next failure without an event gets the request's own cause.
        assertEquals("other failure, EARFCN:1500, PCI: 51", request(6_000))
        statV2(7_000, 4)
        assertEquals("max RLC retransmissions, EARFCN:1500, PCI: 51", request(7_300))
        // A specific cause in the request wins, and the modem's cause is consumed.
        stat(8_000, 2)
        assertEquals("handover failure, EARFCN:1500, PCI: 51", request(8_100, "0246833abcd4"))
        assertEquals("other failure, EARFCN:1500, PCI: 51", request(8_200))
        // An event just after a request belongs to it, not to the next one.
        stat(8_500, 3)
        assertEquals("other failure, EARFCN:1500, PCI: 51", request(12_000))
        // Too old; the list's end marker; a number past the list.
        stat(20_000, 3)
        assertEquals("other failure, EARFCN:1500, PCI: 51", request(60_000))
        stat(70_000, 8)
        assertEquals("other failure, EARFCN:1500, PCI: 51", request(70_100))
        stat(80_000, 40)
        assertEquals("cause 40, EARFCN:1500, PCI: 51", request(80_100))
    }

    @Test
    fun whatTheReadingsLeaveToTheSignallingAndTheReports() {
        fun cell(pci: Int, arfcn: Int, rat: Rat = Rat.LTE, role: CellRole = CellRole.PRIMARY, beam: Int? = null) = RadioCell(rat = rat, role = role, pci = pci, arfcn = arfcn, beam = beam)
        fun sim(mode: NetworkMode, vararg cells: RadioCell) = SimRadio(1, 0, "", mode, cells.toList())
        val on72 = sim(NetworkMode.LTE, cell(72, 1600))
        val on80 = sim(NetworkMode.LTE, cell(80, 1600))
        assertTrue(ModemEvents.between(on72, on80, 1, connected = false, reported = true).isEmpty())
        assertTrue(ModemEvents.between(on72, sim(NetworkMode.WCDMA, cell(300, 10588, Rat.WCDMA)), 1, reported = true).isEmpty())
        val nsa = sim(NetworkMode.NR_NSA, cell(72, 1600), cell(500, 632544, Rat.NR, CellRole.SECONDARY, beam = 3))
        assertEquals(listOf("NR_SCG_Addition_Success"), ModemEvents.between(on72, nsa, 1).map { it.title })
        assertTrue(ModemEvents.between(on72, nsa, 1, signalled = true).isEmpty())
        val aggregated = sim(NetworkMode.LTE_CA, cell(72, 1600), cell(9, 3050, role = CellRole.SECONDARY))
        assertEquals(listOf("LTE_CA_Activation"), ModemEvents.between(on72, aggregated, 1, signalled = true).map { it.title })
        val beam = ModemEvents.between(nsa, sim(NetworkMode.NR_NSA, cell(72, 1600), cell(500, 632544, Rat.NR, CellRole.SECONDARY, beam = 5)), 1).single()
        assertEquals("NR_Beam_Changed", beam.title)
        assertEquals("SSB 3 → 5, ARFCN:632544, PCI: 500", beam.detail)
    }

    @Test
    fun theScriptsEventsKeepTheirNames() {
        val named = ModemJournal.SCRIPT_EVENT.matchEntire("Http_Get_FirstData: 120 ms")!!
        assertEquals("Http_Get_FirstData", named.groupValues[1])
        assertEquals("120 ms", named.groupValues[2])
        assertEquals("Ping_Start", ModemJournal.SCRIPT_EVENT.matchEntire("Ping_Start")!!.groupValues[1])
        assertEquals(null, ModemJournal.SCRIPT_EVENT.matchEntire("Script «x» started"))
    }
}
