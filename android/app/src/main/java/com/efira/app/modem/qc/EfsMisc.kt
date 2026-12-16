package com.efira.app.modem.qc

/**
 * Decodes the modem's capability settings files item by item into text (bit names in [EfsMiscNames]). Read-only;
 * only files the modem has are listed.
 *
 * File types:
 * - bits ([bits]): each set bit names a feature, marked "✔" in an enable list or "✖" in a disable list; a file of
 *   2…8 bytes all 0x00 or all 0xFF is blank. Feature group indicators count from the other end (bit n is indicator
 *   33 − n) and are listed from the first; a disable_4l_per_band bit is a band.
 * - one flag per byte ([flags]): 1 on, 0 off, 0xFF not set, anything else odd.
 * - numbers in their own layout (HoRxD, connection control, barring), an override in dB(m), or raw bytes.
 * Two lists come from the modem itself, not a file: the software's default Release 11 capabilities (FDD and TDD), from
 * DIAG 4B 55 18 00 00 00 / … 02, a 32-bit word with reversed bit order ([swDefault]); X52 answers 90 A0 and 90 80.
 * Not here: dumps of the acquisition databases (acq_db, efs_*_acc_db).
 */
object EfsMisc {
    enum class Mark { ON, OFF, ODD, UNSET }

    /** A line: mark and text ("✔ Enhanced Cell-FACH"), value and label ("30 s : RRC Timer Value"), or plain text. */
    class Line(val text: String, val mark: Mark? = null, val value: String? = null) {
        override fun toString() = listOfNotNull(mark?.name, value, text).joinToString(" ")
    }

    /** One decoded file (or one of the modem's own lists); [path] is the file, null for the modem's own. */
    class Item(val title: String, val path: String?, val sim2: Boolean, val lines: List<Line>)

    /** Largest file read: feature masks are 32 bytes, the rest a few. */
    const val MAX = 4096

    /** DIAG request for the software's default Release 11 capabilities: 0 FDD, 2 TDD. */
    fun swDefaultQuery(tdd: Boolean) = byteArrayOf(0x4B, 0x55, 0x18, 0x00, 0x00, if (tdd) 0x02 else 0x00)

    /** The capabilities from the answer to [swDefaultQuery] as a little-endian mask; null if not one, or empty. */
    fun swDefault(answer: ByteArray): ByteArray? {
        if (answer.size < 8 || answer[0] != 0x4B.toByte() || answer[1] != 0x55.toByte() || answer[2] != 0x18.toByte()) return null
        val word = Integer.reverse((answer[4].toInt() and 0xFF) or ((answer[5].toInt() and 0xFF) shl 8) or ((answer[6].toInt() and 0xFF) shl 16) or ((answer[7].toInt() and 0xFF) shl 24))
        if (word == 0) return null
        return byteArrayOf(word.toByte(), (word shr 8).toByte(), (word shr 16).toByte(), (word shr 24).toByte())
    }

    private const val NV = "/nv/item_files/"
    private const val LTE_EFS = NV + "modem/lte/rrc/efs/"
    private const val LTE_CAP = NV + "modem/lte/rrc/cap/"
    private const val LTE_RRC = NV + "modem/lte/rrc/"
    private const val ML1 = NV + "modem/lte/ML1/"
    private const val NR_RRC = NV + "modem/nr5g/RRC/"
    private const val SIM2 = "_Subscription01"

    /** A file, or the first existing of [paths] (own and software copy: efs/…, cap/…); [accept] checks the size. */
    private class Entry(val paths: List<String>, val title: String? = null, val accept: (ByteArray) -> Boolean = { it.isNotEmpty() }, val decode: (ByteArray) -> List<Line>) {
        constructor(path: String, decode: (ByteArray) -> List<Line>) : this(listOf(path), decode = decode)
    }

    /** Decodes every known file, then the modem's own lists ([fdd], [tdd]: from [swDefault]). */
    fun decode(read: (String) -> ByteArray?, fdd: ByteArray?, tdd: ByteArray?): List<Item> {
        val out = ArrayList<Item>()
        for (entry in entries(fdd, tdd)) {
            if (entry is Item) {
                out += entry
                continue
            }
            entry as Entry
            for (path in entry.paths) {
                val bytes = read(path) ?: continue
                if (!entry.accept(bytes)) break
                val lines = entry.decode(bytes)
                if (lines.isNotEmpty()) out += Item(entry.title ?: path.removeSuffix(SIM2), path, path.endsWith(SIM2), lines)
                break
            }
        }
        return out
    }

    private fun entries(fdd: ByteArray?, tdd: ByteArray?): List<Any> = buildList {
        add(Entry(NV + "wcdma/rrc/wcdma_rrc_feature") { bits(it, true, Table.WCDMA) })
        add(Entry(NV + "wcdma/rrc/rrc_fe_fach_support") { flags(it, "Further Enhanced Cell-FACH") })
        add(Entry(NV + "wcdma/rrc/wcdma_ppac_support") { flags(it, "Paging Permission with Access Control") })
        add(Entry(listOf(LTE_EFS + "lte_fgi_r8", LTE_CAP + "fgi"), accept = { it.size == 4 }) { bits(it, true, Table.FGI_R8) })
        add(Entry(listOf(LTE_EFS + "lte_fgi_r9", LTE_CAP + "fgi_rel9"), accept = { it.size == 4 }) { bits(it, true, Table.FGI_R9) })
        add(Entry(listOf(LTE_EFS + "lte_fgi_r10", LTE_CAP + "fgi_r10"), accept = { it.size == 4 }) { bits(it, true, Table.FGI_R10) })
        fdd?.let { add(Item("Software default · lte_spec_feature_r11", null, false, bits(it, true, Table.R11))) }
        add(Entry(listOf(LTE_EFS + "lte_spec_feature_r11", LTE_CAP + "fdd_cap_r11"), accept = { it.size == 4 }) { bits(it, true, Table.R11) })
        tdd?.let { add(Item("Software default · lte_spec_feature_r11_tdd", null, false, bits(it, true, Table.R11))) }
        add(Entry(listOf(LTE_EFS + "lte_spec_feature_r11_tdd", LTE_CAP + "tdd_cap_r11"), accept = { it.size == 4 }) { bits(it, true, Table.R11) })
        add(Entry(listOf(LTE_EFS + "lte_feature_enable", LTE_CAP + "lte_feature_enable")) { bits(it, true, Table.LTE_FEATURE) })
        add(Entry(LTE_EFS + "lte_feature_enable$SIM2") { bits(it, true, Table.LTE_FEATURE) })
        add(Entry(LTE_EFS + "lte_rrc_device_feature_enable") { bits(it, true, Table.RRC_DEVICE) })
        add(Entry(LTE_EFS + "lte_rrc_sub_feature_enable") { bits(it, true, Table.RRC_SUB) })
        add(Entry(LTE_EFS + "lte_rrc_sub_feature_enable$SIM2") { bits(it, true, Table.RRC_SUB) })
        add(Entry(listOf(LTE_EFS + "lte_feature_disable", LTE_CAP + "lte_feature_disable")) { bits(it, false, Table.LTE_FEATURE) })
        add(Entry(LTE_EFS + "lte_feature_disable$SIM2") { bits(it, false, Table.LTE_FEATURE) })
        add(Entry(LTE_EFS + "lte_rrc_device_feature_disable") { bits(it, false, Table.RRC_DEVICE) })
        add(Entry(LTE_EFS + "lte_rrc_sub_feature_disable") { bits(it, false, Table.RRC_SUB) })
        add(Entry(LTE_EFS + "lte_rrc_sub_feature_disable$SIM2") { bits(it, false, Table.RRC_SUB) })
        add(Entry(LTE_CAP + "enable_cap_ies") { bits(it, true, Table.CAP_IES) })
        add(Entry(LTE_CAP + "disable_cap_ies") { bits(it, false, Table.CAP_IES) })
        add(Entry(listOf(LTE_EFS + "disable_4l_per_band", LTE_RRC + "disable_4l_per_band")) { bits(it, false, Table.BANDS) })
        add(Entry(listOf(LTE_EFS + "ho_rxd_config", ML1 + "ho_rxd_config"), accept = { it.size >= 12 }, decode = ::hoRxd))
        add(Entry(listOf(LTE_EFS + "ho_rxd_config_sp", ML1 + "ho_rxd_config_sp"), accept = { it.size >= 16 }, decode = ::hoRxdSp))
        add(Entry(listOf(LTE_EFS + "ho_rxd_mimo_config_sp", ML1 + "ho_rxd_mimo_config_sp"), accept = { it.size >= 16 }, decode = ::hoRxdSp))
        add(Entry(listOf(LTE_EFS + "max_cc_supported", LTE_CAP + "max_cc_supported"), decode = ::hex))
        add(Entry(listOf(LTE_EFS + "lte_connection_ctrl_params"), accept = { it.size >= 16 }, decode = ::connectionControl))
        add(Entry(listOf(LTE_EFS + "lte_connection_ctrl_params$SIM2"), accept = { it.size >= 16 }, decode = ::connectionControl))
        add(Entry(listOf(LTE_EFS + "lte_conn_ctrl_barring_optimz_params"), accept = { it.size >= 14 }, decode = ::barring))
        add(Entry(listOf(LTE_EFS + "lte_conn_ctrl_barring_optimz_params$SIM2"), accept = { it.size >= 14 }, decode = ::barring))
        add(Entry(LTE_RRC + "asym_mimo_horxd", ::hex))
        add(Entry(listOf(LTE_EFS + "cell_selection_opt_params"), accept = { it.size >= 8 }) { named(it, true, CELL_SELECTION) })
        add(Entry(listOf(LTE_EFS + "q_rxlevmin_optmz_params"), accept = { it.size >= 8 }) { named(it, true, RXLEVMIN_OPTIMISE) })
        add(Entry(listOf(LTE_EFS + "q_rxlevmin_custom_v2", LTE_RRC + "q_rxlevmin_custom")) { rxLevMin(it, "LTE Rx minimum level override") })
        add(Entry(LTE_EFS + "q_rxlevmin_custom_v2$SIM2") { rxLevMin(it, "LTE Rx minimum level override") })
        add(Entry(LTE_EFS + "p_lte_max") { power(it, "LTE Tx maximum power override") })
        add(Entry(LTE_EFS + "p_lte_max$SIM2") { power(it, "LTE Tx maximum power override") })
        add(Entry(ML1 + "pmax_adjust") { flags(it, "LTE Tx relaxed power limit") })
        add(Entry(ML1 + "pmax_adjust_endc") { flags(it, "LTE+NSA Tx relaxed power limit") })
        // NR_GENERAL_3 for a 3-byte file (or a DE.2 modem, which can't be detected here), else NR_GENERAL.
        add(Entry(NR_RRC + "cap_feature_general_params") { flags(it, *(if (it.size == 3) NR_GENERAL_3 else NR_GENERAL).toTypedArray()) })
        add(Entry(NR_RRC + "cap_disable_ul_256qam") { named(it, false, listOf("NR FR1 UL 256-QAM", "", "", "", "", "", "", "", "NR FR2 UL 256-QAM")) })
        add(Entry(NR_RRC + "cap_limit_bw", ::hex))
        add(Entry(NV + "modem/nr5g_connection_control", ::hex))
        add(Entry(NV + "modem/nr5g_connection_control$SIM2", ::hex))
        add(Entry(NV + "modem/nr5g/rrc/q_rxlevmin_custom") { rxLevMin(it, "NR Rx minimum level override") })
        add(Entry(NR_RRC + "cap_control_pc1dot5") { flags(it, "NR power class 1.5") })
        add(Entry(NR_RRC + "cap_control_mrdc_f_plus_t_band_combos") { flags(it, "NSA CA FDD+TDD DL") })
        add(Entry(NR_RRC + "cap_control_mrdc_f_plus_f_band_combos") { flags(it, "NSA CA FDD+FDD DL") })
        add(Entry(NR_RRC + "cap_control_mrdc_t_plus_t_band_combos") { flags(it, "NSA CA TDD+TDD Intra Contiguous", "NSA CA TDD+TDD Intra Non-Contiguous", "NSA CA TDD+TDD Inter") })
        add(Entry(NR_RRC + "cap_control_mrdc_2x_f_plus_f_band_combos") { flags(it, "NSA CA 2xFDD DL") })
        add(Entry(NR_RRC + "cap_control_nrca_f_plus_t_band_combos") { flags(it, "NR CA FDD+TDD") })
        add(Entry(NR_RRC + "cap_control_nrca_t_plus_t_band_combos") { flags(it, "NR CA TDD+TDD Intra Contiguous", "NR CA TDD+TDD Intra Non-Contiguous", "NR CA TDD+TDD Inter") })
        add(Entry(NR_RRC + "cap_control_t_plus_f_band_combos") { named(it, true, listOf("NR CA TDD+FDD Single-SIM", "NR CA TDD+FDD Multi-SIM", "with SA", "with NSA")) })
        add(Entry(NR_RRC + "cap_control_nrca_f_plus_f_band_combos") { flags(it, "NR CA FDD+FDD DL", "NR CA FDD+FDD+FDD DL") })
        add(Entry(NR_RRC + "cap_control_nr_t_plus_t_band_combos") { flags(it, "NSA CA TDD+TDD Single-SIM", "NSA CA TDD+TDD Multi-SIM") })
        add(Entry(NR_RRC + "cap_control_nrca_2x_f_plus_t_band_combos") { flags(it, "NR CA FDD+TDD UL") })
        add(Entry(NR_RRC + "cap_control_nrca_3x_f_plus_t_band_combos") {
            flags(it, "NR CA FDD+2xTDD DL FDD PCC", "NR CA FDD+2xTDD DL TDD PCC", "NR CA 2xFDD+TDD DL FDD PCC", "NR CA 2xFDD+TDD DL TDD PCC", "NR CA FDD+2xTDD ULCA", "NR CA 2xFDD+TDD ULCA")
        })
        add(Entry(NR_RRC + "cap_control_nrca_3x_t_plus_t_band_combos") { flags(it, "NR CA 3xTDD DL") })
        add(Entry(NR_RRC + "cap_control_nrca_4x_fdd_band_combos") { flags(it, "NR CA 4xFDD DL") })
        add(Entry(NR_RRC + "cap_control_nrca_4x_f_plus_t_band_combos") { flags(it, "NR CA 2xFDD+2xTDD DL FDD+TDD UL", "NR CA 2xFDD+2xTDD DL FDD PCC", "NR CA 2xFDD+2xTDD DL TDD PCC") })
        add(Entry(NR_RRC + "cap_control_nrca_4x_f_plus_t_band_combos_v2") {
            flags(it, "NR CA FDD+3xTDD DL FDD+TDD UL", "NR CA FDD+3xTDD DL FDD PCC", "NR CA FDD+3xTDD DL TDD PCC", "NR CA 3xFDD+TDD DL FDD+TDD UL", "NR CA 3xFDD+TDD DL FDD PCC", "NR CA 3xFDD+TDD DL TDD PCC")
        })
        add(Entry(NV + "ims/IMS_enable") { flags(it, "IMS task enabled") })
        add(Entry(NV + "ims/IMS_enable$SIM2") { flags(it, "IMS task enabled") })
        add(Entry(listOf(NV + "mcfg/mcfg_autoselect_by_uim"), title = "Select MCFG on SIM change") { named(it, true, MCFG) })
        add(Entry(listOf(NV + "mcfg/mcfg_autoselect_by_uim$SIM2"), title = "Select MCFG on SIM change") { named(it, true, MCFG) })
    }

    private val CELL_SELECTION = listOf(
        "bsr_qrx_is_enabled", "use_prx_only", "save_acq_db_enabled", "intra_lte_redir_test_enabled", "use_all_mnc_digits_enabled",
        "q_rxlevmin_optmz_supported", "", "", "q_rxlevmin_optmz_threshold",
    )
    private val RXLEVMIN_OPTIMISE = listOf("q_rxlevmin_optmz_supported", "", "", "", "", "", "", "", "q_rxlevmin_optmz_threshold")
    private val NR_GENERAL_3 = listOf(
        "NR UL through MCG path or SCG path for the split", "NR RRC inactive state", "Overheating assistance information",
        "NR+NR UL through MCG path or SCG path for the split", "max_bw_pref_r16_fr1", "max_bw_pref_r16_fr2", "max_cc_pref_r16",
        "max_mimo_layer_pref_r16_fr1", "max_mimo_layer_pref_r16_fr2", "drx_pref_r16", "rel_pref_r16", "min_sched_offset_pref_r16",
    )
    private val NR_GENERAL = listOf(
        "NR UL through MCG path or SCG path for the split", "NR RRC inactive state", "NR+NR UL through MCG path or SCG path for the split",
        "max_bw_pref_r16_fr1", "max_bw_pref_r16_fr2", "Overheating assistance information", "max_cc_pref_r16",
        "max_mimo_layer_pref_r16_fr1", "max_mimo_layer_pref_r16_fr2", "drx_pref_r16", "rel_pref_r16", "min_sched_offset_pref_r16",
    )
    private val MCFG = listOf("by ICCID", "with flex mapping", "by IMSI", "", "", "with MBN update only", "", "by HLOS")

    /** Bit name tables, and the name for a bit the table lacks. */
    private enum class Table(val names: Map<Int, String>?, val unknown: String, val offset: Int = 0, val backwards: Boolean = false) {
        LTE_FEATURE(EfsMiscNames.LTE_FEATURE, "Unknown feature"),
        RRC_DEVICE(EfsMiscNames.LTE_RRC_DEVICE, "Unknown feature"),
        RRC_SUB(EfsMiscNames.LTE_RRC_SUB, "Unknown feature", offset = 256),
        CAP_IES(EfsMiscNames.CAP_IES, "Invalid capability"),
        BANDS(null, ""),
        FGI_R8(EfsMiscNames.FGI_R8, "Invalid indicator", backwards = true),
        FGI_R9(EfsMiscNames.FGI_R9, "Invalid indicator", backwards = true),
        FGI_R10(EfsMiscNames.FGI_R10, "Invalid indicator", backwards = true),
        R11(EfsMiscNames.SPEC_R11, "Unknown feature"),
        WCDMA(EfsMiscNames.WCDMA_RRC, "Unknown feature"),
    }

    /** A file of 2…8 bytes, all 0x00 or all 0xFF, is blank. */
    private fun blank(bytes: ByteArray): Line? {
        if (bytes.size !in 2..8 || bytes.any { it != bytes[0] }) return null
        return when (bytes[0].toInt()) {
            0 -> Line("Blank (filled with 0x00)")
            -1 -> Line("Blank (filled with 0xff)")
            else -> null
        }
    }

    /** Set bits, each with its [table] name; [on] lists them as enabled, else as disabled. */
    private fun bits(bytes: ByteArray, on: Boolean, table: Table): List<Line> {
        blank(bytes)?.let { return listOf(it) }
        val lines = ArrayList<Line>()
        for (bit in setBits(bytes)) {
            val name = when {
                table == Table.BANDS -> "B$bit"
                table.backwards -> table.names?.get(33 - bit) ?: table.unknown
                else -> table.names?.get(bit + table.offset) ?: table.unknown
            }
            if (name.isNotEmpty()) lines += Line(name, if (on) Mark.ON else Mark.OFF)
        }
        // FGIs are listed from the first, which is the item's last bit.
        return if (table.backwards) lines.reversed() else lines
    }

    /** Set bits named by [names] in order (from 1); a bit past them is an unknown flag, an empty name skips it. */
    private fun named(bytes: ByteArray, on: Boolean, names: List<String>): List<Line> {
        blank(bytes)?.let { return listOf(it) }
        return setBits(bytes).mapNotNull { bit ->
            val name = if (bit <= names.size) names[bit - 1] else "Unknown flag"
            name.takeIf { it.isNotEmpty() }?.let { Line(it, if (on) Mark.ON else Mark.OFF) }
        }
    }

    /** Set bit numbers from 1, starting at the lowest bit of the first byte. */
    private fun setBits(bytes: ByteArray): List<Int> = buildList {
        for ((index, byte) in bytes.withIndex()) for (bit in 0 until 8) if ((byte.toInt() shr bit) and 1 != 0) add(index * 8 + bit + 1)
    }

    /** One flag per byte, named by [names] in order (a byte past them is an unknown field, an empty name skips it). */
    private fun flags(bytes: ByteArray, vararg names: String): List<Line> = bytes.withIndex().mapNotNull { (index, byte) ->
        val name = if (index < names.size) names[index] else "Unknown field"
        if (name.isEmpty()) return@mapNotNull null
        val mark = when (byte.toInt()) {
            -1 -> Mark.UNSET
            0 -> Mark.OFF
            1 -> Mark.ON
            else -> Mark.ODD
        }
        Line(name, mark)
    }

    private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun s16(b: ByteArray, at: Int) = u16(b, at).toShort().toInt()
    private fun onOff(value: Int) = if (value != 0) "Enable" else "Disable"

    /** ho_rxd_config: High Order Rx Diversity on/off thresholds by scheduling rate and noise. */
    private fun hoRxd(b: ByteArray) = listOf(
        Line("High Order Rx Diversity", value = onOff(u16(b, 0))),
        Line("Scheduling Rate Threshold Off -> On", value = "${u16(b, 4)}"),
        Line("Scheduling Rate Threshold On -> Off", value = "${u16(b, 6)}"),
        Line("Noise Threshold Off -> On", value = "${s16(b, 8)} dB"),
        Line("Noise Threshold On -> Off", value = "${s16(b, 10)} dB"),
    )

    /** ho_rxd_config_sp, ho_rxd_mimo_config_sp: the same with two noise and two or three rate thresholds. */
    private fun hoRxdSp(b: ByteArray) = buildList {
        add(Line("High Order Rx Diversity", value = onOff(u16(b, 0))))
        add(Line("Noise Threshold 1 Off -> On", value = "${s16(b, 4)} dB"))
        add(Line("Noise Threshold 1 On -> Off", value = "${s16(b, 6)} dB"))
        add(Line("Noise Threshold 2 Off -> On", value = "${s16(b, 8)} dB"))
        add(Line("Noise Threshold 2 On -> Off", value = "${s16(b, 10)} dB"))
        if (b.size >= 20) {
            add(Line("Scheduling Rate 1 Off -> On", value = "${u16(b, 12)}"))
            add(Line("Scheduling Rate 1 On -> Off", value = "${u16(b, 14)}"))
            add(Line("Scheduling Rate 2 Off -> On", value = "${u16(b, 16)}"))
            add(Line("Scheduling Rate 2 On -> Off", value = "${u16(b, 18)}"))
        }
        if (b.size >= 24) {
            add(Line("Scheduling Rate 3 Off -> On", value = "${u16(b, 20)}"))
            add(Line("Scheduling Rate 3 On -> Off", value = "${u16(b, 22)}"))
        }
    }

    /** lte_connection_ctrl_params. */
    private fun connectionControl(b: ByteArray) = listOf(
        Line("RRC Threshold", value = "${b[1].toInt() and 0xFF}"),
        Line("RRC Timer Value", value = "${b[2].toInt() and 0xFF} s"),
        Line("Conn Control Wait Time", value = "${u16(b, 4)} ms"),
        Line("Max Time Difference", value = "${u16(b, 6)} ms"),
    )

    /** lte_conn_ctrl_barring_optimz_params. */
    private fun barring(b: ByteArray) = listOf(
        Line("Barring Optimize", value = onOff(b[0].toInt())),
        Line("Conn Est Latency", value = "${b[1].toInt() and 0xFF} ms"),
    )

    /** Override of the minimum cell receive level: the byte × −2 dBm. */
    private fun rxLevMin(b: ByteArray, name: String) = listOf(Line(name, value = "${b[0] * -2} dBm"))

    /** Override of the maximum UE transmit power: the signed byte in dBm. */
    private fun power(b: ByteArray, name: String) = listOf(Line(name, value = "${b[0].toInt()} dBm"))

    /** Raw bytes, eight per line. */
    private fun hex(b: ByteArray) = b.toList().chunked(8).map { row -> Line(row.joinToString(" ") { "%02x".format(it) }) }
}
