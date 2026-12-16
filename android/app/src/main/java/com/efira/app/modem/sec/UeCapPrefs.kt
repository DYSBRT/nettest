package com.efira.app.modem.sec

import com.efira.app.modem.sec.UeCapWire.bytes
import com.efira.app.modem.sec.UeCapWire.number
import java.io.ByteArrayOutputStream

/**
 * Data preferences for a Pixel's Shannon modem: NR and LTE capabilities removed from the combination files the modem
 * builds its UE capability from ([UeCapConfig]), the subset of the Qualcomm ones (qc/RadioSettings) this modem can
 * support. Its NV has no switch for them: `!NR_SUB6RF.AS.UL_MIMO_SUPPORT` = 0 for every band leaves the capability
 * unchanged, while the file rewritten for one uplink layer makes the modem report one layer per carrier (Telekom.de n1
 * goes from rank 2 to 1: maxRank 1, one SRS port).
 *
 * [apply] returns the file without what the disabled preferences remove; [present] says which ones a file has (one the
 * phone's own file lacks is not offered).
 * - LTE CA: drops every multi-carrier combination (the file has nothing else, so it ends up empty).
 * - LTE UL CA: drops combinations with uplink on more than one carrier.
 * - LTE DL MIMO in CA: two downlink layers instead of four on every band of every combination. Only in CA: the modem
 *   reports four layers on a single carrier by itself.
 * - NR CA: drops combinations with more than one NR downlink carrier (SA, and the NR part of EN-DC).
 * - NR UL CA: drops combinations with uplink on more than one NR carrier (EN-DC's LTE uplink beside one NR one stays).
 * - NR UL MIMO: one layer in every per-carrier uplink feature set and every NR band's uplink layers.
 * - NR DL MIMO: two layers in every per-carrier downlink feature set.
 * A group left without combinations goes, as with the editor's removals ([UeCapEdit.compose]); everything else stays
 * byte for byte. A file that doesn't parse is returned unchanged.
 *
 * Verified on an Exynos 5400 (vodafone.de SA, Telekom.de and vodafone.de LTE): the capability has only single-carrier
 * combinations, one layer up and two down, and the network adds no SCell and sets maxRank 1. The Qualcomm 256-QAM
 * preferences are not here: with 64QAM feature sets in both directions the network keeps its qam256 MCS tables, since
 * it goes by the capability's pdsch-256QAM-FR1 and pusch-256QAM, which the modem doesn't take from this file.
 */
object UeCapPrefs {
    /** A preference, in qc/RadioSettings order; [key] is what the module stores; [lte]: changes the LTE CA file. */
    enum class Pref(val key: String, val title: String, val lte: Boolean = false) {
        LTE_CA("lte_ca", "LTE CA", lte = true),
        LTE_UL_CA("lte_ul_ca", "LTE UL CA", lte = true),
        LTE_DL_MIMO_CA("lte_dl_mimo_ca", "LTE DL MIMO in CA", lte = true),
        NR_CA("nr_ca", "NR CA"),
        NR_UL_MIMO("nr_ul_mimo", "NR UL MIMO"),
        NR_DL_MIMO("nr_dl_mimo", "NR DL MIMO"),
        NR_UL_CA("nr_ul_ca", "NR UL CA"),
    }

    /** True if [name] is an LTE CA file (`lte_<n>.binarypb`), which the LTE preferences change. */
    fun lteFile(name: String): Boolean = UeCapConfig.carrierOf(name) == "lte"

    // File fields (UeCapConfig): groups, per-carrier downlink and uplink feature sets; a group's combinations; a
    // combination's bands; a band's number (NR + 10000), uplink class, NR uplink layers, feature set ids down and up;
    // a feature set's MIMO (down 1 = two layers, 2 four, 3 eight; up 1 one, 2 two).
    private const val GROUP = 3
    private const val DL_SET = 6
    private const val UL_SET = 7
    private const val COMBO = 2
    private const val BAND = 1
    private const val NUMBER = 1
    private const val UL_CLASS = 3
    private const val UL_LAYERS = 5
    private const val DL_IDS = 6
    private const val UL_IDS = 7
    private const val MIMO = 2
    private const val NR = 10000L

    /** The stored form of the disabled preferences: their keys, one per line. */
    fun keys(off: Set<Pref>): String = Pref.entries.filter { it in off }.joinToString("\n") { it.key }

    fun parse(text: String): Set<Pref> = text.lines().mapNotNull { line -> Pref.entries.firstOrNull { it.key == line.trim() } }.toSet()

    /** Which preferences [file] (an LTE CA file when [lte]) has; empty if it doesn't parse. */
    fun present(file: ByteArray, lte: Boolean = false): Set<Pref> = if (lte) ltePresent(file) else runCatching {
        val out = HashSet<Pref>()
        for (top in UeCapWire.fields(file)) {
            if (top.wire != 2) continue
            when (top.field) {
                DL_SET -> if ((varints(file, top)[MIMO] ?: 0L) > 1) out += Pref.NR_DL_MIMO
                UL_SET -> if ((varints(file, top)[MIMO] ?: 0L) > 1) out += Pref.NR_UL_MIMO
                GROUP -> for (combo in UeCapWire.fields(file, top.from, top.to)) {
                    if (combo.field != COMBO || combo.wire != 2) continue
                    val nr = carriers(file, combo)
                    if (nr.down > 1) out += Pref.NR_CA
                    if (nr.up > 1) out += Pref.NR_UL_CA
                    if (nr.layers > 1) out += Pref.NR_UL_MIMO
                }
            }
        }
        out
    }.getOrDefault(emptySet())

    /** [file] (an LTE CA file when [lte]) without what the preferences in [off] of its kind remove. */
    fun apply(file: ByteArray, off: Set<Pref>, lte: Boolean = false): ByteArray {
        if (off.none { it.lte == lte }) return file
        if (lte) return runCatching { lteApply(file, off) }.getOrDefault(file)
        return runCatching {
            val out = ByteArrayOutputStream(file.size)
            for (top in UeCapWire.fields(file)) {
                val changed = when {
                    top.wire != 2 -> null
                    top.field == DL_SET -> if (Pref.NR_DL_MIMO in off) oneMimo(file, top) else null
                    top.field == UL_SET -> if (Pref.NR_UL_MIMO in off) oneMimo(file, top) else null
                    top.field == GROUP -> group(file, top, off) ?: continue
                    else -> null
                }
                if (changed == null || changed.contentEquals(top.payload(file))) top.copy(file, out) else out.bytes(top.field, changed)
            }
            out.toByteArray()
        }.getOrDefault(file)
    }

    // --- LTE: version (1), combinations (2: bands (1: number, 2 down, 3 up; the class one bit of bits 8–15, 0x80 = A,
    // the layers in bits 0–3: down 0 two, 1 four), sets and carriers), the file's number (3).
    private const val LTE_COMBO = 2

    private fun ltePresent(file: ByteArray): Set<Pref> = runCatching {
        val out = HashSet<Pref>()
        for (combo in UeCapWire.fields(file)) {
            if (combo.field != LTE_COMBO || combo.wire != 2) continue
            val lte = lteCarriers(file, combo)
            if (lte.down > 1) out += Pref.LTE_CA
            if (lte.up > 1) out += Pref.LTE_UL_CA
            if (lte.fourLayers) out += Pref.LTE_DL_MIMO_CA
        }
        out
    }.getOrDefault(emptySet())

    private fun lteApply(file: ByteArray, off: Set<Pref>): ByteArray {
        val out = ByteArrayOutputStream(file.size)
        for (top in UeCapWire.fields(file)) {
            if (top.field != LTE_COMBO || top.wire != 2) {
                top.copy(file, out)
                continue
            }
            val lte = lteCarriers(file, top)
            if ((Pref.LTE_CA in off && lte.down > 1) || (Pref.LTE_UL_CA in off && lte.up > 1)) continue
            if (Pref.LTE_DL_MIMO_CA in off && lte.fourLayers) out.bytes(LTE_COMBO, twoLayersDown(file, top)) else top.copy(file, out)
        }
        return out.toByteArray()
    }

    /** An LTE combination: its carriers down and up, and whether any band has four downlink layers. */
    private class LteCarriers(val down: Int, val up: Int, val fourLayers: Boolean)

    private fun lteCarriers(file: ByteArray, combo: UeCapWire.Field): LteCarriers {
        var down = 0
        var up = 0
        var four = false
        for (band in UeCapWire.fields(file, combo.from, combo.to)) {
            if (band.field != BAND || band.wire != 2) continue
            val fields = UeCapWire.fields(file, band.from, band.to).filter { it.wire == 0 }
            val dl = fields.firstOrNull { it.field == 2 }?.value ?: 0L
            down += lteClassCarriers(dl)
            up += lteClassCarriers(fields.firstOrNull { it.field == 3 }?.value ?: 0L)
            if (lteClassCarriers(dl) > 0 && (dl and 0xF) == 1L) four = true
        }
        return LteCarriers(down, up, four)
    }

    /** Carriers aggregated by the class in bits 8–15 (36.101 table 5.6A-1: A one, B and C two, D three…); 0 none. */
    private fun lteClassCarriers(raw: Long): Int {
        val bits = ((raw shr 8) and 0xFF).toInt()
        if (bits == 0) return 0
        return when (val cls = Integer.numberOfLeadingZeros(bits) - 23) {
            2, 3 -> 2
            in 4..26 -> cls - 1
            else -> 1
        }
    }

    /** An LTE combination's payload with every band's downlink at two layers. */
    private fun twoLayersDown(file: ByteArray, combo: UeCapWire.Field): ByteArray = UeCapWire.message {
        for (band in UeCapWire.fields(file, combo.from, combo.to)) {
            if (band.field != BAND || band.wire != 2) {
                band.copy(file, this)
                continue
            }
            bytes(BAND, UeCapWire.message {
                for (field in UeCapWire.fields(file, band.from, band.to)) {
                    if (field.field == 2 && field.wire == 0 && (field.value and 0xF) == 1L) number(2, field.value and 0xFL.inv()) else field.copy(file, this)
                }
            })
        }
    }

    /** A combination's NR part: carriers down and up, and the most uplink layers any band names. */
    private class NrCarriers(val down: Int, val up: Int, val layers: Long)

    private fun carriers(file: ByteArray, combo: UeCapWire.Field): NrCarriers {
        var down = 0
        var up = 0
        var layers = 0L
        for (band in UeCapWire.fields(file, combo.from, combo.to)) {
            if (band.field != BAND || band.wire != 2) continue
            val fields = UeCapWire.fields(file, band.from, band.to)
            val number = fields.firstOrNull { it.field == NUMBER && it.wire == 0 }?.value ?: 0L
            if (number <= NR) continue
            val ulClass = fields.firstOrNull { it.field == UL_CLASS && it.wire == 0 }?.value ?: 0L
            val dlIds = fields.filter { it.field == DL_IDS }.sumOf { UeCapWire.numbers(file, it).size }
            val ulIds = fields.filter { it.field == UL_IDS }.sumOf { UeCapWire.numbers(file, it).size }
            // One feature set per carrier; a band naming none still counts as one.
            down += maxOf(dlIds, 1)
            if (ulClass > 0) up += maxOf(ulIds, 1)
            layers = maxOf(layers, fields.firstOrNull { it.field == UL_LAYERS && it.wire == 0 }?.value ?: 0L)
        }
        return NrCarriers(down, up, layers)
    }

    /** A group's payload minus the combinations [off] drops (null: none left), uplink layers one where asked. */
    private fun group(file: ByteArray, group: UeCapWire.Field, off: Set<Pref>): ByteArray? {
        val out = ByteArrayOutputStream(group.to - group.from)
        var had = 0
        var kept = 0
        for (inner in UeCapWire.fields(file, group.from, group.to)) {
            if (inner.field != COMBO || inner.wire != 2) {
                inner.copy(file, out)
                continue
            }
            had++
            val nr = carriers(file, inner)
            if ((Pref.NR_CA in off && nr.down > 1) || (Pref.NR_UL_CA in off && nr.up > 1)) continue
            kept++
            if (Pref.NR_UL_MIMO in off && nr.layers > 1) out.bytes(COMBO, oneLayerUp(file, inner)) else inner.copy(file, out)
        }
        return if (kept > 0 || had == 0) out.toByteArray() else null
    }

    /** A combination's payload with every NR band's uplink at one layer. */
    private fun oneLayerUp(file: ByteArray, combo: UeCapWire.Field): ByteArray = UeCapWire.message {
        for (band in UeCapWire.fields(file, combo.from, combo.to)) {
            if (band.field != BAND || band.wire != 2) {
                band.copy(file, this)
                continue
            }
            val fields = UeCapWire.fields(file, band.from, band.to)
            val number = fields.firstOrNull { it.field == NUMBER && it.wire == 0 }?.value ?: 0L
            if (number <= NR || fields.none { it.field == UL_LAYERS && it.wire == 0 && it.value > 1 }) {
                band.copy(file, this)
                continue
            }
            bytes(BAND, UeCapWire.message {
                for (field in fields) if (field.field == UL_LAYERS && field.wire == 0 && field.value > 1) number(UL_LAYERS, 1) else field.copy(file, this)
            })
        }
    }

    /** A feature set's payload with its MIMO at most 1 (two layers down, one up). */
    private fun oneMimo(file: ByteArray, set: UeCapWire.Field): ByteArray = UeCapWire.message {
        for (field in UeCapWire.fields(file, set.from, set.to)) {
            if (field.field == MIMO && field.wire == 0 && field.value > 1) number(MIMO, 1) else field.copy(file, this)
        }
    }

    /** A message's number fields by field number (the last of each). */
    private fun varints(file: ByteArray, message: UeCapWire.Field): Map<Int, Long> =
        UeCapWire.fields(file, message.from, message.to).filter { it.wire == 0 }.associate { it.field to it.value }
}
