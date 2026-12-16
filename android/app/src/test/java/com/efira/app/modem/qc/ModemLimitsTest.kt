package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Transmitter limits and modem policy as read on a Snapdragon 750G. */
class ModemLimitsTest {
    @Test
    fun thermalFrameworkAndSar() {
        val shell = """
            Z modem-lte-sub6-pa1 34000
            Z modem-mmw0-usr -273000
            Z 4G_pa_therm 34764
            Z xo_therm 36315
            C modem_pa 0 3
            C modem_skin 2 3
        """.trimIndent()
        val sar = QmiReply.parse(hexToBytes("02031202000e00020400000000001004000b000000"))
        val limits = TxLimits.parse(shell, sar)
        assertEquals(11, limits.sarState)
        assertEquals(listOf("modem-lte-sub6-pa1", "4G_pa_therm", "xo_therm"), limits.temperatures.map { it.name })
        assertEquals(34.764, limits.temperatures[1].celsius, 0.0001)
        assertEquals(listOf(Mitigation("modem_skin", 2, 3)), limits.active)
    }

    private val limited = hexToBytes("0200dbce281200008001e80e00000200df000888a0010000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000d50008082001000000300000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000")

    @Test
    fun policyBandsMatchTheHardware() {
        val lte = setOf(1, 2, 3, 4, 5, 7, 8, 20, 28, 32, 38, 40, 41)
        val nr = setOf(1, 3, 5, 7, 8, 20, 28, 38, 41, 77, 78)
        val xml = """<policy name = "LTE FEATURE RESTRICTION" policy_ver = "1103.2.8"><plmn_list name="dss_plmns" ns="global"> 228-01 262-02 262-01 </plmn_list></policy>"""
        val policy = ModemPolicy.of(limited, hexToBytes("06010000"), xml, mapOf("x" to xml), lte, nr, "262-01")
        assertEquals(262, policy.mcc)
        assertEquals(listOf("GSM", "UMTS", "LTE", "NR"), policy.technologies)
        assertEquals(lte, policy.lte)
        assertEquals(nr, policy.nr)
        assertTrue(policy.lteCut.isEmpty() && policy.nrCut.isEmpty())
        assertEquals(true, policy.dss)
        assertEquals(listOf("LTE FEATURE RESTRICTION 1103.2.8"), policy.rules)
        // Hardware lacking one of the record's bands: the record isn't trusted and nothing is returned.
        assertNull(ModemPolicy.of(limited, null, null, emptyMap(), lte - 41, nr, null).lte)
        // Hardware with an extra band: the policy removes it.
        assertEquals(setOf(66), ModemPolicy.of(limited, null, null, emptyMap(), lte + 66, nr, null).lteCut)
    }
}
