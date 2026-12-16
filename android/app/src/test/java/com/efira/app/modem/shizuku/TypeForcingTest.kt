package com.efira.app.modem.shizuku

import com.efira.app.R
import com.efira.app.modem.Rat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RAT restriction through Android's allowed network types, against fake telephony. */
class TypeForcingTest {
    private val sim = Sim(0, 5)
    private val all = NetworkTypes.mask(Rat.entries.toSet())
    private val lte = NetworkTypes.mask(setOf(Rat.LTE))
    private val lteNr = NetworkTypes.mask(setOf(Rat.LTE, Rat.NR))

    private fun forcing(radio: FakeRadio) = TypeForcing(radio) { }

    @Test
    fun masksAreBuiltAndReadByGeneration() {
        assertEquals(0x1000L, lte)
        assertEquals(0x81000L, lteNr)
        // 2G and 3G together include CDMA: Android's "global" mode.
        assertEquals(0x9FBFFL, all)
        assertEquals(0x8003L or 0x14384L or NetworkTypes.CDMA, NetworkTypes.mask(setOf(Rat.GSM, Rat.WCDMA)))
        assertEquals(setOf(Rat.LTE, Rat.NR), NetworkTypes.rats(0x81000L))
        // LTE CA is LTE; a CDMA type counts as 2G or 3G by generation, not as GSM or UMTS by RAT.
        assertEquals(setOf(Rat.LTE), NetworkTypes.rats(1L shl 18))
        assertEquals(setOf(Rat.GSM), NetworkTypes.rats(1L shl 3))
        assertFalse(NetworkTypes.has(1L shl 3, Rat.GSM))
        // Types the modem lacks are dropped, unless nothing would be left.
        assertEquals(0x1000L, NetworkTypes.reachable(0x81000L, 0x1FFFL))
        assertEquals(0x80000L, NetworkTypes.reachable(0x80000L, 0x1FFFL))
        assertEquals(0x80000L, NetworkTypes.reachable(0x80000L, null))
    }

    @Test
    fun aSimOnLteIsRightForNrToo() {
        assertTrue(NetworkTypes.allows(0x80000L, 13))
        assertTrue(NetworkTypes.allows(0x1000L, 19))
        assertTrue(NetworkTypes.allows(0x1000L, 0))
        assertTrue(NetworkTypes.allows(0x1000L, NetworkTypes.IWLAN))
        assertFalse(NetworkTypes.allows(0x1000L, 3))
        assertFalse(NetworkTypes.allows(0x80000L, 16))
    }

    @Test
    fun gsmBandsGoByTheInterfacesNumbers() {
        assertEquals(listOf(8, 9, 10, 11, 12, 13), GsmBands.numbers(listOf(850, 900, 1800, 1900)))
        assertEquals(listOf(900, 1800), GsmBands.names(listOf(10, 12)))
    }

    @Test
    fun readsWhatIsInForceAndWhatTheModemLacks() {
        val radio = FakeRadio().apply {
            reasons[NetworkTypes.USER] = lteNr
            inForce = lteNr
            // A modem without NR or 2G: its list is complete (it includes LTE).
            modems = mapOf(0 to (0x1000L or 0x14384L))
        }
        val state = forcing(radio).read(sim)
        assertEquals(lteNr, state.allowed)
        assertEquals(setOf(Rat.GSM, Rat.NR), state.missing)
        assertFalse(state.hasNr)
        assertNull(state.heldBack)
        // A list without LTE is partial: nothing counts as missing.
        radio.modems = mapOf(0 to 0x8003L)
        assertTrue(forcing(radio).read(sim).missing.isEmpty())
    }

    @Test
    fun saysWhatAndroidHoldsBack() {
        val radio = FakeRadio().apply {
            reasons[NetworkTypes.USER] = all
            // Carrier settings exclude NR, and the modem runs exactly the rest.
            reasons[NetworkTypes.CARRIER] = all and 0x80000L.inv()
            reasons[NetworkTypes.POWER] = all
            inForce = all and 0x80000L.inv()
            unset = all
        }
        val state = forcing(radio).read(sim)
        // The choice under the user reason is reported, with what holds it back alongside.
        assertEquals(all, state.allowed)
        assertEquals(Remark(R.string.shizuku_types_held, listOf("5G"), listOf(Remark(R.string.shizuku_types_held_carrier, listOf("5G")))), state.heldBack)
    }

    @Test
    fun setsAndFindsTheModemOnIt() = runBlocking {
        val radio = FakeRadio().apply {
            reasons[NetworkTypes.USER] = all
            inForce = all
        }
        assertEquals(emptyList<Remark>(), forcing(radio).set(sim, setOf(Rat.LTE)))
        assertEquals(listOf("types 0x1000"), radio.calls)
    }

    @Test
    fun aMaskWithCdmaRefusedGoesOutWithoutIt() = runBlocking {
        val radio = FakeRadio().apply {
            inForce = lte
            onTypes = { mask ->
                if (mask and NetworkTypes.CDMA != 0L) false else {
                    inForce = mask
                    true
                }
            }
        }
        assertEquals(emptyList<Remark>(), forcing(radio).set(sim, setOf(Rat.GSM, Rat.WCDMA, Rat.LTE)))
        assertEquals(listOf("types 0x1FBFF", "types 0x1D387"), radio.calls)
    }

    @Test
    fun aModemThatTakesItOnlyWithTheRadioOffGetsAirplaneMode() = runBlocking {
        var off = false
        val radio = FakeRadio()
        radio.reasons[NetworkTypes.USER] = all
        radio.inForce = all
        radio.onTypes = { mask ->
            // Telephony accepts at once; the modem switches only while the radio is off.
            if (off) radio.inForce = mask
            true
        }
        val notes = TypeForcing(object : PhoneRadio by radio {
            override fun setAirplaneMode(on: Boolean) {
                off = on
                radio.setAirplaneMode(on)
            }
        }) { }.set(sim, setOf(Rat.LTE))
        assertEquals(listOf(Remark(R.string.shizuku_types_airplane)), notes)
        // With the radio off: the previous choice first (Android forwards only changes), then the new one.
        assertEquals(listOf("types 0x1000", "airplane on", "types 0x9FBFF", "types 0x1000", "airplane off"), radio.calls)
    }

    @Test
    fun aRefusalPutsTheChoiceOfBeforeBack() = runBlocking {
        val radio = FakeRadio().apply {
            reasons[NetworkTypes.USER] = all
            inForce = all
            onTypes = { it == all }
        }
        val refusal = runCatching { forcing(radio).set(sim, setOf(Rat.NR)) }.exceptionOrNull() as Refusal
        assertEquals(Remark(R.string.shizuku_types_restored), refusal.remark)
        assertEquals("types 0x9FBFF", radio.calls.last())
    }

    @Test
    fun nothingLeftIsRefusedBeforeAnythingIsSent() = runBlocking {
        val radio = FakeRadio().apply { modems = mapOf(0 to 0x1000L) }
        val refusal = runCatching { forcing(radio).set(sim, setOf(Rat.NR)) }.exceptionOrNull() as Refusal
        assertEquals(Remark(R.string.shizuku_keep_one_network), refusal.remark)
        assertTrue(radio.calls.isEmpty())
    }

    @Test
    fun aSimThatStaysOnItsOldNetworkIsSetAgainOffTheAir() = runBlocking {
        val radio = FakeRadio().apply {
            reasons[NetworkTypes.USER] = all
            inForce = all
            unset = all
            // The modem reports LTE only and the SIM stays on UMTS.
            networkType = 3
        }
        val notes = forcing(radio).set(sim, setOf(Rat.LTE))
        assertEquals(listOf(Remark(R.string.shizuku_types_again, 1)), notes)
        assertEquals(listOf("types 0x1000", "airplane on", "types 0x9FBFF", "types 0x1000", "airplane off"), radio.calls)
    }
}
