package com.efira.app.modem.qc

import com.efira.app.modem.Rat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A network scan answer of a Snapdragon 750G (Telekom SIM, GSM+UMTS+LTE asked). */
class NetworkScanTest {
    private val frame = QmiReply.parse(hexToBytes("0203122100de0002040000000000105d00070006010100650a54656c656b6f6d2e6465060101006603544447060102009a08566f6461666f6e6506010300aa076f32202d206465060102009a08566f6461666f6e6506010300aa076f32202d206465060117009a06323632203233112500070006010100080601010004060102000406010300080601020008060103000406011700081225000700060101000006010100000601020000060103000006010200000601030000060117000013040000000000161d000703000000040000000400000004000000040000000400000005000000"))

    @Test
    fun networksAreMergedByPlmnWithTheirTechnologies() {
        val scan = NetworkScanResult.of(frame)
        assertEquals(0, scan.result)
        assertEquals(listOf("262 01", "262 03", "262 02", "262 23"), scan.networks.map { it.plmn })
        val telekom = scan.networks[0]
        assertEquals("Telekom.de", telekom.name)
        assertEquals(setOf(Rat.LTE, Rat.GSM), telekom.rats)
        assertTrue(telekom.serving && telekom.home && !telekom.forbidden)
        assertEquals("NITZ", telekom.nameSource)
    }

    @Test
    fun forbiddenNetworksAreMarked() {
        val scan = NetworkScanResult.of(frame).networks.associateBy { it.plmn }
        assertTrue(scan.getValue("262 02").forbidden)
        assertTrue(scan.getValue("262 23").forbidden)
        assertEquals("MCC/MNC", scan.getValue("262 23").nameSource)
        val o2 = scan.getValue("262 03")
        assertFalse(o2.forbidden)
        assertTrue(o2.roaming)
        assertEquals("o2 - de", o2.name)
        assertEquals(setOf(Rat.LTE, Rat.GSM), o2.rats)
    }
}
