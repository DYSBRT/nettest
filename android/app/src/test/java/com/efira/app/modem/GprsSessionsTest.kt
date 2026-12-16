package com.efira.app.modem

import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PDP context setup (0x5230) from an X52 on EDGE: the request and the accept with its QoS as sent. The APN
 * and the address are made up.
 */
class GprsSessionsTest {
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun nas(layer: L3Layer, uplink: Boolean, body: String) = L3Message(1, 0, 1, layer, uplink, null, "SM", null, null, null, hex(body))

    // NSAPI 5, LLC SAPI 3, subscribed QoS (14 zero octets), IPv4v6 requested, APN "internet", PCO.
    private val request = nas(
        L3Layer.GSM_SM, true,
        "0a 41 05 03 0e" + "00".repeat(14) + " 02 018d 28 09 08696e7465726e6574 27 04 80 000d00",
    )
    // LLC SAPI 3, QoS (11 octets), radio priority 4, IPv6 2001:db8::1, PCO.
    private val accept = nas(
        L3Layer.GSM_SM, false,
        "8a 42 03 0b 23931f9396979774497878 04 2b 12 0157 20010db8000000000000000000000001 27 04 80 000d00",
    )

    @Test
    fun theRequestAndTheAcceptMakeOneContext() {
        val tracker = SessionTracker()
        assertTrue(tracker.on(request))
        assertEquals(false, tracker.of(0)!!.pdp.single().active)
        assertTrue(tracker.on(accept))
        val context = tracker.of(0)!!.pdp.single()
        assertTrue(context.active)
        assertEquals(5, context.nsapi)
        assertEquals("internet", context.apn)
        assertEquals(3, context.llcSapi)
        assertEquals(4, context.radioPriority)
        assertEquals("2001:db8::1", context.address)
        val qos = context.qos!!
        assertEquals(4, qos.delayClass)
        assertEquals(3, qos.reliabilityClass)
        assertEquals(9, qos.peakThroughput)
        assertEquals(3, qos.precedenceClass)
        assertEquals(31, qos.meanThroughput)
        assertEquals(4, qos.trafficClass)
        assertEquals(2, qos.deliveryOrder)
        assertEquals(300, qos.transferDelayMs)
        // 3G bit rates: 0x97 = 576 + 23 × 64 kbps, 0x78 = 64 + 56 × 8 kbps.
        assertEquals(2048, qos.maxUpKbps)
        assertEquals(2048, qos.maxDownKbps)
        assertEquals(512, qos.guaranteedUpKbps)
        assertEquals(512, qos.guaranteedDownKbps)
    }

    @Test
    fun bitRatesPast8640KbpsGoOnInTheExtendedOctets() {
        val tracker = SessionTracker()
        tracker.on(request)
        // 16 QoS octets: downlink 0xFE extends as 0x5A (16 Mbps + 16 × 1 Mbps); the uplink has no extension.
        tracker.on(nas(L3Layer.GSM_SM, false, "8a 42 03 10 23931f9396fefe7449787800" + "5a000000" + " 04 2b 12 0157 20010db8000000000000000000000001"))
        val qos = tracker.of(0)!!.pdp.single().qos!!
        assertEquals(32_000, qos.maxDownKbps)
        assertEquals(8640, qos.maxUpKbps)
    }

    @Test
    fun aSubscribedQosAsksForNothing() {
        val tracker = SessionTracker()
        tracker.on(request)
        assertNull(tracker.of(0)!!.pdp.single().qos)
    }

    @Test
    fun anIpv4v6Address() {
        val tracker = SessionTracker()
        tracker.on(request)
        tracker.on(nas(L3Layer.GSM_SM, false, "8a 42 03 03 239310 04 2b 16 018d c0000201 20010db8000000000000000000000002"))
        val context = tracker.of(0)!!.pdp.single()
        assertEquals("192.0.2.1 2001:db8::2", context.address)
        assertNull(context.qos!!.trafficClass)
    }

    @Test
    fun deactivationAndDetachEndContexts() {
        val tracker = SessionTracker()
        tracker.on(request)
        tracker.on(accept)
        // Deactivate PDP Context Accept from the network in the same transaction.
        assertTrue(tracker.on(nas(L3Layer.GSM_SM, false, "8a 47")))
        assertTrue(tracker.of(0)!!.pdp.isEmpty())
        tracker.on(request)
        tracker.on(accept)
        // A new GPRS attach.
        assertTrue(tracker.on(nas(L3Layer.GMM, true, "08 01")))
        assertTrue(tracker.of(0)!!.pdp.isEmpty())
        assertFalse(tracker.on(nas(L3Layer.GMM, true, "08 01")))
    }
}
