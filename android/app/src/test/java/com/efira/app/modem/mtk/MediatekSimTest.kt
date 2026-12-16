package com.efira.app.modem.mtk

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** `+CRSM` as a Helio A22's modem answers it, the values made up. */
class MediatekSimTest {
    @Test
    fun answersAreTheResponseThenItsStatus() {
        assertArrayEquals(byteArrayOf(0x62, 0x1C, 0x90.toByte(), 0x00), MediatekSim.answer("+CRSM: 144, 0, \"621C\""))
        // A file the card does not have: the status alone (6A 82).
        assertArrayEquals(byteArrayOf(0x6A, 0x82.toByte()), MediatekSim.answer("+CRSM: 106,130"))
        assertNull(MediatekSim.answer("OK"))
    }

    @Test
    fun getResponseAsksForTheWholeDescription() {
        val sent = ArrayList<String>()
        val card = MediatekSim { line -> sent += line; "+CRSM: 144,0,\"6219\"" }
        card.send(0x6F7E, 192, 0, 0, 15, "3F007FFF")
        card.send(0x6F7E, 176, 0, 0, 11, "3F007FFF")
        assertEquals(listOf("AT+CRSM=192,28542,0,0,0,,\"3F007FFF\"", "AT+CRSM=176,28542,0,0,11,,\"3F007FFF\""), sent)
    }
}
