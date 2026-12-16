package com.efira.app.modem

import com.efira.app.modem.asn1.AsnNode
import com.efira.app.modem.asn1.NasGsm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Made-up 2G/3G NAS messages per TS 24.008 and TS 24.011 (no real identities): network 001-01, IMSI 001010123456789,
 * TMSI and P-TMSI 12345678.
 */
class NasGsmTest {
    private fun bytes(hex: String) = hex.replace(" ", "").let { h -> ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }

    private fun decode(hex: String, uplink: Boolean? = null): AsnNode = NasGsm.decode(bytes(hex), uplink)!!

    private fun AsnNode.at(name: String): String? = find(name)!!.value

    private val ptmsi = "05 f4 12345678"
    private val imsi = "08 09 10101032547698"
    private val lai = "00f110 1234"
    private val rai = "$lai 01"

    // Delay class 3, reliability 3, peak 9, precedence 2, mean 31; interactive, no delivery order, erroneous SDUs not
    // delivered, 1500 octets, 384 kbit/s up, 8640 down raised to 16 Mbit/s by the extension octet, residual BER 1e-5,
    // SDU error ratio 1e-4, transfer delay 300 ms, priority 1, guaranteed 64 up and 128 down.
    private val qos = "0e 1b 92 1f 73 96 68 fe 74 49 40 48 00 4a 00"

    private val attachRequest = "08 01  02 e5e0  71  0a 63  $ptmsi  $rai  03 1a5343  19 aabbcc  17 2c  91"
    private val attachAccept = "08 02  01  49  41  $rai  19 aabbcc  17 2c  18 $ptmsi  2a 01 2c  8c  4a 03 00f120  b3  39 01 21"
    private val updateAccept = "08 09  10  49  $rai  18 $ptmsi  23 05 f4 87654321  32 02 2000  b1  6a 01 22"
    private val cipheringRequest = "08 12  13  50  21 00112233445566778899aabbccddeeff  82  28 10 0102030405060708090a0b0c0d0e0f10"
    private val information = "08 21  43 05 84 d4f29c0e  45 05 84 d4f29c0e  46 80  47 62110221035480  49 01 01"
    private val activateRequest = "2a 41  05  03  $qos  02 0121  28 09 08696e7465726e6574  27 1a 80  8021 10 01000010810600000000830600000000  000d 00  000a 00"
    private val activateAccept = "aa 42  03  $qos  02  2b 06 0121 0a000001  27 08 80 000d 04 08080808  34 01 00"
    private val deactivateRequest = "2a 46  24  91"
    private val updatingRequest = "05 48  32  $lai  53  $ptmsi  33 03 5319a2"
    private val updatingAccept = "05 02  $lai  17 $ptmsi  a1  4a 03 00f120"
    private val serviceRequest = "05 24  11  03 5319a2  $imsi"
    private val setupFromPhone = "03 45  04 01 a0  5e 06 81 1032547698  a1  15 02 0100"
    private val setupFromNetwork = "03 05  04 01 a0  34 07  5c 05 11 83 2143f5"
    private val disconnect = "83 25  02 e0 90"
    private val shortMessage = "09 01  10  00 2a  00  06 91 1032547698  05 0102030405"

    @Test
    fun attachRequestNamesThePhone() {
        val request = decode(attachRequest, uplink = true)
        assertEquals("GMM", request.name)
        assertEquals("GPRS mobility management", request.at("protocolDiscriminator"))
        assertEquals("0x01 (Attach Request)", request.at("messageType"))
        val capability = request.find("msNetworkCapability")!!
        assertEquals("GEA/1, GEA/2, GEA/3", capability.at("gea"))
        assertEquals("R99 or later", capability.at("revisionLevel"))
        assertEquals("supported", capability.at("pfcFeatureMode"))
        assertEquals("1 (GPRS attach)", request.at("attachType"))
        assertEquals("7 (no key available)", request.at("gprsCipheringKeySequenceNumber"))
        val drx = request.find("drxParameter")!!
        assertEquals("10", drx.at("splitPgCycleCode"))
        assertEquals("6 (T = 32)", drx.at("drxCycleLengthCoefficient"))
        assertEquals("not supported", drx.at("splitOnCcch"))
        assertEquals("max 4 s", drx.at("nonDrxTimer"))
        assertEquals("TMSI", request.find("mobileIdentity")!!.at("type"))
        assertEquals("12345678", request.find("mobileIdentity")!!.at("tmsi"))
        assertEquals("001-01 LAC 4660 RAC 1", request.at("oldRoutingAreaIdentification"))
        assertEquals("1a5343", request.at("msRadioAccessCapability"))
        assertEquals("aabbcc", request.at("oldPtmsiSignature"))
        assertEquals("12 min", request.at("requestedReadyTimerValue"))
        assertEquals("1 (valid TMSI available)", request.at("tmsiStatus"))
        // Bit 4 of the attach type: follow-on request.
        assertEquals("3 (combined GPRS/IMSI attach), follow-on request pending", decode("08 01 02 e5e0 1b").at("attachType"))
    }

    @Test
    fun attachAcceptNamesWhatTheNetworkGives() {
        val accept = decode(attachAccept, uplink = false)
        assertEquals("0x02 (Attach Accept)", accept.at("messageType"))
        assertEquals("1 (GPRS only attached)", accept.at("attachResult"))
        assertEquals("0 (not indicated)", accept.at("forceToStandby"))
        assertEquals("54 min", accept.at("periodicRaUpdateTimer"))
        assertEquals("1 (highest)", accept.at("radioPriorityForSms"))
        assertEquals("4 (lowest)", accept.at("radioPriorityForTom8"))
        assertEquals("001-01 LAC 4660 RAC 1", accept.at("routingAreaIdentification"))
        assertEquals("aabbcc", accept.at("ptmsiSignature"))
        assertEquals("12 min", accept.at("negotiatedReadyTimerValue"))
        assertEquals("12345678", accept.find("allocatedPtmsi")!!.at("tmsi"))
        assertEquals("12 min", accept.at("t3302Value"))
        assertEquals("present", accept.at("cellNotification"))
        assertEquals("001-02", accept.find("equivalentPlmns")!!.children.single().value)
        assertEquals("IMS voice over PS, emergency bearer services", accept.at("networkFeatureSupport"))
        assertEquals("1 h", accept.at("t3312ExtendedValue"))
        assertEquals("7 (GPRS services not allowed)", decode("08 04 07").at("gmmCause"))
    }

    @Test
    fun routingAreaUpdate() {
        val accept = decode(updateAccept, uplink = false)
        assertEquals("0x09 (Routing Area Update Accept)", accept.at("messageType"))
        assertEquals("0 (not indicated)", accept.at("forceToStandby"))
        assertEquals("1 (combined RA/LA updated)", accept.at("updateResult"))
        assertEquals("54 min", accept.at("periodicRaUpdateTimer"))
        assertEquals("001-01 LAC 4660 RAC 1", accept.at("routingAreaIdentification"))
        assertEquals("12345678", accept.find("allocatedPtmsi")!!.at("tmsi"))
        assertEquals("87654321", accept.find("msIdentity")!!.at("tmsi"))
        assertEquals("NSAPI 5", accept.at("pdpContextStatus"))
        assertEquals("emergency bearer services", accept.at("networkFeatureSupport"))
        assertEquals("2 min", accept.at("t3324Value"))
        val request = decode("08 08  73  $rai  03 1a5343  27 0a63  32 02 6000", uplink = true)
        assertEquals("3 (periodic updating)", request.at("updateType"))
        assertEquals("7 (no key available)", request.at("gprsCipheringKeySequenceNumber"))
        assertEquals("10", request.find("drxParameter")!!.at("splitPgCycleCode"))
        assertEquals("NSAPI 5, NSAPI 6", request.at("pdpContextStatus"))
        assertEquals("9 (MS identity cannot be derived by the network)", decode("08 0b 09 00").at("gmmCause"))
    }

    @Test
    fun authenticationAndCiphering() {
        val request = decode(cipheringRequest, uplink = false)
        assertEquals("0x12 (Authentication and Ciphering Request)", request.at("messageType"))
        assertEquals("3 (GEA/3)", request.at("cipheringAlgorithm"))
        assertEquals("1 (requested)", request.at("imeisvRequest"))
        assertEquals("0 (not indicated)", request.at("forceToStandby"))
        assertEquals("5", request.at("acReferenceNumber"))
        assertEquals("00112233445566778899aabbccddeeff", request.at("authenticationParameterRand"))
        assertEquals("2", request.at("gprsCipheringKeySequenceNumber"))
        // AUTN split into its parts: SQN ⊕ AK, AMF, MAC.
        assertEquals("010203040506", request.find("authenticationParameterAutn")!!.at("sqnXorAk"))
        assertEquals("0708", request.find("authenticationParameterAutn")!!.at("amf"))
        assertEquals("090a0b0c0d0e0f10", request.find("authenticationParameterAutn")!!.at("mac"))
        val response = decode("08 13  05  22 a1b2c3d4  23 09 1332547698103254f6", uplink = true)
        assertEquals("5", response.at("acReferenceNumber"))
        assertEquals("a1b2c3d4", response.at("authenticationParameterSres"))
        assertEquals("IMEISV", response.find("imeisv")!!.at("type"))
        assertEquals("1234567890123456", response.find("imeisv")!!.at("digits"))
        val failure = decode("08 1c  15  30 0e 0102030405060708090a0b0c0d0e", uplink = true)
        assertEquals("21 (synch failure)", failure.at("gmmCause"))
        assertEquals("010203040506", failure.find("authenticationFailureParameter")!!.at("sqnMsXorAk"))
        assertEquals("0708090a0b0c0d0e", failure.find("authenticationFailureParameter")!!.at("macS"))
    }

    @Test
    fun networkNameAndTime() {
        val told = decode(information, uplink = false)
        assertEquals("0x21 (GMM Information)", told.at("messageType"))
        assertEquals("Test", told.at("fullNameForNetwork"))
        assertEquals("Test", told.at("shortNameForNetwork"))
        assertEquals("UTC+2", told.at("localTimeZone"))
        assertEquals("2026-11-20 12:30:45 UTC+2", told.at("universalTimeAndLocalTimeZone"))
        assertEquals("+1 h", told.at("networkDaylightSavingTime"))
        // The CS-domain message carries the same elements.
        val circuit = decode("05 32  43 05 84 d4f29c0e  46 80", uplink = false)
        assertEquals("MM", circuit.name)
        assertEquals("0x32 (MM Information)", circuit.at("messageType"))
        assertEquals("Test", circuit.at("fullNameForNetwork"))
        assertEquals("UTC+2", circuit.at("localTimeZone"))
    }

    @Test
    fun aGprsDetachReadsByItsDirection() {
        val fromPhone = decode("08 05  0b  18 $ptmsi", uplink = true)
        assertEquals("0x05 (Detach Request)", fromPhone.at("messageType"))
        assertEquals("3 (combined GPRS/IMSI detach), power switched off", fromPhone.at("detachType"))
        assertEquals("12345678", fromPhone.find("ptmsi")!!.at("tmsi"))
        assertNull(fromPhone.find("forceToStandby"))
        val fromNetwork = decode("08 05  01  25 0a", uplink = false)
        assertEquals("1 (re-attach required)", fromNetwork.at("detachType"))
        assertEquals("0 (not indicated)", fromNetwork.at("forceToStandby"))
        assertEquals("10 (implicitly detached)", fromNetwork.at("gmmCause"))
    }

    @Test
    fun identityAskedAndGiven() {
        val asked = decode("08 15  02", uplink = false)
        assertEquals("2 (IMEI)", asked.at("identityType"))
        assertEquals("0 (not indicated)", asked.at("forceToStandby"))
        val given = decode("08 16  08 1a 32547698103254", uplink = true)
        assertEquals("IMEI", given.find("mobileIdentity")!!.at("type"))
        assertEquals("123456789012345", given.find("mobileIdentity")!!.at("digits"))
        val askedByMsc = decode("05 18  01", uplink = false)
        assertEquals("MM", askedByMsc.name)
        assertEquals("0x18 (Identity Request)", askedByMsc.at("messageType"))
        assertEquals("1 (IMSI)", askedByMsc.at("identityType"))
        val givenToMsc = decode("05 19  $imsi", uplink = true)
        assertEquals("0x19 (Identity Response)", givenToMsc.at("messageType"))
        assertEquals("IMSI", givenToMsc.find("mobileIdentity")!!.at("type"))
        assertEquals("001010123456789", givenToMsc.find("mobileIdentity")!!.at("digits"))
        assertEquals("no identity", decode("05 19  01 00", uplink = true).at("mobileIdentity"))
    }

    @Test
    fun activatePdpContextRequest() {
        val request = decode(activateRequest, uplink = true)
        assertEquals("SM", request.name)
        assertEquals("GPRS session management", request.at("protocolDiscriminator"))
        assertEquals("0 (from the originator)", request.at("tiFlag"))
        assertEquals("2", request.at("tiValue"))
        assertEquals("0x41 (Activate PDP Context Request)", request.at("messageType"))
        assertEquals("5", request.at("requestedNsapi"))
        assertEquals("3", request.at("requestedLlcSapi"))
        val qos = request.find("requestedQos")!!
        assertEquals("3", qos.at("delayClass"))
        assertEquals("3 (acknowledged RLC)", qos.at("reliabilityClass"))
        assertEquals("9 (up to 256000 octet/s)", qos.at("peakThroughput"))
        assertEquals("2 (normal priority)", qos.at("precedenceClass"))
        assertEquals("31 (best effort)", qos.at("meanThroughput"))
        assertEquals("3 (interactive)", qos.at("trafficClass"))
        assertEquals("2 (without delivery order)", qos.at("deliveryOrder"))
        assertEquals("3 (not delivered)", qos.at("deliveryOfErroneousSdus"))
        assertEquals("1500 octets", qos.at("maximumSduSize"))
        assertEquals("384 Kbps", qos.at("maximumBitRateUplink"))
        assertEquals("16 Mbps", qos.at("maximumBitRateDownlink"))
        assertEquals("7 (1e-5)", qos.at("residualBer"))
        assertEquals("4 (1e-4)", qos.at("sduErrorRatio"))
        assertEquals("300 ms", qos.at("transferDelay"))
        assertEquals("1", qos.at("trafficHandlingPriority"))
        assertEquals("64 Kbps", qos.at("guaranteedBitRateUplink"))
        assertEquals("128 Kbps", qos.at("guaranteedBitRateDownlink"))
        assertEquals("not optimised for signalling", qos.at("signallingIndication"))
        val address = request.find("requestedPdpAddress")!!
        assertEquals("IPv4", address.at("type"))
        assertNull(address.find("ipv4"))
        assertEquals("internet", request.at("accessPointName"))
        // The options the phone requests (ConfigurationOptions).
        assertEquals(
            """
            protocolConfigurationOptions
              ipcp : Configure-Request
                primaryDnsAddress : 0.0.0.0
                secondaryDnsAddress : 0.0.0.0
              dnsServerIpv4AddressRequest
              ipAddressAllocationViaNasSignalling
            """.trimIndent(),
            request.find("protocolConfigurationOptions")!!.text(),
        )
    }

    @Test
    fun activatePdpContextAccept() {
        val accept = decode(activateAccept, uplink = false)
        assertEquals("1 (to the originator)", accept.at("tiFlag"))
        assertEquals("2", accept.at("tiValue"))
        assertEquals("0x42 (Activate PDP Context Accept)", accept.at("messageType"))
        assertEquals("3", accept.at("negotiatedLlcSapi"))
        val qos = accept.find("negotiatedQos")!!
        assertEquals("3 (interactive)", qos.at("trafficClass"))
        assertEquals("384 Kbps", qos.at("maximumBitRateUplink"))
        assertEquals("16 Mbps", qos.at("maximumBitRateDownlink"))
        assertEquals("300 ms", qos.at("transferDelay"))
        assertEquals("2", accept.at("radioPriority"))
        val address = accept.find("pdpAddress")!!
        assertEquals("IPv4", address.at("type"))
        assertEquals("10.0.0.1", address.at("ipv4"))
        assertEquals("8.8.8.8", accept.find("protocolConfigurationOptions")!!.at("dnsServerIpv4Address"))
        assertEquals("0 (best effort)", accept.at("packetFlowIdentifier"))
    }

    @Test
    fun qosOfEveryRelease() {
        // R97: only the three octets of classes.
        val old = decode("aa 42  03  03 23 62 1f  01", uplink = false).find("negotiatedQos")!!
        assertEquals("4 (best effort)", old.at("delayClass"))
        assertEquals("6 (up to 32000 octet/s)", old.at("peakThroughput"))
        assertNull(old.find("trafficClass"))
        // All zero: the phone requests its subscribed QoS.
        val subscribed = decode("2a 41  05  03  0b ${"00".repeat(11)}  02 0121", uplink = true).find("requestedQos")!!
        assertEquals("0 (subscribed)", subscribed.at("trafficClass"))
        assertEquals("subscribed", subscribed.at("maximumBitRateDownlink"))
        // Every extension octet: 8640 kbit/s in the first, 42 Mbit/s up by the second, 300 Mbit/s down by the third.
        val wide = decode("aa 42  03  14 23 62 1f 91 96 fe fe 74 03 fe fe 00 fa fa 64 64 0b 0b 00 00  01", uplink = false).find("negotiatedQos")!!
        assertEquals("4 (background)", wide.at("trafficClass"))
        assertEquals("42 Mbps", wide.at("maximumBitRateUplink"))
        assertEquals("300 Mbps", wide.at("maximumBitRateDownlink"))
        assertEquals("42 Mbps", wide.at("guaranteedBitRateUplink"))
        assertEquals("300 Mbps", wide.at("guaranteedBitRateDownlink"))
        assertEquals("3", wide.at("trafficHandlingPriority"))
    }

    @Test
    fun pdpAddressOfEachKind() {
        val six = decode("aa 42  03  03 23621f  01  2b 12 0157 20010db8000000000000000000000001", uplink = false).find("pdpAddress")!!
        assertEquals("IPv6", six.at("type"))
        assertEquals("2001:db8::1", six.at("ipv6"))
        val both = decode("aa 42  03  03 23621f  01  2b 16 018d 0a000001 20010db8000000000000000000000001", uplink = false).find("pdpAddress")!!
        assertEquals("IPv4v6", both.at("type"))
        assertEquals("10.0.0.1", both.at("ipv4"))
        assertEquals("2001:db8::1", both.at("ipv6"))
        assertEquals("PPP", decode("2a 41  05  03  03 23621f  02 0001", uplink = true).find("requestedPdpAddress")!!.at("type"))
    }

    @Test
    fun deactivateAndTheRestOfSessions() {
        val request = decode(deactivateRequest, uplink = true)
        assertEquals("0x46 (Deactivate PDP Context Request)", request.at("messageType"))
        assertEquals("36 (regular deactivation)", request.at("smCause"))
        assertEquals("1 (tear down requested)", request.at("tearDownIndicator"))
        assertEquals("0x47 (Deactivate PDP Context Accept)", decode("aa 47", uplink = false).at("messageType"))
        val reject = decode("aa 43  1b  37 01 21", uplink = false)
        assertEquals("27 (missing or unknown APN)", reject.at("smCause"))
        assertEquals("1 h", reject.at("backOffTimerValue"))
        // Network-initiated modify request vs. the accept of the phone's request: different types and layouts.
        val fromNetwork = decode("8a 48  03  05  $qos  34 01 08", uplink = false)
        assertEquals("3", fromNetwork.at("radioPriority"))
        assertEquals("5", fromNetwork.at("requestedLlcSapi"))
        assertEquals("16 Mbps", fromNetwork.find("newQos")!!.at("maximumBitRateDownlink"))
        assertEquals("8", fromNetwork.at("packetFlowIdentifier"))
        val toPhone = decode("aa 4b  30 $qos  32 09  84", uplink = false)
        assertEquals("384 Kbps", toPhone.find("negotiatedQos")!!.at("maximumBitRateUplink"))
        assertEquals("9", toPhone.at("negotiatedLlcSapi"))
        assertEquals("4 (lowest)", toPhone.at("newRadioPriority"))
        // TI value 7: the identifier continues in the next octet, followed by the message type.
        val extended = decode("7a 89  55  6f", uplink = true)
        assertEquals("9", extended.at("tiValue"))
        assertEquals("0x55 (SM Status)", extended.at("messageType"))
        assertEquals("111 (protocol error, unspecified)", extended.at("smCause"))
        val secondary = decode("2a 4d  06  03  03 23621f  01 20", uplink = true)
        assertEquals("6", secondary.at("requestedNsapi"))
        assertEquals("flag 0, value 2", secondary.at("linkedTi"))
    }

    @Test
    fun locationUpdating() {
        val request = decode(updatingRequest, uplink = true)
        assertEquals("MM", request.name)
        assertEquals("mobility management", request.at("protocolDiscriminator"))
        assertEquals("0x08 (Location Updating Request)", request.at("messageType"))
        assertEquals("1", request.at("sendSequenceNumber"))
        assertEquals("2 (IMSI attach)", request.at("locationUpdatingType"))
        assertEquals("3", request.at("cipheringKeySequenceNumber"))
        assertEquals("001-01 LAC 4660", request.at("locationAreaIdentification"))
        val first = request.find("mobileStationClassmark1")!!
        assertEquals("2 (R99 or later)", first.at("revisionLevel"))
        assertEquals("implemented", first.at("earlyClassmarkSending"))
        assertEquals("available", first.at("a51"))
        assertEquals("3 (class 4)", first.at("rfPowerCapability"))
        assertEquals("12345678", request.find("mobileIdentity")!!.at("tmsi"))
        val second = request.find("mobileStationClassmark2")!!
        assertEquals("2 (R99 or later)", second.at("revisionLevel"))
        assertEquals("available", second.at("classmark3"))
        assertEquals("available", second.at("a53"))
        assertEquals("not available", second.at("a52"))
        // 0x19: SS screening 1, MT SMS, FC; 0xa2: classmark 3, LCS VA, UCS2 not set (default alphabet), A5/3.
        assertEquals("supported", second.at("mtSms"))
        assertEquals("supported", second.at("eGsmOrRGsm"))
        assertEquals("supported", second.at("lcsVaCapability"))
        assertEquals("default alphabet preferred", second.at("ucs2"))

        val accept = decode(updatingAccept, uplink = false)
        assertEquals("0x02 (Location Updating Accept)", accept.at("messageType"))
        assertNull(accept.find("sendSequenceNumber"))
        assertEquals("001-01 LAC 4660", accept.at("locationAreaIdentification"))
        assertEquals("12345678", accept.find("mobileIdentity")!!.at("tmsi"))
        assertEquals("present", accept.at("followOnProceed"))
        assertEquals("001-02", accept.find("equivalentPlmns")!!.children.single().value)
        assertEquals("15 (no suitable cells in location area)", decode("05 04 0f", uplink = false).at("rejectCause"))
    }

    @Test
    fun cmServiceAndAuthentication() {
        val request = decode(serviceRequest, uplink = true)
        assertEquals("0x24 (CM Service Request)", request.at("messageType"))
        assertEquals("1 (mobile originating call or packet mode connection)", request.at("cmServiceType"))
        assertEquals("1", request.at("cipheringKeySequenceNumber"))
        assertEquals("available", request.find("mobileStationClassmark2")!!.at("a53"))
        assertEquals("3 (class 4)", request.find("mobileStationClassmark2")!!.at("rfPowerCapability"))
        assertEquals("IMSI", request.find("mobileIdentity")!!.at("type"))
        assertEquals("001010123456789", request.find("mobileIdentity")!!.at("digits"))
        assertEquals("0x21 (CM Service Accept)", decode("05 21", uplink = false).at("messageType"))
        assertEquals("22 (congestion)", decode("05 22 16", uplink = false).at("rejectCause"))
        val challenge = decode("05 12  03  00112233445566778899aabbccddeeff  20 10 0102030405060708090a0b0c0d0e0f10", uplink = false)
        assertEquals("3", challenge.at("cipheringKeySequenceNumber"))
        assertEquals("00112233445566778899aabbccddeeff", challenge.at("authenticationParameterRand"))
        assertEquals("0708", challenge.find("authenticationParameterAutn")!!.at("amf"))
        val answer = decode("05 94  a1b2c3d4  21 04 e5f6a7b8", uplink = true)
        assertEquals("0x14 (Authentication Response)", answer.at("messageType"))
        assertEquals("2", answer.at("sendSequenceNumber"))
        assertEquals("a1b2c3d4", answer.at("authenticationResponseParameter"))
        assertEquals("e5f6a7b8", answer.at("authenticationResponseParameterExtension"))
        val gone = decode("05 01  53  $imsi", uplink = true)
        assertEquals("0x01 (IMSI Detach Indication)", gone.at("messageType"))
        assertEquals("001010123456789", gone.find("mobileIdentity")!!.at("digits"))
    }

    @Test
    fun callSetup() {
        val fromPhone = decode(setupFromPhone, uplink = true)
        assertEquals("CC", fromPhone.name)
        assertEquals("call control", fromPhone.at("protocolDiscriminator"))
        assertEquals("0 (from the originator)", fromPhone.at("tiFlag"))
        assertEquals("0", fromPhone.at("tiValue"))
        assertEquals("0x05 (Setup)", fromPhone.at("messageType"))
        assertEquals("1", fromPhone.at("sendSequenceNumber"))
        // 0xa0: full rate only, speech, no octets after it.
        assertEquals("full rate only", fromPhone.find("bearerCapability")!!.at("radioChannelRequirement"))
        assertEquals("speech", fromPhone.find("bearerCapability")!!.at("informationTransferCapability"))
        val called = fromPhone.find("calledPartyBcdNumber")!!
        assertEquals("0 (unknown)", called.at("typeOfNumber"))
        assertEquals("1 (ISDN/telephony)", called.at("numberingPlan"))
        assertEquals("0123456789", called.at("digits"))
        assertNull(called.find("presentationIndicator"))
        assertEquals("present", fromPhone.at("clirSuppression"))
        // 0x01 0x00: DTMF, one bearer.
        assertEquals("supported", fromPhone.find("callControlCapabilities")!!.at("dtmf"))
        assertEquals("1", fromPhone.find("callControlCapabilities")!!.at("maximumNumberOfSupportedBearers"))

        val fromNetwork = decode(setupFromNetwork, uplink = false)
        assertEquals("0x05 (Setup)", fromNetwork.at("messageType"))
        assertNull(fromNetwork.find("sendSequenceNumber"))
        assertEquals("7 (call waiting tone on)", fromNetwork.at("signal"))
        val calling = fromNetwork.find("callingPartyBcdNumber")!!
        assertEquals("1 (international)", calling.at("typeOfNumber"))
        assertEquals("0 (allowed)", calling.at("presentationIndicator"))
        assertEquals("3 (network provided)", calling.at("screeningIndicator"))
        assertEquals("12345", calling.at("digits"))
    }

    @Test
    fun callClearingAndProgress() {
        val clearing = decode(disconnect, uplink = false)
        assertEquals("1 (to the originator)", clearing.at("tiFlag"))
        assertEquals("0x25 (Disconnect)", clearing.at("messageType"))
        val cause = clearing.find("cause")!!
        assertEquals("3 (GSM PLMN)", cause.at("codingStandard"))
        assertEquals("0 (user)", cause.at("location"))
        assertEquals("16 (normal call clearing)", cause.at("causeValue"))
        // A release carries its cause as a tagged element; here with the recommendation octet and a diagnostic.
        val release = decode("03 2d  08 04 02 80 91 aa", uplink = true)
        assertEquals("0x2d (Release)", release.at("messageType"))
        assertEquals("2 (public network serving the local user)", release.at("location"))
        assertEquals("17 (user busy)", release.at("causeValue"))
        assertEquals("aa", release.at("diagnostics"))
        assertEquals("31 (normal, unspecified)", decode("83 2a  08 02 e0 9f", uplink = false).at("causeValue"))
        val alerting = decode("83 01  1e 02 e4 88", uplink = false)
        assertEquals("0x01 (Alerting)", alerting.at("messageType"))
        assertEquals("4 (public network serving the remote user)", alerting.at("location"))
        assertEquals("8 (in-band information or appropriate pattern now available)", alerting.at("progressDescription"))
        val status = decode("83 3d  02 e0 e2  ca", uplink = false)
        assertEquals("98 (message type not compatible with the protocol state)", status.at("causeValue"))
        assertEquals("10 (active)", status.at("callState"))
        val connected = decode("83 07  4c 04 91 2143f5", uplink = false)
        assertEquals("12345", connected.find("connectedNumber")!!.at("digits"))
        assertEquals("0x0f (Connect Acknowledge)", decode("03 0f", uplink = true).at("messageType"))
        assertEquals("5", decode("03 35  2c 35", uplink = true).at("keypadFacility"))
        // A call control message missing from the table: header and raw bytes.
        val modify = decode("03 17  01 a0", uplink = true)
        assertEquals("0x17 (Modify)", modify.at("messageType"))
        assertEquals("01a0", modify.at("informationElements"))
    }

    @Test
    fun aShortMessageDownToItsTpdu() {
        val data = decode(shortMessage, uplink = true)
        assertEquals("SMS", data.name)
        assertEquals("short message service", data.at("protocolDiscriminator"))
        assertEquals("0 (from the originator)", data.at("tiFlag"))
        assertEquals("0x01 (CP-Data)", data.at("messageType"))
        val relay = data.find("cpUserData")!!
        assertEquals("0 (RP-DATA, MS to network)", relay.at("rpMessageType"))
        assertEquals("42", relay.at("rpMessageReference"))
        assertEquals("empty", relay.at("rpOriginatorAddress"))
        val centre = relay.find("rpDestinationAddress")!!
        assertEquals("1 (international)", centre.at("typeOfNumber"))
        assertEquals("1 (ISDN/telephony)", centre.at("numberingPlan"))
        assertEquals("0123456789", centre.at("digits"))
        assertEquals("1 (SMS-SUBMIT)", relay.find("tpdu")!!.at("tpMessageType"))

        val acknowledged = decode("89 01  02  03 2a", uplink = false)
        assertEquals("3 (RP-ACK, network to MS)", acknowledged.at("rpMessageType"))
        assertEquals("42", acknowledged.at("rpMessageReference"))
        val refused = decode("89 01  04  05 2a 01 16", uplink = false)
        assertEquals("5 (RP-ERROR, network to MS)", refused.at("rpMessageType"))
        assertEquals("22 (memory capacity exceeded)", refused.at("rpCause"))
        assertEquals("0x04 (CP-Ack)", decode("89 04", uplink = false).at("messageType"))
        assertEquals("17 (network failure)", decode("09 10 11", uplink = true).at("cpCause"))
    }

    @Test
    fun supplementaryServicesKeepTheirBytes() {
        val register = decode("0b 7b  1c 03 a10100", uplink = true)
        assertEquals("SS", register.name)
        assertEquals("supplementary services", register.at("protocolDiscriminator"))
        assertEquals("0x3b (SS Register)", register.at("messageType"))
        assertEquals("1", register.at("sendSequenceNumber"))
        assertEquals("1c03a10100", register.at("informationElements"))
    }

    @Test
    fun whatIsNotInTheTableIsShownAndSkipped() {
        // An unknown message type keeps its bytes.
        val unknown = decode("08 7f 0102")
        assertEquals("0x7f", unknown.at("messageType"))
        assertEquals("0102", unknown.at("informationElements"))
        // An unknown element (0x7f, three octets), then a known one.
        val odd = decode("08 09  10  49  $rai  7f 03 aabbcc  17 2c", uplink = false)
        assertEquals("aabbcc", odd.at("element 0x7f"))
        assertEquals("12 min", odd.at("negotiatedReadyTimerValue"))
        // An unknown one-octet element: its identifier nibble and its value.
        assertEquals("3", decode("05 21  93", uplink = false).at("element 0x9-"))
        // A zero skip indicator is hidden; a non-zero one is shown.
        assertNull(decode("05 21", uplink = false).find("skipIndicator"))
        assertEquals("1", decode("15 21", uplink = false).at("skipIndicator"))
        // Not a 2G/3G NAS message: an unknown discriminator, no message type.
        assertNull(NasGsm.decode(bytes("0f 01"), null))
        assertNull(NasGsm.decode(bytes("08"), null))
        assertNull(NasGsm.decode(ByteArray(0), null))
        assertNull(NasGsm.decode(bytes("7a 89"), null))
    }

    @Test
    fun aMessageCutShortKeepsWhatCameBefore() {
        val cut = decode("08 02  01  49  41  00f1", uplink = false)
        assertEquals("0x02 (Attach Accept)", cut.at("messageType"))
        assertEquals("54 min", cut.at("periodicRaUpdateTimer"))
        assertNull(cut.find("routingAreaIdentification"))
        // Cut inside the QoS: the session header stays.
        val session = decode("2a 41  05  03  0e 1b 92", uplink = true)
        assertEquals("5", session.at("requestedNsapi"))
        assertNull(session.find("requestedQos"))
        // Every sample truncated to every length, each direction: nothing throws, the header is always there.
        val samples = listOf(
            attachRequest, attachAccept, updateAccept, cipheringRequest, information, activateRequest, activateAccept, deactivateRequest,
            updatingRequest, updatingAccept, serviceRequest, setupFromPhone, setupFromNetwork, disconnect, shortMessage,
        )
        for (sample in samples) {
            val whole = bytes(sample)
            for (length in 2..whole.size) {
                for (uplink in listOf(true, false, null)) assertNotNull(NasGsm.decode(whole.copyOf(length), uplink)!!.find("messageType"))
            }
        }
    }

    @Test
    fun anyBytesAreRead() {
        // Seeded random bytes behind each protocol discriminator: the header is decoded, nothing throws.
        val noise = java.util.Random(24008)
        repeat(30_000) {
            val message = ByteArray(3 + noise.nextInt(60)).also(noise::nextBytes)
            message[0] = ((message[0].toInt() and 0xF0) or listOf(3, 5, 8, 9, 10, 11)[it % 6]).toByte()
            for (uplink in listOf(true, false)) assertNotNull(NasGsm.decode(message, uplink)!!.find("messageType"))
        }
    }
}
