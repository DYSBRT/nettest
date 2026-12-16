package com.efira.app.modem

import org.junit.Assert.assertEquals
import org.junit.Test

/** The title's name for an IMS voice registration: the serving cell decides between VoLTE and VoNR. */
class ImsVoiceTest {
    @Test
    fun theServingCellNamesTheMobileRegistration() {
        // SM8850 on Telekom SA: Android says LTE, the access is NR.
        assertEquals("VoNR", ImsVoice.LTE.labelOn(Rat.NR))
        // Back on LTE (or NSA) before IMS re-registers: the access is LTE.
        assertEquals("VoLTE", ImsVoice.NR.labelOn(Rat.LTE))
        assertEquals("VoLTE", ImsVoice.LTE.labelOn(Rat.LTE))
        // No serving cell known: Android's word.
        assertEquals("VoNR", ImsVoice.NR.labelOn(null))
    }

    @Test
    fun wiFiStaysWiFiOnAnyCell() {
        assertEquals("VoWiFi", ImsVoice.WIFI.labelOn(Rat.NR))
        assertEquals("Cross-SIM", ImsVoice.CROSS_SIM.labelOn(Rat.LTE))
    }
}
