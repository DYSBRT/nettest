package com.efira.app.modem.shizuku

import com.efira.app.modem.mtk.MtkEm
import com.efira.app.modem.mtk.MtkLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** MediaTek L1 through the RIL without root: rild's lines and the layout extract (Helio A22). */
class ShellMtkTest {
    @Test
    fun rildsLineOfAnEngineeringMessage() {
        val line = "         1794956000.123   929   965 I AT      : [1] AT< +ENWINFO: 249,0102030405FF (RIL_URC2_READER, tid:2756815216)"
        val message = EnwInfo.parse(line)!!
        assertEquals(1, message.slot)
        assertEquals(249, message.index)
        assertEquals(listOf(1, 2, 3, 4, 5, 0xFF), message.body.map { it.toInt() and 0xFF })
        // A line cut mid-byte keeps the complete bytes.
        assertEquals(2, EnwInfo.parse("[0] AT< +ENWINFO: 291,0A0B0")!!.body.size)
        assertNull(EnwInfo.parse("[0] AT< +ECSQ: 22,49,1,1,1,-36,-367,4096,79,3 (RIL_URC_READER, tid:2758887792)"))
        assertNull(EnwInfo.parse("[0] AT> AT+EINFO=8,249,0 (RIL_CMD_READER_1, tid:1)"))
    }

    @Test
    fun theMessageGetsTheHeaderTheLayoutCountsFrom() {
        val bytes = EnwInfo.withHeader(16370, 249, byteArrayOf(7, 8))
        assertEquals(30, bytes.size)
        assertEquals(16370, (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8))
        assertEquals(249, bytes[24].toInt() and 0xFF)
        assertEquals(listOf<Byte>(7, 8), bytes.drop(28))
    }

    @Test
    fun theLayoutsExtractNamesTheMessagesAndTheirIndexes() {
        // LAYOUT_COMMAND's output: the header, SIM 2's modules, the mapping, the wanted messages' fields.
        val extract = """
            ###### VER 2.0 ######
            #SIM2_INFO
            753
            664
            #SIM3_INFO
            #MSG_EM_ID_MAPPING
            16370, 249
            16396, 291
            #EM_FILTER_INFO
            #MSG_INFO
            MSG_ID_EM_EL1_STATUS_IND(16370), cell_info[0].pci, 32, 2
            MSG_ID_EM_EL1_CIQ_PUSCH_IND(16396), pusch_tx_power, 40, 1
        """.trimIndent()
        val layout = MtkLayout.parse(extract.lineSequence(), ShellMtk.WANTED.toSet())
        assertEquals(16370, layout.idOf(MtkEm.EL1_STATUS))
        assertEquals(16396, layout.idOf(MtkEm.CIQ_PUSCH))
        assertEquals(2, layout.simOf(753))
        assertEquals(1, layout.simOf(752))
        val bytes = EnwInfo.withHeader(16370, 249, ByteArray(10).also { it[4] = 0x2D; it[5] = 0x01 })
        assertEquals(301, layout.message(16370)!!.int(bytes, "cell_info[0].pci"))
        // The command selects every wanted message, and exits 3 on a phone without the file.
        for (name in ShellMtk.WANTED) assertTrue(name, "-e '$name('" in ShellMtk.LAYOUT_COMMAND)
        assertTrue("exit 3" in ShellMtk.LAYOUT_COMMAND)
    }

    /** A shell runner that only counts its runs (the layout command is the only one expected). */
    private class Counting(private val answer: () -> String) : ShellRunner {
        var runs = 0
        override val available = true
        override suspend fun run(command: String): String {
            runs++
            return answer()
        }
        override fun start(command: Array<String>): Running = error("not followed here")
    }

    @Test
    fun telephonyThatPassesNoAtLeavesTheLayoutAlone() {
        // MT6899 (Android 17) without root: both OEM requests return RIL error 2.
        val runner = Counting { error("the layout was looked for") }
        val reader = ShellMtk(runner) { _, _ -> throw IOException("RIL error 2") }
        runBlocking { reader.run(listOf(1)) }
        assertEquals(0, runner.runs)
        assertNull(reader.layout)
        assertEquals("MediaTek L1 needs root here: telephony passes no AT commands on (RIL error 2)", reader.status)
    }

    @Test
    fun aModemThatRefusesEinfoIsSaidSo() {
        val runner = Counting { error("the layout was looked for") }
        val reader = ShellMtk(runner) { _, _ -> "ERROR" }
        runBlocking { reader.run(listOf(0)) }
        assertEquals(0, runner.runs)
        assertTrue(reader.status!!.startsWith("MediaTek L1 needs root here: the modem refused +EINFO"))
    }

    @Test
    fun noLayoutTheShellUserCanReadIsSaidPlainly() {
        val runner = Counting { throw IOException("no layout in md_mon") }
        val reader = ShellMtk(runner) { _, _ -> "+EINFO: 0\nOK" }
        runBlocking { reader.run(listOf(0)) }
        assertEquals(1, runner.runs)
        assertNull(reader.layout)
        assertEquals("MediaTek L1 needs root here: the modem's layout is out of the shell user's reach (no md_monitor copy)", reader.status)
    }
}
