package com.efira.app.modem.asn1

import org.junit.Assert.assertEquals
import org.junit.Test

/** UE policy containers in 5G NAS transports: the URSP rules and the phone's answers. */
class UePolicyTest {
    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun payload(hex: String): String = NasNr.decode(bytes(hex))!!.children.first { it.name == "payloadContainer" }.text()

    private val gaming = "04 07 06 67616d696e67"
    private val gamingRoutes = "0036 0012 01 000f $gaming 02 04 83000001 0012 02 000f $gaming 02 04 01000001 000c 03 0009 $gaming"
    private val gamingRouteText = """
      routeSelectionDescriptor
        precedence : 1
        dnn : gaming
        sNssai : SST 131 · SD 000001
      routeSelectionDescriptor
        precedence : 2
        dnn : gaming
        sNssai : eMBB · SD 000001
      routeSelectionDescriptor
        precedence : 3
        dnn : gaming"""

    @Test
    fun telekomsSlicesForGamingRead() {
        // Telekom.de SA: all traffic to eMBB SD 000001; Android's PRIORITIZE_LATENCY and two apps of another OS go to
        // DNN "gaming" on SST 131, then eMBB, then any slice.
        val message = "7e 00 68 05 0137 00 01 0133 0131 62f210 012c 04d2" +
            " 0014 01 0011 ff 0001 01 000b 0009 90 0006 02 04 01000001" +
            " 0062 01 005f 01 0024 08 97a498e3fc925c9489860333d06e4e47 12 5052494f524954495a455f4c4154454e4359 $gamingRoutes" +
            " 0056 01 0053 05 0018 08 4301d21197d942c9b1c2f67583c0f920 06 2a2e36303134 $gamingRoutes" +
            " 0056 01 0053 02 0018 08 4301d21197d942c9b1c2f67583c0f920 06 382e36303134 $gamingRoutes"
        assertEquals(317, bytes(message).size)
        assertEquals(
            """
payloadContainer
  procedureTransactionIdentity : 0
  messageType : 0x01 (manage UE policy command)
  uePolicySection
    plmn : 262-01
    upsc : 1234
    urspRule
      precedence : 255
      trafficDescriptor
        matchAll : all traffic
      routeSelectionDescriptor
        precedence : 144
        sNssai : eMBB · SD 000001
    urspRule
      precedence : 1
      trafficDescriptor
        osId : Android (97a498e3-fc92-5c94-8986-0333d06e4e47)
        osAppId : PRIORITIZE_LATENCY$gamingRouteText
    urspRule
      precedence : 5
      trafficDescriptor
        osId : 4301d211-97d9-42c9-b1c2-f67583c0f920
        osAppId : *.6014$gamingRouteText
    urspRule
      precedence : 2
      trafficDescriptor
        osId : 4301d211-97d9-42c9-b1c2-f67583c0f920
        osAppId : 8.6014$gamingRouteText
            """.trimIndent(),
            payload(message),
        )
    }

    @Test
    fun thePhonesAnswersRead() {
        // UE state indication: the sections it holds, ANDSP supported, its OS.
        assertEquals(
            """
payloadContainer
  procedureTransactionIdentity : 4
  messageType : 0x04 (UE state indication)
  upsiSublist
    plmn : 262-01
    upscs : 1234, 1235
  uePolicyClassmark : ANDSP
  ueOsId : Android (97a498e3-fc92-5c94-8986-0333d06e4e47)
            """.trimIndent(),
            payload("7e 00 67 05 0021 04 04 0009 0007 62f210 04d2 04d3 01 01 41 10 97a498e3fc925c9489860333d06e4e47"),
        )
        // A rejected command: section 1234's first instruction, protocol error.
        assertEquals(
            """
payloadContainer
  procedureTransactionIdentity : 4
  messageType : 0x03 (manage UE policy command reject)
  failedInstruction
    plmn : 262-01
    upsc : 1234
    instructionOrder : 1
    updsCause : 111 (protocol error, unspecified)
            """.trimIndent(),
            payload("7e 00 67 05 000d 04 03 0009 01 62f210 04d2 0001 6f"),
        )
    }

    @Test
    fun whatDoesNotReadStaysBytes() {
        // A deleted section; a port-and-protocol rule with a component of unknown length; a truncated rule.
        val message = "7e 00 68 05 002c 00 01 0028 0026 62f210 0002 04d2 001d 04d3 0019 01 0011 07 0007 30 11 50 0035 ff 01 0005 0003 03 0000" +
            " 0003 01 0001"
        assertEquals(
            """
payloadContainer
  procedureTransactionIdentity : 0
  messageType : 0x01 (manage UE policy command)
  uePolicySection
    plmn : 262-01
    upsc : 1234
    contents : none: the section is deleted
  uePolicySection
    plmn : 262-01
    upsc : 1235
    urspRule
      precedence : 7
      trafficDescriptor
        protocolIdentifier : 17 (UDP)
        remotePort : 53
        component 0xff : 01
      routeSelectionDescriptor
        precedence : 3
    undecoded : 0003010001
            """.trimIndent(),
            payload(message),
        )
    }
}
