package com.efira.app.map

import org.junit.Assert.assertEquals
import org.junit.Test

class GoogleImageryTest {
    private val secret = "0123456789abcdef0123456789abcdef"

    /** Same pair as the tiles server's own test: nginx accepts what the app signs. */
    @Test
    fun signatureIsTheServers() {
        // 2025-12-08 00:00 UTC and any moment of that day: until is the start of 2025-12-10.
        assertEquals("f2lkEVnhigyPt3kzkIcajw,1765324800", EfiraGoogleImagery.value(nowS = 1_765_152_000, secret = secret))
        assertEquals("f2lkEVnhigyPt3kzkIcajw,1765324800", EfiraGoogleImagery.value(nowS = 1_765_238_399, secret = secret))
    }

    @Test
    fun aNewDayANewSignature() {
        assertEquals("1765411200", EfiraGoogleImagery.value(nowS = 1_765_238_400, secret = secret).substringAfter(','))
    }

    @Test
    fun keptCreditNamesGoogleAndTheView() {
        assertEquals("Google Maps", EfiraGoogleImagery.keptCredit(null))
        assertEquals("Google Maps · Imagery ©2026 Airbus", EfiraGoogleImagery.keptCredit(" Imagery ©2026 Airbus "))
    }
}
