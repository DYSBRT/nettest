package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PDC indications from a Snapdragon 750G (Telekom SIM in slot 1). */
class MbnTest {
    private val list = hexToBytes(
        "04020024008502010200000010040002000000117202190100000014ff2a4fecfa0ef69ca9d12f4fceaf0d62b1038bd80100000014a0eb41fb6fca0924fc2f526e33fdb39f7fa707080100000014fc402b66384e98c17a9622eea8196ab339c7acff0100000014f4229dcb36dc79467cf0d3114f4c6bd8cd705a6701000000149b7af7b515c2b09f2ff409c1d30ae5b9b077bf100100000014e51efbc4fadedc0cefbf229093451c1b4b4f5d730100000014a9533fc447f050d4f7e2b7ca4b273be8a987b1300100000014aff4adea9c42031be16ba6ba16551298477b6ac501000000140da67a02c995db2e71d438e8877de501f0f03f5e0100000014ec2c8b7023316a57fa370886ba28fb460104a5de0100000014f9b685868f276f8b9746e1e9467b1bafad7c5bc60100000014dd366e8c0e3a5198f7104b7a94e583c70c8f233b010000001438245bc1b19a14ae896cdca2c03ad16796dea471010000001411357551487db553aba3e6a34cf8def21532843b01000000140bf69d5b03d76ad0bfd9aa12e3096fb4a3d258c30100000014cd01734d9a0b572b65d9edd7b69e7a121dcef34e010000001416d2120b18af2398afbd7fa626024f142926816e0100000014fdd5f63cc31541a2d4cea0f55a709a01916187960100000014b27d91ba5caaff85987995c43edd5373bd81ab79010000001452dc8086a926a929de7c043f053f6dfeae35deb30100000014c7493055f44a7a3429f08c8f6e98a006e7b614720100000014098490b496208b7b13934d0ef23fd2932347fabf01000000140fee1148845c92a483bc47a88e357cab33f024fd0100000014637e4753b33f5ea13e4e57ff28c163b3f0d0a17a0100000014d2b4eaf45e7fdb1ec3057a3867a5cf3a304cfd6612010001",
    )
    private val selected = hexToBytes("0401002200240001020000001004000100000011150014ff2a4fecfa0ef69ca9d12f4fceaf0d62b1038bd8")
    private val platform = hexToBytes(
        "04030022006900010200000010040003000000115a00592f646174612f76656e646f722f6d6f64656d5f636f6e6669672f6d6366675f68772f67656e657269632f636f6d6d6f6e2f42697472612f5354414e44414c4f4e452f4c412f4a31375f445344532f6d6366675f68772e6d626e",
    )
    private val info = hexToBytes(
        "0401002800a50001020000001004000500000011040030dd000012140013436f6d6d65726369616c2d44542d564f4c5445130400301f010a14040001000000156300312f726561646f6e6c792f6669726d776172652f696d6167652f6d6f64656d5f70722f6d6366672f636f6e666967732f6d6366675f73772f67656e657269632f45552f44542f566f4c54452f436f6d6d65726369616c2f6d6366675f73772e6d626e001604001f1f010a",
    )
    private val default = hexToBytes("0401002a0028000102000000100400040000001104003100e00a120400f0a40000130b000a53575f44454641554c54")

    @Test
    fun theListHasEveryConfiguration() {
        val configs = Mbn.configs(Mbn.indication(list))
        assertEquals(25, configs.size)
        assertTrue(configs.all { it.first == 1 && it.second.size == 20 })
        assertEquals("ff2a4fecfa0ef69ca9d12f4fceaf0d62b1038bd8", Mbn.hex(configs[0].second))
    }

    @Test
    fun theSoftwareListIsAskedForAPartAtATime() {
        // The request: type (software) and a byte 1 in TLV 0x12. With it, repeating the request returns the next 25
        // (a Snapdragon 750G holds 177); without it, an empty list.
        val op = Mbn.listOps().first()
        assertTrue(op.startsWith("0024:" + "110400" + "01000000" + "120100" + "01"))
        // The indication says more remain (TLV 0x12 at its end).
        assertEquals(1, Mbn.indication(list)!![0x12]!!.single().toInt())
    }

    @Test
    fun theSelectionAndThePlatformFile() {
        val (active, pending) = Mbn.selected(Mbn.indication(selected))
        assertEquals("ff2a4fecfa0ef69ca9d12f4fceaf0d62b1038bd8", Mbn.hex(active!!))
        assertNull(pending)
        val path = String(Mbn.selected(Mbn.indication(platform)).first!!, Charsets.UTF_8)
        assertEquals("/data/vendor/modem_config/mcfg_hw/generic/common/Bitra/STANDALONE/LA/J17_DSDS/mcfg_hw.mbn", path)
    }

    @Test
    fun aConfigurationsNameVersionAndFile() {
        val config = Mbn.info("ff2a", platform = false, tlvs = Mbn.indication(info))
        assertEquals("Commercial-DT-VOLTE", config.name)
        assertEquals("0x0A011F30", config.versionText)
        assertEquals(56624L, config.size)
        assertEquals("/readonly/firmware/image/modem_pr/mcfg/configs/mcfg_sw/generic/EU/DT/VoLTE/Commercial/mcfg_sw.mbn", config.path)
        assertEquals("generic/EU/DT/VoLTE/Commercial", config.where)
        assertEquals("SW_DEFAULT", Mbn.defaultName(Mbn.indication(default)))
    }

    @Test
    fun choosingIsDeactivateSelectActivateForTheSlot() {
        val ops = Mbn.selectOps(1, hexToBytes("ff2a4fecfa0ef69ca9d12f4fceaf0d62b1038bd8"))
        assertEquals(listOf("002b", "0023", "0027"), ops.map { it.substringBefore(':') })
        // Select: the type-and-id TLV, then the subscription (1 = SIM 2).
        assertTrue(ops[1].contains("011900" + "01000000" + "14" + "ff2a4fecfa0ef69ca9d12f4fceaf0d62b1038bd8" + "110400" + "01000000"))
        // Activate: type, activation type 0, subscription in TLV 0x12.
        assertTrue(ops[2].startsWith("0027:" + "010400" + "01000000" + "110400" + "00000000" + "120400" + "01000000"))
    }

    @Test
    fun aRefusedRegisteringIsNamed() {
        // Registering for PDC indications comes first; the requests proceed whatever the modem replies.
        fun answered(hex: String?, failure: String? = null) = QmiPipe.Answer(hex?.let(::hexToBytes), null, failure)
        assertEquals("0020:10010001", Mbn.REGISTER.wire)
        assertNull(Mbn.registerRefusal(answered("0201002000070002040000000000")))
        assertEquals("QMI error 71", Mbn.registerRefusal(answered("0201002000070002040001004700")))
        assertEquals("timeout", Mbn.registerRefusal(answered(null, "timeout")))
    }

    @Test
    fun aLongListComesAPartAtATime() {
        fun indication(vararg values: Int) = (intArrayOf(4, 1, 0, 0x24, 0, values.size, 0) + values).map { it.toByte() }.toByteArray()
        val first = indication(0x11, 2, 0, 1, 7, 0x12, 1, 0, 1)
        assertTrue(Mbn.more(first))
        assertTrue(!Mbn.more(indication(0x11, 2, 0, 1, 7, 0x12, 1, 0, 0)))
        assertTrue(!Mbn.more(indication(0x11, 2, 0, 1, 7)))
        // The same configurations again mean the list restarted, not its next part.
        assertTrue(Mbn.sameList(first, indication(0x12, 1, 0, 0, 0x11, 2, 0, 1, 7)))
        assertTrue(!Mbn.sameList(first, indication(0x11, 2, 0, 1, 8)))
        // Replies carried in the response aren't waited for; activation is waited for longest.
        assertEquals(0, Mbn.indicationMs(0x29))
        assertEquals(0, Mbn.indicationMs(0x2A))
        assertEquals(8_000, Mbn.indicationMs(0x27))
        assertEquals(3_000, Mbn.indicationMs(Mbn.LIST))
    }

    @Test
    fun `names given as decimal codes read as text`() {
        // As an SM8975 reports them.
        assertEquals("VF_DEU", Mbn.readable("86 70 95 68 69 85"))
        assertEquals("ACG_CWW_USA", Mbn.readable("65 67 71 95 67 87 87 95 85 83 65"))
        val name = "84 77 79 95 68 69 85".toByteArray()
        val config = Mbn.info("01", false, mapOf(0x12 to byteArrayOf(name.size.toByte()) + name))
        assertEquals("TMO_DEU", config.name)
        // Anything else as is: a plain name, a single number, non-printable codes, a mix.
        assertEquals("ROW_Commercial", Mbn.readable("ROW_Commercial"))
        assertEquals("2043", Mbn.readable("2043"))
        assertEquals("300 70", Mbn.readable("300 70"))
        assertEquals("05 70", Mbn.readable("05 70"))
        assertEquals("VF 2020", Mbn.readable("VF 2020"))
    }
}
