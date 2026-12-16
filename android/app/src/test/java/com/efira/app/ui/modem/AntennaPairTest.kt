package com.efira.app.ui.modem

import com.efira.app.modem.qc.DiagStats
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** An LTE carrier's antennas in words: a dash for the count the modem does not name. */
class AntennaPairTest {
    private fun pair(counts: String): String? =
        antennaPair(DiagStats.parse(JSONObject("""{"ms":1000,"carriers":[{"slot":0,"earfcn":1275,"pci":325$counts}]}""")).carriers.single())

    @Test
    fun bothCounts() = assertEquals("2 x 4", pair(""","tx":2,"rx":4"""))

    @Test
    fun oneCount() {
        assertEquals("– x 4", pair(""","rx":4"""))
        assertEquals("2 x –", pair(""","tx":2"""))
    }

    /** Qualcomm without downlink data in the reading. */
    @Test
    fun noCount() = assertNull(pair(""))
}
