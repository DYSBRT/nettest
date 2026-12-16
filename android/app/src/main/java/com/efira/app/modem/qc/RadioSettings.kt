package com.efira.app.modem.qc

/** A setting's state: the modem's default (its file absent), forced on, or forced off. */
enum class RadioChoice { DEFAULT, ON, OFF }

/** A QMI NAS request that applies a setting at once (QualcommSource.nasSwitch): message and TLVs. */
data class NasSwitch(val message: Int, val payload: ByteArray) {
    val hex: String get() = payload.joinToString("") { "%02x".format(it) }
    override fun equals(other: Any?) = other is NasSwitch && other.message == message && other.payload.contentEquals(payload)
    override fun hashCode() = message * 31 + payload.contentHashCode()
}

/** Why a switch failed: the message, and whether the modem [refused] it (else it wasn't reached). */
class SwitchFailure(val message: String, val refused: Boolean)

/**
 * How the modem reports a setting's state: the payload-less NAS request [get], and [read] of its reply's TLVs (null if
 * they say nothing).
 */
class NasTold(val get: Int, val read: (Map<Int, ByteArray>) -> RadioChoice?)

/** How far a setting has been verified on a real modem. */
enum class RadioCheck {
    /** Seen to work (X52): at once with a live switch, else after a modem restart. */
    WORKS,
    /** Written, but the modem kept advertising the same (X52). */
    NO_EFFECT_SEEN,
    /** Not confirmed on a modem. */
    UNCHECKED,
}

/** Groups of data preference settings. */
enum class RadioGroup { LTE, NSA, NR }

/**
 * A data preference the modem keeps and reports itself over QMI NAS: the EN-DC ones, Voice over NR, NR-DC. No NV
 * item: [get] reads the state ([read] parses the reply's TLVs, null if the modem lacks the setting) and [set] switches
 * it at once, radio on, on the SIM's own client. A Snapdragon 750G applied and reported EN-DC, the second SIM's EN-DC
 * and Voice over NR this way. Dynamic spectrum sharing is left out: that modem accepted the request but kept reporting
 * the same.
 */
class ModemSwitch(
    val key: String,
    val title: String,
    val group: RadioGroup,
    val check: RadioCheck,
    val get: Int,
    val read: (Map<Int, ByteArray>) -> Boolean?,
    val set: (Boolean) -> NasSwitch,
    /** Changes the phone's capabilities, which the network learns of when the phone re-registers. */
    val reattach: Boolean = false,
    /**
     * For a switch whose request carries other switches' values (the DSDA pair): builds the request for [on] with the
     * others as reported plus the requested changes (by key). Null means [set] alone.
     */
    val setWith: ((on: Boolean, told: Map<String, Boolean>) -> NasSwitch)? = null,
)

/**
 * A data preference stored in modem NV item files (EFS), contents checked against EFS snapshots on an X52. The
 * modem reads them at start, so a change applies after a modem restart.
 *
 * [files] are the item paths for a SIM slot. [read] gives the choice the content stands for; content this setting
 * doesn't write itself is the phone's own setting ([RadioChoice.DEFAULT] where offered). [write] gives each item's new
 * content for a choice (null removes the item).
 * [live]: the QMI switch sent with it to apply the choice at once (in the low power window, see RadioControl); a
 * setting without one waits for the modem's next start.
 * [told]: where the modem reports the state itself. That reflects the switch, while the item says what applies from
 * the next start; off wins if either says it ([shown]).
 */
class RadioSetting(
    val key: String,
    val title: String,
    val check: RadioCheck,
    val choices: List<RadioChoice>,
    val files: (slot: Int) -> List<String>,
    val read: (Map<String, ByteArray?>) -> RadioChoice,
    val write: (RadioChoice, Map<String, ByteArray?>) -> Map<String, ByteArray?>,
    val live: ((RadioChoice) -> NasSwitch)? = null,
    val told: NasTold? = null,
) {
    /** The group, by the setting's radio. */
    val group: RadioGroup get() = if (key.startsWith("nr")) RadioGroup.NR else RadioGroup.LTE

    /**
     * The state from the items ([kept]) and the modem's report ([said], null if none). A setting that [waits] for the
     * modem's next start returns its value from then.
     */
    fun shown(kept: RadioChoice, said: RadioChoice?, waits: RadioChoice? = null): RadioChoice =
        waits ?: if (said == RadioChoice.OFF) said else kept

    /**
     * The items' new content for [choice]. [RadioChoice.DEFAULT] restores what the phone held before the app first
     * changed them ([before], by path, for saved items) if that reads as the phone's own (an item the phone shipped
     * with isn't removed); otherwise [write]'s content.
     */
    fun contentFor(choice: RadioChoice, items: Map<String, ByteArray?>, before: Map<String, ByteArray?>): Map<String, ByteArray?> {
        if (choice == RadioChoice.DEFAULT) {
            val own = items.mapValues { (path, held) -> if (path in before) before[path] else held }
            if (read(own) == RadioChoice.DEFAULT) return own
        }
        return write(choice, items)
    }

    /**
     * The value the setting waits for at the modem's next start after the modem refused its switch to [waiting]: that
     * value while the items still say it and the modem doesn't report it done; null once done or the items differ.
     */
    fun waits(waiting: RadioChoice?, kept: RadioChoice, said: RadioChoice?): RadioChoice? = waiting?.takeIf { kept == it && said != it }
}

object RadioSettings {
    private const val LTE_COMMON = "/nv/item_files/modem/lte/common/"
    private const val LTE_RRC = "/nv/item_files/modem/lte/rrc/efs/"
    private const val NR_RRC = "/nv/item_files/modem/nr5g/RRC/"

    /** The second SIM's copy of a per-SIM item. */
    private fun sim(slot: Int) = if (slot == 0) "" else "_Subscription01"

    /** An item that turns a feature off when its first byte is 1; removed to turn it back on (ca_disable). */
    private fun offSwitch(key: String, title: String, path: String, check: RadioCheck, told: NasTold? = null, live: ((RadioChoice) -> NasSwitch)?) = RadioSetting(
        key, title, check, listOf(RadioChoice.ON, RadioChoice.OFF),
        files = { listOf(path) },
        read = { items -> val v = items[path]; if (v == null || v.isEmpty() || v[0].toInt() == 0) RadioChoice.ON else RadioChoice.OFF },
        write = { choice, _ -> mapOf(path to if (choice == RadioChoice.OFF) byteArrayOf(1) else null) },
        live = live,
        told = told,
    )

    /** A one-byte TLV, as the switches use. */
    private fun tlv8(type: Int, value: Int) = byteArrayOf(type.toByte(), 1, 0, value.toByte())

    /** A 32-bit little-endian TLV. */
    private fun tlv32(type: Int, value: Int) = byteArrayOf(type.toByte(), 4, 0, value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())

    /** Whether a TLV's first byte (or any byte, for a number) is non-zero; null if the TLV is absent. */
    private fun flag(tlvs: Map<Int, ByteArray>, type: Int): Boolean? = tlvs[type]?.takeIf { it.isNotEmpty() }?.any { it.toInt() != 0 }

    /**
     * LTE UL CA and DL 256-QAM / 1024-QAM share one switch, the LTE UE category the modem is held to (NAS 0x00B0
     * TLV 0x10, sent in the low power window like LTE CA's): 9 with neither, 10 with UL CA only, 11 with DL 256-QAM
     * only, 0 for no limit. The modem doesn't report it.
     */
    fun lteCategory(uplinkCa: Boolean, dl256: Boolean): NasSwitch =
        NasSwitch(0x00B0, tlv32(0x10, if (uplinkCa && dl256) 0 else if (uplinkCa) 10 else if (dl256) 11 else 9))

    /**
     * Dual connectivity suppressed or not while both SIMs are active (DSDA): EN-DC ([endc]) and NR-DC ([nrdc]) in one
     * request, NAS 0x0138 with TLV 0x10 and 0x11 each 1 for suppressed (off), 0x12 and 0x13 always 1 (meaning
     * unknown). Reported by 0x0139: TLV 0x10 and 0x11, non-zero = suppressed. The X52 (dual SIM dual
     * standby) rejects both requests (QMI error 71); untested on a modem that supports them.
     */
    fun dsdaMute(endc: Boolean, nrdc: Boolean): NasSwitch =
        NasSwitch(0x0138, tlv8(0x10, if (endc) 0 else 1) + tlv8(0x11, if (nrdc) 0 else 1) + tlv8(0x12, 1) + tlv8(0x13, 1))

    /** Modem-kept settings, in display order. */
    val switches: List<ModemSwitch> = listOf(
        // NAS 0x00E7: TLV 0x01 on/off, TLV 0x10 always 1; reported by 0x00E8 TLV 0x10.
        ModemSwitch(
            "endc", "LTE+NR (EN-DC)", RadioGroup.NSA, RadioCheck.WORKS, get = 0x00E8, read = { flag(it, 0x10) },
            set = { on -> NasSwitch(0x00E7, tlv8(0x01, if (on) 1 else 0) + tlv8(0x10, 1)) }, reattach = true,
        ),
        // NAS 0x0118 TLV 0x01 (EN-DC on the non-data SIM, nDDS); reported by 0x0119 TLV 0x10.
        ModemSwitch(
            "endc_other_sim", "EN-DC on the SIM without data", RadioGroup.NSA, RadioCheck.WORKS, get = 0x0119, read = { flag(it, 0x10) },
            set = { on -> NasSwitch(0x0118, tlv8(0x01, if (on) 1 else 0)) },
        ),
        // NAS 0x0138 TLV 0x10: EN-DC while both SIMs are active (DSDA).
        ModemSwitch(
            "endc_dsda", "EN-DC with both SIMs active (DSDA)", RadioGroup.NSA, RadioCheck.UNCHECKED, get = 0x0139, read = { tlvs -> flag(tlvs, 0x10)?.not() },
            set = { on -> dsdaMute(endc = on, nrdc = true) }, setWith = { on, told -> dsdaMute(endc = on, nrdc = told["nrdc_dsda"] ?: true) },
        ),
        // NAS 0x0118 TLV 0x37; reported in the system selection preference, TLV 0x2F.
        ModemSwitch(
            "nr_dc", "NR+NR (NR-DC)", RadioGroup.NR, RadioCheck.UNCHECKED, get = 0x0034, read = { flag(it, 0x2F) },
            set = { on -> NasSwitch(0x0118, tlv32(0x37, if (on) 1 else 0)) }, reattach = true,
        ),
        // NAS 0x0138 TLV 0x11: NR-DC while both SIMs are active.
        ModemSwitch(
            "nrdc_dsda", "NR-DC with both SIMs active (DSDA)", RadioGroup.NR, RadioCheck.UNCHECKED, get = 0x0139, read = { tlvs -> flag(tlvs, 0x11)?.not() },
            set = { on -> dsdaMute(endc = true, nrdc = on) }, setWith = { on, told -> dsdaMute(endc = told["endc_dsda"] ?: true, nrdc = on) },
        ),
        // NAS 0x010B TLV 0x01; reported by 0x010C TLV 0x10.
        ModemSwitch(
            "vonr", "Voice over NR (VoNR)", RadioGroup.NR, RadioCheck.WORKS, get = 0x010C, read = { flag(it, 0x10) },
            set = { on -> NasSwitch(0x010B, tlv32(0x01, if (on) 1 else 0)) },
        ),
    )

    /** A three-byte item [x, x, 0], x = [onValue] for on (cap_disable_ul_256qam, cap_control_dl_256qam). */
    private fun pairItem(key: String, title: String, path: String, onValue: Int, check: RadioCheck) = RadioSetting(
        key, title, check, listOf(RadioChoice.DEFAULT, RadioChoice.ON, RadioChoice.OFF),
        files = { listOf(path) },
        read = { items ->
            val v = items[path]
            when {
                v == null || v.isEmpty() -> RadioChoice.DEFAULT
                (v[0].toInt() and 0xFF) == onValue -> RadioChoice.ON
                else -> RadioChoice.OFF
            }
        },
        write = { choice, _ ->
            val x = if (choice == RadioChoice.ON) onValue else 1 - onValue
            mapOf(path to if (choice == RadioChoice.DEFAULT) null else byteArrayOf(x.toByte(), x.toByte(), 0))
        },
    )

    /**
     * LTE UL 256-QAM: three bits of byte 6 (0x70) and one of byte 18 (0x08) in the 32-byte LTE feature masks, set in
     * lte_feature_enable for on, in lte_feature_disable for off, in neither for the default. Other bits are kept.
     */
    private val lteUl256 = RadioSetting(
        "lte_ul_256qam", "LTE UL 256-QAM", RadioCheck.UNCHECKED, listOf(RadioChoice.DEFAULT, RadioChoice.ON, RadioChoice.OFF),
        files = { slot -> listOf(LTE_RRC + "lte_feature_enable" + sim(slot), LTE_RRC + "lte_feature_disable" + sim(slot)) },
        read = { items ->
            val (enable, disable) = items.values.toList().let { it.getOrNull(0) to it.getOrNull(1) }
            when {
                hasBits(enable) -> RadioChoice.ON
                hasBits(disable) -> RadioChoice.OFF
                else -> RadioChoice.DEFAULT
            }
        },
        write = { choice, items ->
            val (enablePath, disablePath) = items.keys.toList().let { it[0] to it[1] }
            mapOf(
                enablePath to bits(items[enablePath], set = choice == RadioChoice.ON),
                disablePath to bits(items[disablePath], set = choice == RadioChoice.OFF),
            )
        },
    )

    private fun hasBits(mask: ByteArray?): Boolean =
        mask != null && mask.size >= 32 && ((mask[6].toInt() and 0x70) == 0x70 || (mask[18].toInt() and 0x08) != 0)

    /** The mask with the 256-QAM bits set or cleared; a missing mask is created (32 zeros) only to set them. */
    private fun bits(mask: ByteArray?, set: Boolean): ByteArray? {
        if (mask == null && !set) return null
        val out = (mask?.takeIf { it.size >= 32 } ?: ByteArray(32)).copyOf()
        if (set) {
            out[6] = (out[6].toInt() or 0x70).toByte()
            out[18] = (out[18].toInt() or 0x08).toByte()
        } else {
            out[6] = (out[6].toInt() and 0x70.inv()).toByte()
            out[18] = (out[18].toInt() and 0x08.inv()).toByte()
        }
        return out
    }

    /**
     * NR MIMO: one item [1, UL limited, DL limited, 0] for both directions, removed when neither is limited. Without
     * the item both are on: everything starts on and the item only restricts.
     */
    private fun nrMimo(key: String, title: String, uplink: Boolean) = RadioSetting(
        key, title, RadioCheck.UNCHECKED, listOf(RadioChoice.ON, RadioChoice.OFF),
        // Only the uplink has a live switch: NAS 0x014B, 1 = UL MIMO off.
        live = if (uplink) { choice -> NasSwitch(0x014B, tlv8(0x01, if (choice == RadioChoice.ON) 0 else 1)) } else null,
        // Only the uplink is reported: 0x014C TLV 0x10, non-zero = off.
        told = if (uplink) NasTold(0x014C) { tlvs -> flag(tlvs, 0x10)?.let { off -> if (off) RadioChoice.OFF else RadioChoice.ON } } else null,
        files = { listOf(NR_RRC + "cap_limit_rf_mimo") },
        read = { items ->
            val v = items.values.firstOrNull()
            val (ul, dl) = mimo(v)
            if ((if (uplink) ul else dl)) RadioChoice.ON else RadioChoice.OFF
        },
        write = { choice, items ->
            val path = items.keys.first()
            var (ul, dl) = mimo(items[path])
            if (uplink) ul = choice == RadioChoice.ON else dl = choice == RadioChoice.ON
            mapOf(path to if (ul && dl) null else byteArrayOf(1, if (ul) 0 else 1, if (dl) 0 else 1, 0))
        },
    )

    /** Whether UL and DL MIMO are on per the item (absent: both). */
    private fun mimo(v: ByteArray?): Pair<Boolean, Boolean> =
        if (v == null || v.size < 3 || v[0].toInt() == 0) true to true else (v[1].toInt() == 0) to (v[2].toInt() == 0)

    /**
     * The same item's other form, a per-band table: [0, 0, 0, band count], then each band's number (2 bytes) and its
     * max UL and DL layers (0: no limit); 44 bytes, room for ten bands, zero-padded. [limits] are a setting's bands
     * with their two limits; it is off while the table holds all of them so. Turning it off adds them (alone if they
     * don't fit beside the existing rows), turning it on removes them, and the item goes with its last band. The item
     * has one form or the other: the table drops the all-band limits (NR UL / DL MIMO above read as on again), and
     * those drop the table.
     */
    private fun bandLimit(key: String, title: String, limits: List<Triple<Int, Int, Int>>) = RadioSetting(
        key, title, RadioCheck.UNCHECKED, listOf(RadioChoice.ON, RadioChoice.OFF),
        files = { listOf(NR_RRC + "cap_limit_rf_mimo") },
        read = { items -> if (limits.all { it in table(items.values.firstOrNull()) }) RadioChoice.OFF else RadioChoice.ON },
        write = { choice, items ->
            val path = items.keys.first()
            val others = table(items[path]).filter { held -> limits.none { it.first == held.first } }
            val rows = if (choice == RadioChoice.ON) others else if (others.size + limits.size <= TABLE_BANDS) others + limits else limits
            mapOf(path to if (rows.isEmpty()) null else ByteArray(4 + 4 * TABLE_BANDS).also { out ->
                out[3] = rows.size.toByte()
                rows.forEachIndexed { index, (band, ul, dl) ->
                    out[4 + 4 * index] = band.toByte()
                    out[5 + 4 * index] = (band shr 8).toByte()
                    out[6 + 4 * index] = ul.toByte()
                    out[7 + 4 * index] = dl.toByte()
                }
            })
        },
    )

    private const val TABLE_BANDS = 10

    /** The item's table bands with their limits; none if the item is absent or holds the all-band limits. */
    private fun table(v: ByteArray?): List<Triple<Int, Int, Int>> {
        if (v == null || v.size < 4 || v[0].toInt() != 0) return emptyList()
        val count = minOf(v[3].toInt() and 0xFF, (v.size - 4) / 4)
        return (0 until count).map { index ->
            val at = 4 + 4 * index
            Triple((v[at].toInt() and 0xFF) or ((v[at + 1].toInt() and 0xFF) shl 8), v[at + 2].toInt() and 0xFF, v[at + 3].toInt() and 0xFF)
        }
    }

    /**
     * A capability the modem advertises unless items remove it: [off] maps each item name under the NR RRC folder to
     * the content that does (each SIM has its own copy). Off means all of them hold it; anything else is the default
     * (no item, or items the phone shipped with: an X52 holds cap_dss_control as 01 00 00 00). A modem may hold a
     * longer item than written here: trailing zeros are the same content, and an existing item keeps its length when
     * switched off.
     */
    private fun capability(key: String, title: String, vararg off: Pair<String, ByteArray>) = RadioSetting(
        key, title, RadioCheck.UNCHECKED, listOf(RadioChoice.DEFAULT, RadioChoice.OFF),
        files = { slot -> off.map { NR_RRC + it.first + sim(slot) } },
        read = { items ->
            val held = items.values.toList()
            if (held.indices.all { index -> held[index]?.let { it.size >= off[index].second.size && it.contentEquals(off[index].second.copyOf(it.size)) } == true }) RadioChoice.OFF
            else RadioChoice.DEFAULT
        },
        write = { choice, items ->
            items.entries.mapIndexed { index, (path, held) ->
                path to off[index].second.takeIf { choice == RadioChoice.OFF }?.let { it.copyOf(maxOf(it.size, held?.size ?: 0)) }
            }.toMap()
        },
    )

    private fun zeros(count: Int) = ByteArray(count)

    /**
     * NR DL 1024-QAM on TDD bands: byte 29 of the 32-byte per-band feature map, zero for off; any other value (all
     * ones, or the phone's own bits) is the default. Other bytes are kept; a missing map is created as all ones
     * (everything on) only to switch this off.
     */
    private val nr1024Tdd = RadioSetting(
        "nr_dl_1024qam_tdd", "NR DL 1024-QAM (TDD)", RadioCheck.UNCHECKED, listOf(RadioChoice.DEFAULT, RadioChoice.OFF),
        files = { slot -> listOf(NR_RRC + "cap_feature_band_nr_v2" + sim(slot)) },
        read = { items ->
            val v = items.values.firstOrNull()
            if (v != null && v.size > QAM1024_TDD && v[QAM1024_TDD].toInt() == 0) RadioChoice.OFF else RadioChoice.DEFAULT
        },
        write = { choice, items ->
            val path = items.keys.first()
            val held = items[path]
            mapOf(path to if (held == null && choice == RadioChoice.DEFAULT) null else (held?.takeIf { it.size > QAM1024_TDD } ?: ByteArray(32) { 0xFF.toByte() }).copyOf().also {
                it[QAM1024_TDD] = (if (choice == RadioChoice.OFF) 0 else 0xFF).toByte()
            })
        },
    )

    private const val QAM1024_TDD = 29

    /**
     * LTE receive chains: the rx_select item, a mask of RX0…RX3 read at modem start; no item, or a mask other than
     * these two, is the default.
     *
     * Checked on an X52 by counting tuned chains under traffic with NAS 0x005A (Get Tx/Rx Info): 0x03
     * plus a modem restart left RX0 and RX1; removing the item and restarting brought back all four. 0x0F is that
     * modem's default (four on B3).
     *
     * An alternative, sent between an LTE+NR detach and attach: QMI NAS 0x0059 {LTE, RX0/RX1 mask} and DIAG 4B 55 0E
     * {RX2, RX3} / 4B 55 12 {mask | 0x40}. On the X52 none changed the chains (0x0059 accepted, 0E unanswered, 12
     * accepted), and 4B 55 12 sent while LTE was connected crashed the modem ("lte_ml1_rfmgr.c:1381: Assert
     * !lte_ml1_mgr_in_connected_mode(instance)"). Use it, only while detached, if a modem ignores rx_select.
     */
    private val lteRx = RadioSetting(
        "lte_rx", "LTE RX chains (4)", RadioCheck.WORKS, listOf(RadioChoice.DEFAULT, RadioChoice.ON, RadioChoice.OFF),
        files = { listOf("/nv/item_files/modem/lte/ML1/rx_select") },
        read = { items ->
            val v = items.values.firstOrNull()
            when {
                v == null || v.isEmpty() -> RadioChoice.DEFAULT
                (v[0].toInt() and 0x0F) == 0x0F -> RadioChoice.ON
                (v[0].toInt() and 0x0F) == 0x03 -> RadioChoice.OFF
                else -> RadioChoice.DEFAULT
            }
        },
        // On: all four chains; off: two (RX0, RX1).
        write = { choice, items -> mapOf(items.keys.first() to when (choice) { RadioChoice.DEFAULT -> null; RadioChoice.ON -> byteArrayOf(0x0F); RadioChoice.OFF -> byteArrayOf(0x03) }) },
    )

    val all: List<RadioSetting> = listOf(
        // NAS 0x00B0 TLV 0x11: 1 = LTE CA off (verified: CA drops and returns under load, no reboot).
        offSwitch("lte_ca", "LTE CA", LTE_COMMON + "ca_disable", RadioCheck.WORKS) { choice -> NasSwitch(0x00B0, tlv8(0x11, if (choice == RadioChoice.OFF) 1 else 0)) },
        // NAS 0x0158 TLV 0x01: 1 = NR CA on; reported by 0x0159 TLV 0x10.
        offSwitch(
            "nr_ca", "NR CA", NR_RRC + "cap_nrca_downgrade_1cc", RadioCheck.UNCHECKED,
            told = NasTold(0x0159) { tlvs -> flag(tlvs, 0x10)?.let { on -> if (on) RadioChoice.ON else RadioChoice.OFF } },
        ) { choice -> NasSwitch(0x0158, tlv8(0x01, if (choice == RadioChoice.OFF) 0 else 1)) },
        lteUl256,
        pairItem("nr_ul_256qam", "NR UL 256-QAM", NR_RRC + "cap_disable_ul_256qam", onValue = 0, check = RadioCheck.NO_EFFECT_SEEN),
        pairItem("nr_dl_256qam", "NR DL 256-QAM", NR_RRC + "cap_control_dl_256qam", onValue = 1, check = RadioCheck.UNCHECKED),
        nrMimo("nr_ul_mimo", "NR UL MIMO", uplink = true),
        nrMimo("nr_dl_mimo", "NR DL MIMO", uplink = false),
        lteRx,
        // The items below are untested on a modem.
        capability(
            "nr_ul_ca", "NR UL CA",
            "cap_control_nrca_2x_f_plus_t_band_combos" to byteArrayOf(0), "cap_control_nrca_3x_f_plus_t_band_combos" to byteArrayOf(1, 1, 1, 1, 0, 0),
            "cap_control_nrca_4x_f_plus_t_band_combos" to byteArrayOf(0, 1, 1), "cap_control_nrca_4x_f_plus_t_band_combos_v2" to byteArrayOf(0, 1, 1, 0, 1, 1),
            "cap_control_nrca_f_plus_f_ulca_band_combos" to zeros(2),
        ),
        capability("nr_ul_mimo_fdd", "NR UL MIMO on FDD bands", "cap_control_fdd_ul_mimo" to zeros(2)),
        // One UL layer on the TDD bands; two DL layers on the low ones.
        bandLimit("nr_ul_mimo_tdd", "NR UL MIMO on TDD bands", listOf(38, 40, 41, 48, 77, 78, 79, 104).map { Triple(it, 1, 0) }),
        bandLimit("nr_4rx_low", "NR 4 Rx on low bands", listOf(8, 20, 26, 28, 71).map { Triple(it, 0, 2) }),
        nr1024Tdd,
        capability(
            "nr_ul_tx_switch", "NR UL Tx switching (Rel-16)",
            "cap_control_nrca_xf_plus_yt_swul_band_combos_v2" to zeros(17), "cap_swul_type_control" to zeros(3), "cap_swul_control" to zeros(1),
            "cap_swul_3x_control" to zeros(1), "cap_swul_4x_control" to zeros(1), "cap_swul_5x_control" to zeros(1),
        ),
        capability("nr_ul_tx_switch_r17", "NR UL Tx switching (Rel-17, 2Tx-2Tx)", "cap_control_nrca_xf_plus_yt_swul_r17_band_combos_v2" to zeros(24)),
        capability("nr_nsa_ca_tf", "EN-DC NR CA: TDD + FDD", "cap_control_mrdc_f_plus_t_band_combos" to zeros(1), "cap_control_t_plus_f_band_combos" to byteArrayOf(7)),
        capability("nr_nsa_ca_ff", "EN-DC NR CA: FDD + FDD", "cap_control_mrdc_2x_f_plus_f_band_combos" to zeros(1)),
        capability("nr_nsa_ca_tt", "EN-DC NR CA: TDD + TDD", "cap_control_mrdc_t_plus_t_band_combos" to zeros(3), "cap_control_nr_t_plus_t_band_combos" to zeros(2)),
        capability("nr_segmentation", "NR capability segmentation", "cap_msg_segmentation" to zeros(1)),
        capability("nr_dss", "NR DSS", "cap_dss_control" to zeros(2)),
    )
}

/**
 * The LTE CA combinations filter: the LTE CA combinations the modem may report to one network, as text. Typed form:
 * a combination's bands separated by spaces, each as number, DL class, layers and, if it carries uplink, UL class
 * ("7c4c 3c4 1a4"); combinations separated by ";", each optionally followed by bandwidth combination sets ("0"…"7",
 * "m3", "m7"). Converted to the modem's own text ("7C4C-3C4-1A4-mAll;"), which the modem stores and reports back.
 */
object CaFilter {
    private val BAND = Regex("\\d{1,3}[A-Za-z]\\d?[A-Za-z]?")
    private val SETS = Regex("(?i)mall|m?[0-7]")

    /** The modem's text for the typed text; null if any part isn't a combination. */
    fun toModem(text: String): String? {
        val out = StringBuilder()
        for (line in text.split(';', '\n')) {
            val parts = line.trim().split(Regex("[\\s-]+")).filter { it.isNotEmpty() }
            if (parts.isEmpty()) continue
            val sets = parts.last().takeIf { parts.size > 1 && SETS.matches(it) }
            val bands = if (sets == null) parts else parts.dropLast(1)
            if (bands.any { !BAND.matches(it) }) return null
            out.append(bands.joinToString("-") { it.uppercase() }).append('-')
            out.append(if (sets == null || sets.equals("mall", ignoreCase = true)) "mAll" else sets.lowercase()).append(';')
        }
        return out.toString()
    }

    /** The modem's text in typed form: "7c4c 3c4 1a4; 3a4a 1a4 0". */
    fun toText(modem: String): String =
        modem.split(';').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("; ") { it.removeSuffix("-mAll").lowercase().replace('-', ' ') }
}

/**
 * Settings whose live switch the modem refused while their items were written ([RadioSetting.waits]), by key: the
 * choice and its items. An SM8550 refuses NR UL MIMO on (INVALID_OPERATION) until restarted and
 * reports it off meanwhile. Valid for phone boot [boot]; the app's own modem restart clears it.
 */
class RadioWaiting(val boot: Int, val settings: Map<String, Entry> = emptyMap()) {
    class Entry(val choice: RadioChoice, val files: List<String>)

    fun toJson(): String = org.json.JSONObject().put("boot", boot).put("settings", org.json.JSONObject().apply {
        for ((key, entry) in settings) put(key, org.json.JSONObject().put("choice", entry.choice.name).put("files", org.json.JSONArray(entry.files)))
    }).toString()

    companion object {
        /** The entries saved for this [boot]; empty if saved for another or unreadable. */
        fun fromJson(text: String?, boot: Int): RadioWaiting {
            val json = text?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }?.takeIf { it.optInt("boot", -1) == boot } ?: return RadioWaiting(boot)
            val list = json.optJSONObject("settings") ?: return RadioWaiting(boot)
            val settings = LinkedHashMap<String, Entry>()
            for (key in list.keys()) {
                val entry = list.optJSONObject(key) ?: continue
                val choice = RadioChoice.entries.firstOrNull { it.name == entry.optString("choice") } ?: continue
                val files = entry.optJSONArray("files")?.let { array -> (0 until array.length()).map { array.optString(it) } } ?: continue
                settings[key] = Entry(choice, files)
            }
            return RadioWaiting(boot, settings)
        }
    }
}

/**
 * Item contents before the app first changed them, for undo: by path, null where there was none; and the modem's
 * reported state of the settings it reports itself ([told], by key).
 */
class RadioBackup(val items: Map<String, Saved>, val told: Map<String, RadioChoice> = emptyMap()) {
    /** An item's old content, and whether it was an item file (EFS type 15) or a regular one. */
    class Saved(val content: ByteArray?, val item: Boolean)

    val empty: Boolean get() = items.isEmpty() && told.isEmpty()

    fun toJson(): String = org.json.JSONObject().apply {
        for ((path, saved) in items) {
            put(path, org.json.JSONObject().put("hex", saved.content?.joinToString("") { "%02x".format(it) } ?: org.json.JSONObject.NULL).put("item", saved.item))
        }
        // A list, not an object: older app versions read every object as an item.
        if (told.isNotEmpty()) put(TOLD, org.json.JSONArray(told.map { (key, choice) -> "$key=${choice.name}" }))
    }.toString()

    companion object {
        private const val TOLD = "told"

        fun fromJson(text: String): RadioBackup {
            val json = org.json.JSONObject(text)
            val items = LinkedHashMap<String, Saved>()
            for (path in json.keys()) {
                val entry = json.optJSONObject(path) ?: continue
                val hex = if (entry.isNull("hex")) null else entry.optString("hex")
                items[path] = Saved(hex?.let(::hexToBytes), entry.optBoolean("item", true))
            }
            val told = LinkedHashMap<String, RadioChoice>()
            val list = json.optJSONArray(TOLD)
            for (index in 0 until (list?.length() ?: 0)) {
                val (key, name) = list!!.optString(index).split('=', limit = 2).takeIf { it.size == 2 } ?: continue
                told[key] = RadioChoice.entries.firstOrNull { it.name == name } ?: continue
            }
            return RadioBackup(items, told)
        }
    }
}
