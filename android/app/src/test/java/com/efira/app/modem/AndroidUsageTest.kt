package com.efira.app.modem

import com.efira.app.modem.AndroidUsage.Companion.number
import com.efira.app.modem.AndroidUsage.Companion.resolve
import org.junit.Assert.assertEquals
import org.junit.Test

/** Whose word a subscription's usage setting is (Android's numbers: −1 unknown, 0 default, 1 voice, 2 data). */
class AndroidUsageTest {
    @Test
    fun whatTheSubscriptionWasToldComesFirst() {
        assertEquals(UsageSetting.DATA, resolve(told = 2, carrier = 1, phone = 1))
        assertEquals(UsageSetting.VOICE, resolve(told = 1, carrier = 2, phone = 2))
    }

    @Test
    fun thenTheOperatorsThenThePhonesOwn() {
        // A Pixel 9 as it is: told "default", the operator's settings name none.
        assertEquals(UsageSetting.VOICE, resolve(told = 0, carrier = -1, phone = 1))
        assertEquals(UsageSetting.DATA, resolve(told = 0, carrier = 2, phone = 1))
        assertEquals(UsageSetting.DATA, resolve(told = -1, carrier = 0, phone = 2))
        assertEquals(UsageSetting.VOICE, resolve(told = -1, carrier = -1, phone = 0))
    }

    @Test
    fun theNumbersAreAndroids() {
        assertEquals(1, number(UsageSetting.VOICE))
        assertEquals(2, number(UsageSetting.DATA))
        for (usage in UsageSetting.entries) assertEquals(usage, resolve(told = number(usage), carrier = -1, phone = 0))
    }
}
