package com.efira.app.modem.asn1

import com.efira.app.modem.Pco
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * NasNr on the messages of a registration on Vodafone.de SA (SM8850), with made-up identities (IMEISV,
 * TMSIs, TAC, the UE's addresses, the CHAP values).
 */
class NasNrTest {
    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun nr(hex: String): AsnNode = NasNr.decode(bytes(hex))!!

    private fun AsnNode.child(name: String): AsnNode = children.first { it.name == name }

    /** The fields from [name] on, as indented text. */
    private fun AsnNode.text(name: String): String = child(name).text().trimIndent()

    @Test
    fun authenticationChallengeAndAnswerRead() {
        val request = nr("7e 00 56 00 02 0000 21 515ff1ae9b0076f65d78fd710d651332 20 10 5559f98eb884800037062e895eaf4471")
        assertEquals("0", request.child("ngKsi").value)
        assertEquals("0000", request.child("abba").value)
        assertEquals("515ff1ae9b0076f65d78fd710d651332", request.child("authenticationParameterRand").value)
        assertEquals("5559f98eb884", request.child("authenticationParameterAutn").child("sqnXorAk").value)
        assertEquals("8000", request.child("authenticationParameterAutn").child("amf").value)
        assertEquals("37062e895eaf4471", request.child("authenticationParameterAutn").child("mac").value)
        assertNull(request.children.firstOrNull { it.name == "informationElements" })
        val response = nr("7e 00 57 2d 10 5658ae39ec6b01cc358a1e6dae94b982")
        assertEquals("5658ae39ec6b01cc358a1e6dae94b982", response.child("authenticationResponseParameter").value)
        // Authentication failure: the cause, then AUTS.
        val failure = nr("7e 00 59 15 30 0e 0102030405060708090a0b0c0d0e")
        assertEquals("21 (synch failure)", failure.child("mmCause").value)
        assertEquals("0708090a0b0c0d0e", failure.child("authenticationFailureParameter").child("macS").value)
    }

    @Test
    fun securityModeCompleteCarriesTheRequestPlain() {
        val complete = nr(
            "7e 00 5e  77 0009 35214365870921 43f5  71 003e" +
                " 7e 00 41 19 000b f2 62f220 c3 8002 12345678  10 09 074000008000000001  2e 02 f070  2f 02 0101  52 62f220 000102" +
                " 17 07 f070c0401980b0  18 01 00  74 0000  90  53 01 01",
        )
        assertEquals("3123456789012345", complete.child("imeisv").child("digits").value)
        val inner = complete.child("nasMessageContainer")
        assertEquals("1 (initial registration), follow-on request pending", inner.child("registrationType").value)
        assertEquals("12345678", inner.child("mobileIdentity").child("tmsi").value)
        assertEquals("262-02 TAC 258", inner.child("lastVisitedRegisteredTai").value)
        assertEquals("voice centric", inner.child("ueUsageSetting").value)
        assertEquals("0", inner.child("networkSlicingIndication").value)
    }

    @Test
    fun aRequestsContainerIsCiphered() {
        val service = nr("7e 00 4c 10 0007 f4 8002 12345678  71 0015 b0d76aace6c4252a8463076b4bf6e98a7779da4587")
        assertEquals("ciphered : b0d76aace6c4252a8463076b4bf6e98a7779da4587", service.child("nasMessageContainer").children.single().let { "${it.name} : ${it.value}" })
        val accept = nr("7e 00 4e  50 02 0600  26 02 0000")
        assertEquals("1, 2", accept.child("pduSessionStatus").value)
        assertEquals("none failed", accept.child("pduSessionReactivationResult").value)
    }

    @Test
    fun registrationAcceptNamesItsOwnElements() {
        val accept = nr("7e 00 42 01 01  54 07 00 62f220 000102  50 02 0000  34 08 03 01 11f0 03 04 11f2  a3")
        assertEquals("262-02 TAC 258", accept.child("taiList").children.single().value)
        assertEquals("none", accept.child("pduSessionStatus").value)
        assertEquals(listOf("110 (police)", "112 (fire brigade)"), accept.child("emergencyNumberList").children.map { it.value })
        // IEI A- in a registration accept is the NSSAI inclusion mode, not a session's SSC mode.
        assertEquals("D", accept.child("nssaiInclusionMode").value)
    }

    @Test
    fun aSessionsRulesFlowsBearersAndOptionsRead() {
        val accept = nr(
            "2e 02 23 c2 13  0009 09 0006 31 20 01 01 ff 09  06 0c0001 0c0001  29 0d 03 0102030405060708 0a141e28  22 01 01" +
                "  75 000f 60 000c 52 01 01 09 04 06 fefecaca0f0f  79 0009 09 20 42 01 01 09 07 01 60" +
                "  7b 003a 80 000d04 8b071e7d 000d04 8b071e7e 000310 2a010860000003000000000000000053 000310 2a010860000003000000000000000153 001002 05dc" +
                "  25 10 03 776562 08 766f6461666f6e65 02 6465",
        )
        assertEquals(
            """
            authorizedQosRules
              [0]
                identifier : 9
                operation : create new QoS rule
                defaultQosRule : yes
                packetFilters
                  [0]
                    direction : uplink only
                    identifier : 0
                    matchAll : all traffic
                precedence : 255
                qfi : 9
            """.trimIndent(),
            accept.text("authorizedQosRules"),
        )
        assertEquals(
            """
            mappedEpsBearerContexts
              [0]
                epsBearerIdentity : 6
                operation : create new EPS bearer
                epsQos
                  qci : 9
                apnAmbr
                  downlink : 4000 Mbps
                  uplink : 4000 Mbps
            """.trimIndent(),
            accept.text("mappedEpsBearerContexts"),
        )
        assertEquals("6", accept.child("qosFlowDescriptions").children.single().child("epsBearerIdentity").value)
        assertEquals("9", accept.child("qosFlowDescriptions").children.single().child("fiveQi").value)
        assertEquals(
            """
            extendedProtocolConfigurationOptions
              dnsServerIpv4Address : 139.7.30.125
              dnsServerIpv4Address : 139.7.30.126
              dnsServerIpv6Address : 2a01:860:0:300::53
              dnsServerIpv6Address : 2a01:860:0:300::153
              ipv4LinkMtu : 1500
            """.trimIndent(),
            accept.text("extendedProtocolConfigurationOptions"),
        )
        assertEquals("web.vodafone.de", accept.child("dnn").value)
    }

    @Test
    fun theRequestsOptionsSayWhatIsAsked() {
        val request = nr(
            "2e 02 23 c1 ffff 93 a1 28 01 00  7b 005c 80" +
                " c223 15 01 00 0015 10 000102030405060708090a0b0c0d0e0f  c223 15 02 00 0015 10 101112131415161718191a1b1c1d1e1f" +
                " 8021 10 01 00 0010 8106 00000000 8306 00000000  000d00 000300 000a00 000500 001000 001100 002300 002400",
        )
        assertEquals(
            """
            extendedProtocolConfigurationOptions
              chap : Challenge
                value : 000102030405060708090a0b0c0d0e0f
              chap : Response
                value : 101112131415161718191a1b1c1d1e1f
              ipcp : Configure-Request
                primaryDnsAddress : 0.0.0.0
                secondaryDnsAddress : 0.0.0.0
              dnsServerIpv4AddressRequest
              dnsServerIpv6AddressRequest
              ipAddressAllocationViaNasSignalling
              networkRequestedBearerControlSupport
              ipv4LinkMtuRequest
              localAddressInTftSupport
              qosRulesWithTwoOctetLengthSupport
              qosFlowDescriptionsWithTwoOctetLengthSupport
            """.trimIndent(),
            request.text("extendedProtocolConfigurationOptions"),
        )
    }

    @Test
    fun aVoiceRuleShowsItsFilters() {
        // A made-up IMS session rule: SIP to and from the P-CSCF, and all downlink traffic.
        val rules = NasNr.qosRules("authorizedQosRules", bytes("02 001f 22  31 17 21 2a0108f004000954000000000000001c 80 30 11 50 13c4  12 01 01  0a 01"))
        assertEquals(
            """
            authorizedQosRules
              [0]
                identifier : 2
                operation : create new QoS rule
                packetFilters
                  [0]
                    direction : bidirectional
                    identifier : 1
                    ipv6RemoteAddress : 2a01:8f0:400:954::1c/128
                    protocolIdentifier : 17 (UDP)
                    remotePort : 5060
                  [1]
                    direction : downlink only
                    identifier : 2
                    matchAll : all traffic
                precedence : 10
                qfi : 1
            """.trimIndent(),
            rules.text(),
        )
        // All zeroes (as in an anonymous copy) do not decode as a rule.
        assertEquals("000000000000", NasNr.qosRules("authorizedQosRules", bytes("000000000000")).value)
    }

    @Test
    fun theNetworksQosRulesInOptionsHaveATwoOctetLength() {
        // Downlink container 0x0023 carries the rules with a two-octet length; the P-CSCF after it still decodes.
        val options = ConfigurationOptions.decode("extendedProtocolConfigurationOptions", bytes("80 0023 0009 09 0006 31 20 01 01 ff 09  000110 2a0108f004000954000000000000001c"), uplink = false)
        assertEquals(listOf("qosRules", "pcscfIpv6Address"), options.children.map { it.name })
        assertEquals("2a01:8f0:400:954::1c", options.children[1].value)
        assertEquals(listOf("2a01:8f0:400:954::1c"), Pco.pcscf(options))
        assertEquals(listOf("2a01:8f0:400:954::1c"), Pco.pcscf(bytes("80 0023 0009 09 0006 31 20 01 01 ff 09  000110 2a0108f004000954000000000000001c")))
    }

    @Test
    fun pppAnswersAndPasswordsRead() {
        val options = ConfigurationOptions.decode(
            "protocolConfigurationOptions",
            bytes("80  8021 10 03 00 0010 8106 0a000001 8306 0a000002  c023 0e 01 00 000e 04 75736572 04 70617373  000c04 0a010203"),
            uplink = null,
        )
        assertEquals(
            """
            protocolConfigurationOptions
              ipcp : Configure-Nak
                primaryDnsAddress : 10.0.0.1
                secondaryDnsAddress : 10.0.0.2
              pap : Authenticate-Request
                peerId : user
                password : pass
              pcscfIpv4Address : 10.1.2.3
            """.trimIndent(),
            options.text(),
        )
    }

    @Test
    fun aMappedBearersQosTftAndExtendedAmbrRead() {
        // A voice bearer mapped to LTE (made-up addresses and ports): QCI 1 at 53 kbps each way, one UDP filter for
        // the call, an extended APN-AMBR, RQ timer off.
        val command = nr(
            "2e 05 08 cb 56 e0 75 0033 70 0030 43 01 05 01 35353535 03 1e" +
                " 21 31 01 1a 3011 21 20010db8000000000000000000000001 80 501f90 40c35a" +
                " 05 06 04087a04087a",
        )
        assertEquals("deactivated", command.child("rqTimerValue").value)
        val bearer = command.child("mappedEpsBearerContexts").child("[0]")
        assertEquals(
            """
            epsQos
              qci : 1
              mbrUplink : 53 Kbps
              mbrDownlink : 53 Kbps
              gbrUplink : 53 Kbps
              gbrDownlink : 53 Kbps
            """.trimIndent(),
            bearer.text("epsQos"),
        )
        assertEquals(
            """
            trafficFlowTemplate
              operation : create new TFT
              packetFilters
                [0]
                  direction : bidirectional
                  identifier : 1
                  precedence : 1
                  protocolIdentifier : 17 (UDP)
                  ipv6RemoteAddress : 2001:db8::1/128
                  remotePort : 8080
                  localPort : 50010
            """.trimIndent(),
            bearer.text("trafficFlowTemplate"),
        )
        assertEquals("34720 Mbps", bearer.child("extendedApnAmbr").child("downlink").value)
    }

    @Test
    fun anSmsOverNasReadsInsideItsTransport() {
        val transport = nr("7e 00 67 02 00 1b  39 01 18  00 19 00 06 91 2143658709  0d 010f038188f8000004d4f29c0e")
        assertEquals("2 (SMS)", transport.child("payloadContainerType").value)
        val sms = transport.child("payloadContainer")
        assertEquals("0x01 (CP-Data)", sms.child("messageType").value)
        assertEquals("0 (RP-DATA, MS to network)", sms.child("cpUserData").child("rpMessageType").value)
    }

    @Test
    fun aRegistrationRequestsPolicyStateReads() {
        // The UE reports its UE policy sections (network 001-01, UPSC 1234) alongside a registration.
        val request = nr("7e 00 41 71 000b f200f11001004112345678 2e 04 f070f0f0 85 7b 000d 02 04 0007 0005 00f110 04d2 01 00")
        assertEquals("5 (UE policy container)", request.child("payloadContainerType").value)
        val sublist = request.child("payloadContainer").child("upsiSublist")
        assertEquals("001-01", sublist.child("plmn").value)
        assertEquals("1234", sublist.child("upscs").value)
    }

    @Test
    fun aReplayOfTheWholeS1NetworkCapabilityReadsAsOne() {
        // The network echoes all seven octets of the UE's S1 network capability, not five of security capabilities.
        val command = nr("7e 00 5d 11 02 04 f070f0f0 57 11 19 07 f0f0c040198030")
        val replayed = command.child("replayedS1UeSecurityCapabilities")
        assertEquals("supported", replayed.child("n1Mode").value)
        assertEquals("supported", replayed.child("dcnr").value)
        assertNull(replayed.children.firstOrNull { it.name == "gea" || it.name == "more" })
    }

    @Test
    fun smallSessionAndBearerElementsRead() {
        val request = nr("2e 05 01 c1 ffff")
        assertEquals("full data rate", request.child("integrityProtectionMaximumDataRate").child("uplink").value)
        val accept = nr("7e 00 42 01 01 60 02 6000")
        assertEquals("EBI 5, EBI 6", accept.child("epsBearerContextStatus").value)
    }
}
