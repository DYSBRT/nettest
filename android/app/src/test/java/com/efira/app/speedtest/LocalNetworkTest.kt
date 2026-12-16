package com.efira.app.speedtest

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class LocalNetworkTest {
    private fun ip(text: String): InetAddress = InetAddress.getByName(text)

    private fun own(vararg addresses: String): List<LocalNetwork.Prefix> = addresses.map {
        LocalNetwork.Prefix(ip(it.substringBefore('/')), it.substringAfter('/').toInt())
    }

    @Test
    fun wifiPrefixesAreClosedButTheOwnAddressIsNot() {
        // A home Wi-Fi as Android lists it: the IPv4 /24, a global and a unique-local /64, the link-local /64.
        val wifi = own("192.168.178.75/24", "2001:db8:fb19:e100:431e:75b8:e503:5724/64", "fd51:30be:d9d7:0:a602:25f5:60db:18af/64", "fe80::9cac:ffff:fe74:69d0/64")
        listOf("192.168.178.1", "192.168.178.255", "2001:db8:fb19:e100::1", "fd51:30be:d9d7::1", "fe80::d624:ddff:fe21:7a7d").forEach {
            assertTrue(it, LocalNetwork.closed(wifi, ip(it)))
        }
        listOf("192.168.178.75", "192.168.179.1", "10.0.0.1", "1.1.1.1", "2001:db8:fb19:e101::1", "2606:4700:4700::1111").forEach {
            assertFalse(it, LocalNetwork.closed(wifi, ip(it)))
        }
    }

    @Test
    fun multicastAndBroadcastAreClosedOnAnyNetwork() {
        listOf("224.0.0.1", "239.255.255.250", "255.255.255.255", "ff02::1").forEach {
            assertTrue(it, LocalNetwork.closed(emptyList(), ip(it)))
        }
    }

    @Test
    fun mobilePrefixesCloseOnlyTheirOwnRange() {
        // A /32 leaves nothing else; a /30 closes its other three addresses. Carrier servers elsewhere stay open.
        val single = own("100.78.53.9/32", "2a00:20:641d:dc1a:ad72:2618:227a:a482/64")
        listOf("100.78.53.10", "100.64.0.1", "10.74.210.210", "139.7.30.125", "2a00:20:641d:dc1b::1").forEach {
            assertFalse(it, LocalNetwork.closed(single, ip(it)))
        }
        val four = own("10.121.42.146/30")
        assertTrue(LocalNetwork.closed(four, ip("10.121.42.145")))
        assertTrue(LocalNetwork.closed(four, ip("10.121.42.147")))
        assertFalse(LocalNetwork.closed(four, ip("10.121.42.149")))
    }

    @Test
    fun prefixesMatchBitsAndFamily() {
        val twelve = own("172.20.1.5/12")
        assertTrue(LocalNetwork.closed(twelve, ip("172.31.255.1")))
        assertFalse(LocalNetwork.closed(twelve, ip("172.32.0.1")))
        assertFalse(LocalNetwork.closed(own("10.0.2.15/0"), ip("10.0.2.2")))
        assertFalse(LocalNetwork.closed(own("fec0::5054:ff:fe12:3456/64"), ip("10.0.2.2")))
    }

    @Test
    fun localHostJudgesTypedHostsWithoutLookup() {
        listOf(
            "192.168.178.1", "10.74.210.210", "172.16.0.1", "169.254.1.1", "224.0.0.251", "255.255.255.255", "fe80::1%wlan0",
            "[fd00::1]", "fec0::2", "ff02::1", "printer.local", "NAS.LOCAL.", "nas.lan", "router.home.arpa", "box.internal",
        ).forEach { assertTrue(it, LocalNetwork.localHost(it)) }
        listOf("", " ", "8.8.8.8", "100.64.0.1", "2001:db8::1", "example.com", "999.1.1.1", "1.2.3", "local", "lan.example.com").forEach {
            assertFalse(it, LocalNetwork.localHost(it))
        }
    }

    @Test
    fun stepsAimAtTheLocalNetworkThroughHostsUrlsAndServers() {
        assertTrue(LocalNetwork.inSteps(listOf(ScriptStep(StepKind.PING, host = "192.168.1.1"))))
        assertFalse(LocalNetwork.inSteps(listOf(ScriptStep(StepKind.PING, host = "1.1.1.1"), ScriptStep(StepKind.WAIT))))
        val group = ScriptStep(StepKind.GROUP, steps = listOf(ScriptStep(StepKind.IPERF, host = "nas.lan")))
        assertTrue(LocalNetwork.inSteps(listOf(ScriptStep(StepKind.WAIT), group)))
        assertTrue(LocalNetwork.inSteps(listOf(ScriptStep(StepKind.FTP_DOWNLOAD, urls = listOf("ftp://user:pw@[fe80::1]:2121/file")))))
        assertTrue(LocalNetwork.inSteps(listOf(ScriptStep(StepKind.HTTP_GET, urls = listOf("https://example.com/a", "http://10.0.0.5:8080/b")))))
        assertFalse(LocalNetwork.inSteps(listOf(ScriptStep(StepKind.HTTP_POST, urls = listOf("https://example.com/upload", "not a url")))))
        val own = SpeedServer("own", "NAS", ServerKind.LIBRESPEED, "http://192.168.178.20/".toHttpUrl())
        assertTrue(LocalNetwork.inSteps(listOf(ScriptStep(StepKind.SPEEDTEST, server = own))))
        // URI keeps an IPv6 host's brackets; localHost drops them.
        assertEquals("[fe80::1]", LocalNetwork.hostOf("ftp://[fe80::1]/x"))
    }
}
