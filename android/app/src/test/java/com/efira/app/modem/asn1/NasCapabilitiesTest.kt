package com.efira.app.modem.asn1

import org.junit.Assert.assertEquals
import org.junit.Test

/** NasCapabilities: capability elements taken from recorded attaches and registrations. */
class NasCapabilitiesTest {
    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun AsnNode.at(name: String): String? = children.first { it.name == name }.value

    @Test
    fun ueNetworkCapabilityReadsEveryOctet() {
        // S1 UE network capability from an SM8850's 5G registration.
        val capability = NasCapabilities.ueNetworkCapability("s1UeNetworkCapability", bytes("f0 70 c0 40 19 80 b0"))
        assertEquals("EEA0, 128-EEA1, 128-EEA2, 128-EEA3", capability.at("eea"))
        assertEquals("128-EIA1, 128-EIA2, 128-EIA3", capability.at("eia"))
        assertEquals("UEA0, UEA1", capability.at("uea"))
        assertEquals("UIA1", capability.at("uia"))
        assertEquals("default alphabet preferred", capability.at("ucs2"))
        assertEquals(listOf("supported", "supported", "supported", "not supported"), listOf("lpp", "accessClassControlForCsfb", "notification", "prose").map { capability.at(it) })
        assertEquals("supported", capability.at("epco"))
        // Octet 9: the bits the hints use for 5G support.
        assertEquals(listOf("supported", "supported", "supported"), listOf("bearers15", "n1Mode", "dcnr").map { capability.at(it) })
    }

    @Test
    fun msNetworkCapabilityAndClassmarks() {
        val network = NasCapabilities.msNetworkCapability("msNetworkCapability", bytes("65 b1 3e"))
        assertEquals("GEA/3, GEA/4", network.at("gea"))
        assertEquals("R99 or later", network.at("revisionLevel"))
        assertEquals(listOf("supported", "supported", "not supported"), listOf("isr", "srvccToGeranUtran", "geranNetworkSharing").map { network.at(it) })
        val third = NasCapabilities.classmark3("mobileStationClassmark3", bytes("61 14 04 e2 91 81 40 04 86 90"))
        assertEquals("GSM 1800, E-GSM or R-GSM", third.at("bands"))
        assertEquals("A5/4", third.at("a5"))
        assertEquals("MS assisted GPS, MS based GPS, conventional GPS", third.at("positioningMethods"))
        assertEquals(listOf("supported", "supported", "supported"), listOf("umtsFdd", "eutraFdd", "eutraTdd").map { third.at(it) })
        // A Rel-10 classmark ends here; no later-release field is invented.
        assertEquals("selectiveCipheringOfDownlinkSacch", third.children.last().name)
    }

    @Test
    fun codecsAndFiveGCapabilities() {
        val codecs = NasCapabilities.supportedCodecs("supportedCodecs", bytes("04 02 60 04  00 02 1f 02"))
        assertEquals("UMTS AMR 2, UMTS AMR, UMTS AMR-WB", codecs.at("umts"))
        assertEquals("HR AMR, FR AMR, GSM EFR, GSM HR, GSM FR, FR AMR-WB", codecs.at("gsm"))
        val mm = NasCapabilities.mmCapability("mmCapability", bytes("07 40 00 00 80 00 00 00 01"))
        assertEquals(listOf("supported", "supported", "supported", "supported"), listOf("lpp", "hoAttach", "s1Mode", "nssaa").map { mm.at(it) })
        assertEquals("not supported", mm.at("cag"))
        assertEquals("supported", mm.at("mcsIndicatorUpdate"))
        val security = NasCapabilities.ueSecurityCapability("ueSecurityCapability", bytes("f0 70"))
        assertEquals("5G-EA0, 128-5G-EA1, 128-5G-EA2, 128-5G-EA3", security.at("5g-ea"))
        assertEquals("128-5G-IA1, 128-5G-IA2, 128-5G-IA3", security.at("5g-ia"))
    }
}
