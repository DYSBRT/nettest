package com.efira.app.modem.qc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** An X52's own settings files and modem replies, and the lines they produce, in order. */
class EfsMiscTest {
    private val files = mapOf(
        "/nv/item_files/wcdma/rrc/wcdma_rrc_feature" to "1500",
        "/nv/item_files/wcdma/rrc/rrc_fe_fach_support" to "02",
        "/nv/item_files/wcdma/rrc/wcdma_ppac_support" to "01",
        "/nv/item_files/modem/lte/rrc/efs/lte_spec_feature_r11" to "87891000",
        "/nv/item_files/modem/lte/rrc/efs/lte_feature_disable" to "0000000000000000000000001000000000000000000000000000000000000000",
        "/nv/item_files/modem/lte/rrc/efs/lte_feature_disable_Subscription01" to "0000000000000000000000001000000000000000000000000000000000000000",
        "/nv/item_files/modem/lte/rrc/efs/lte_connection_ctrl_params" to "02031e00000032000000000000000000",
        "/nv/item_files/modem/lte/rrc/efs/lte_connection_ctrl_params_Subscription01" to "02031e00000032000000000000000000",
        "/nv/item_files/ims/IMS_enable" to "01",
        "/nv/item_files/ims/IMS_enable_Subscription01" to "01",
        "/nv/item_files/mcfg/mcfg_autoselect_by_uim" to "07",
        "/nv/item_files/mcfg/mcfg_autoselect_by_uim_Subscription01" to "07",
    )

    private fun read(path: String): ByteArray? = files[path]?.let(::hexToBytes)

    private fun shown(item: EfsMisc.Item): List<String> = item.lines.map { line ->
        when {
            line.mark != null -> mapOf(EfsMisc.Mark.ON to "✔", EfsMisc.Mark.OFF to "✖", EfsMisc.Mark.ODD to "⚠", EfsMisc.Mark.UNSET to "–").getValue(line.mark) + " " + line.text
            line.value != null -> line.value + " : " + line.text
            else -> line.text
        }
    }

    @Test
    fun theMiscFilesDecode() {
        val fdd = EfsMisc.swDefault(hexToBytes("4b551800000090a0"))
        val tdd = EfsMisc.swDefault(hexToBytes("4b55180000009080"))
        val items = EfsMisc.decode(::read, fdd, tdd)
        val got = items.map { (if (it.sim2) it.title + " (SIM 2)" else it.title) to shown(it) }
        val nv = "/nv/item_files/"
        val lte = nv + "modem/lte/rrc/efs/"
        val connection = listOf("3 : RRC Threshold", "30 s : RRC Timer Value", "0 ms : Conn Control Wait Time", "50 ms : Max Time Difference")
        assertEquals(
            listOf(
                nv + "wcdma/rrc/wcdma_rrc_feature" to listOf("✔ Enhanced Cell-FACH", "✔ Enhanced Cell-FACH DRX", "✔ MAC-is/i"),
                nv + "wcdma/rrc/rrc_fe_fach_support" to listOf("⚠ Further Enhanced Cell-FACH"),
                nv + "wcdma/rrc/wcdma_ppac_support" to listOf("✔ Paging Permission with Access Control"),
                "Software default · lte_spec_feature_r11" to listOf("✔ pdcp-SN-Extension-r11", "✔ crs-InterfHandl-r11", "✔ tdd-SpecialSubframe-r11", "✔ multipleTimingAdvance-r11"),
                lte + "lte_spec_feature_r11" to listOf(
                    "✔ pdcp-SN-Extension-r11", "✔ supportRohcContextContinue-r11", "✔ crs-InterfHandl-r11", "✔ ss-CCH-InterfHandl-r11",
                    "✔ tdd-SpecialSubframe-r11", "✔ multipleTimingAdvance-r11", "✔ ue-Rx-TxTimeDiffMeasurementsForMDT-r11", "✔ simultaneousAckNackAndCQI-Format3-r11",
                ),
                "Software default · lte_spec_feature_r11_tdd" to listOf("✔ pdcp-SN-Extension-r11", "✔ tdd-SpecialSubframe-r11", "✔ multipleTimingAdvance-r11"),
                lte + "lte_feature_disable" to listOf("✖ Logged measurement"),
                lte + "lte_feature_disable (SIM 2)" to listOf("✖ Logged measurement"),
                lte + "lte_connection_ctrl_params" to connection,
                lte + "lte_connection_ctrl_params (SIM 2)" to connection,
                nv + "ims/IMS_enable" to listOf("✔ IMS task enabled"),
                nv + "ims/IMS_enable (SIM 2)" to listOf("✔ IMS task enabled"),
                "Select MCFG on SIM change" to listOf("✔ by ICCID", "✔ with flex mapping", "✔ by IMSI"),
                "Select MCFG on SIM change (SIM 2)" to listOf("✔ by ICCID", "✔ with flex mapping", "✔ by IMSI"),
            ),
            got,
        )
        // Each file opens from its item; the modem's own lists have no file.
        assertEquals(lte + "lte_feature_disable_Subscription01", items.first { it.sim2 && it.title.endsWith("lte_feature_disable") }.path)
        assertNull(items.first { it.title.startsWith("Software default") }.path)
    }

    @Test
    fun blankAndOtherShapes() {
        // The software folder's copy where the modem's own is missing; a 4-byte indicator list read from its last bit.
        val fgi = EfsMisc.decode({ path -> if (path.endsWith("cap/fgi")) byteArrayOf(0, 0, 0, 0xC0.toByte()) else null }, null, null).single()
        assertEquals("/nv/item_files/modem/lte/rrc/cap/fgi", fgi.title)
        assertEquals(listOf("✔ DCI format 3a", "✔ Simultaneous CQI and ACK/NACK on PUCCH"), shown(fgi))
        // All zeros is blank; a 3-byte FGI file isn't read.
        assertEquals(listOf("Blank (filled with 0x00)"), shown(EfsMisc.decode({ path -> if (path.endsWith("efs/lte_rrc_device_feature_enable")) ByteArray(4) else null }, null, null).single()))
        assertEquals(emptyList<EfsMisc.Item>(), EfsMisc.decode({ path -> if (path.endsWith("cap/fgi")) ByteArray(3) else null }, null, null))
        // A band list: bit n is band n.
        assertEquals(listOf("✖ B1", "✖ B9"), shown(EfsMisc.decode({ path -> if (path.endsWith("efs/disable_4l_per_band")) byteArrayOf(1, 1) else null }, null, null).single()))
        // The overrides: −2 dBm per step for the level, signed dBm for the power.
        assertEquals(listOf("-124 dBm : LTE Rx minimum level override"), shown(EfsMisc.decode({ path -> if (path.endsWith("q_rxlevmin_custom_v2")) byteArrayOf(62) else null }, null, null).single()))
        assertEquals(listOf("20 dBm : LTE Tx maximum power override"), shown(EfsMisc.decode({ path -> if (path.endsWith("efs/p_lte_max")) byteArrayOf(20) else null }, null, null).single()))
        assertNull(EfsMisc.swDefault(hexToBytes("4b55180000000000")))
        assertNull(EfsMisc.swDefault(hexToBytes("134b5518")))
    }
}
