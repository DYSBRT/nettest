package com.efira.app.modem.sec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3G BCH blocks as passed on by a Shannon modem (SIM 1 and SIM 2, each on its own network). */
class UmtsBroadcastTest {
    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** SIM 1's network: a MIB (255 06), then SIB 1 whole (LAC 0x3469), then SIB 3 (RNC 1241, CID 16831). */
    private val sim1Mib = hex("ef0e00b4609540c5ae21400220448489c48b30454eea1b1039901800000000")
    private val sim1Sib1 = hex("f02e27100200062f9346942500244080430c1e1794b329e842400000000000")
    private val sim1Sib3 = hex("ef4e037a936506fdb6d20a0da040021129ea88800000000000000000000000")

    /** SIM 2's network: a MIB (255 01) with SIB 1's first segment, then its last one (LAC 0x0713). */
    private val sim2MibAndFirst = hex("e810209e5095402504b422081164f2321022f09b1812b07471001000441f90")
    private val sim2Last = hex("a726107f1c4d0940091b4010c1050afc9d3619a80000000000000000000000")

    @Test
    fun blocksAreRead() {
        val mib = UmtsBch.parts(sim1Mib).single { it.type == UmtsBch.MIB }
        assertEquals("255" to "06", UmtsBch.mibPlmn(mib.bits))
        val sib1 = UmtsBch.parts(sim1Sib1).single { it.type == UmtsBch.SIB1 }
        assertEquals(UmtsBch.Kind.COMPLETE, sib1.kind)
        assertEquals(0x3469, UmtsBch.sib1Lac(sib1.bits))
        val sib3 = UmtsBch.parts(sim1Sib3).single { it.type == UmtsBch.SIB3 }
        assertEquals((1241L shl 16) or 16831L, UmtsBch.sib3Cell(sib3.bits))
        // A MIB next to the first of SIB 1's two segments.
        val parts = UmtsBch.parts(sim2MibAndFirst)
        assertEquals("255" to "01", UmtsBch.mibPlmn(parts.single { it.type == UmtsBch.MIB }.bits))
        val first = parts.single { it.type == UmtsBch.SIB1 }
        assertEquals(UmtsBch.Kind.FIRST, first.kind)
        assertEquals(2, first.index)
        assertEquals(UmtsBch.Kind.LAST, UmtsBch.parts(sim2Last).single().kind)
        // Too short to parse: nothing.
        assertTrue(UmtsBch.parts(byteArrayOf(0x12)).isEmpty())
    }

    /** The item's PLMN (BCD), LAC and cell, as SdmDecode reads them. */
    private fun SdmItem.read(): Triple<Pair<String, String>?, Int?, Long?> {
        val p = SdmDecode.Bytes(bytes)
        val flags = p.u8(0)
        val plmn = if (flags and 1 != 0) listOf(p.u8(1) and 0xF, p.u8(1) shr 4, p.u8(2) and 0xF).joinToString("") to
            (listOf(p.u8(3) and 0xF, p.u8(3) shr 4) + listOfNotNull((p.u8(2) shr 4).takeIf { it <= 9 })).joinToString("") else null
        return Triple(plmn, if (flags and 2 != 0) (p.u8(4) shl 8) or p.u8(5) else null, if (flags and 4 != 0) p.u32(6).toLong() and 0xFFFFFFFL else null)
    }

    @Test
    fun theSimsOwnNetworksCellIsGiven() {
        val heard = UmtsBroadcast()
        heard.heard(1, 1_000, sim1Mib)
        heard.heard(1, 1_100, sim1Sib1)
        heard.heard(1, 1_200, sim1Sib3)
        // Searching, SIM 1's radio also reads the other network's MIB; it and the SIB 1 after it don't count for its own.
        heard.heard(1, 1_300, sim2MibAndFirst)
        heard.heard(1, 1_400, sim2Last)
        val own = heard.item(1, "25506", 10564, since = 0, now = 2_000)!!
        assertEquals(Triple("255" to "06", 0x3469, (1241L shl 16) or 16831L), own.read())
        assertEquals(1_000, own.ageMs)
        // The joined segments give the LAC of the other network's cell.
        assertEquals(Triple("255" to "01", 0x0713, null), heard.item(1, "25501", 10737, since = 0, now = 2_000)!!.read())
        // Without the phone's network, the last MIB heard counts.
        assertEquals("255" to "01", heard.item(1, null, 10737, since = 0, now = 2_000)!!.read().first)
        // No MIB of the SIM's network since it moved to its carrier: not camping there yet; the other radio heard none.
        assertNull(heard.item(1, "25506", 10564, since = 1_250, now = 2_000))
        assertNull(heard.item(2, "25506", 10564, since = 0, now = 2_000))
    }

    @Test
    fun aCellComeBackToIsKnownByItsCarrier() {
        val heard = UmtsBroadcast()
        heard.heard(1, 1_000, sim1Mib)
        heard.heard(1, 1_100, sim1Sib1)
        heard.heard(1, 1_200, sim1Sib3)
        assertEquals(0x3469, heard.item(1, "25506", 10564, since = 0, now = 2_000)!!.read().second)
        // The carrier lost for a while (the other SIM's call); back on it the phone reads only the MIB.
        heard.heard(1, 9_000, sim1Mib)
        assertEquals(Triple("255" to "06", 0x3469, (1241L shl 16) or 16831L), heard.item(1, "25506", 10564, since = 8_000, now = 9_500)!!.read())
        // On another carrier the cell is unknown.
        assertEquals(Triple("255" to "06", null, null), heard.item(1, "25506", 10712, since = 8_000, now = 9_500)!!.read())
    }

    @Test
    fun aSib3WithoutItsMibIsNobodys() {
        val heard = UmtsBroadcast()
        heard.heard(1, 1_000, sim1Sib3)
        assertNull(heard.item(1, null, 10564, since = 0, now = 2_000))
    }
}
