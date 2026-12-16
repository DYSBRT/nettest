package com.efira.app.modem.qc

import com.efira.app.modem.Rat

/**
 * A network found by a network scan (QMI NAS PERFORM_NETWORK_SCAN 0x0021, the same scan as Android's manual network
 * selection): PLMN, the modem's name for it, the technologies it was found on, and its status for the SIM.
 */
data class ScannedNetwork(
    val mcc: Int,
    val mnc: Int,
    /** MNC length in digits (2 or 3). */
    val mncDigits: Int,
    val name: String,
    val rats: Set<Rat>,
    /** The phone is on it now. */
    val serving: Boolean,
    val home: Boolean,
    val roaming: Boolean,
    /** On the SIM's forbidden list: the modem won't register on it automatically. */
    val forbidden: Boolean,
    val preferred: Boolean,
    /** Source of the name: NITZ, the GSMA list, the SIM, etc.; null if not given. */
    val nameSource: String?,
    /** Cells the scan heard on it, where the scan reports cells (Android's own scan, without root); else empty. */
    val cells: List<com.efira.app.modem.RadioCell> = emptyList(),
) {
    val plmn: String get() = "%03d %s".format(mcc, mnc.toString().padStart(mncDigits, '0'))
}

/** A network scan's answer: the networks, or why there are none. */
class NetworkScanResult(val networks: List<ScannedNetwork>, val result: Int?) {
    /** Result in TLV 0x13 (QMI's terms): 0 done, 1 aborted, 2 radio link failure. */
    val aborted: Boolean get() = result == 1 || result == 2

    companion object {
        /**
         * Response TLVs (seen on a Snapdragon 750G):
         * - 0x10 networks: u16 count, then MCC u16, MNC u16, status u8, name (u8 length + text);
         * - 0x11 technologies: u16 count, then MCC u16, MNC u16, RAT u8 (4 GSM, 5 UMTS, 8 LTE, 9 TD-SCDMA, 12 NR);
         * - 0x12 MNC with three digits: u16 count, then MCC u16, MNC u16, u8 (1: three digits);
         * - 0x13 result u32;
         * - 0x16 name source: u8 count, then u32 per network in 0x10's order.
         * 0x10, 0x11 and 0x12 share one order, one entry per network and technology.
         */
        fun of(frame: QmiReply): NetworkScanResult {
            data class Entry(val mcc: Int, val mnc: Int, val status: Int, val name: String)
            val entries = frame.value(0x10)?.let { value ->
                runCatching {
                    val r = QmiValue(value)
                    List(r.u16()) {
                        val mcc = r.u16()
                        val mnc = r.u16()
                        val status = r.u8()
                        val length = r.u8()
                        Entry(mcc, mnc, status, String(r.bytes(length), Charsets.UTF_8).trim())
                    }
                }.getOrNull()
            }.orEmpty()
            val rats = frame.value(0x11)?.let { value ->
                runCatching {
                    val r = QmiValue(value)
                    List(r.u16()) { Triple(r.u16(), r.u16(), r.u8()) }
                }.getOrNull()
            }.orEmpty()
            val pcs = frame.value(0x12)?.let { value ->
                runCatching {
                    val r = QmiValue(value)
                    List(r.u16()) { Triple(r.u16(), r.u16(), r.u8()) }
                }.getOrNull()
            }.orEmpty()
            val sources = frame.value(0x16)?.let { value ->
                runCatching {
                    val r = QmiValue(value)
                    List(r.u8()) { r.u32().toInt() }
                }.getOrNull()
            }.orEmpty()
            val result = frame.value(0x13)?.takeIf { it.size >= 4 }?.let { QmiValue(it).u32().toInt() }

            // One network per PLMN with all its technologies; a flag set on any of its entries counts.
            val byPlmn = LinkedHashMap<Pair<Int, Int>, ScannedNetwork>()
            entries.forEachIndexed { index, entry ->
                val key = entry.mcc to entry.mnc
                val rat = rats.getOrNull(index)?.takeIf { it.first == entry.mcc && it.second == entry.mnc }?.third?.let(::ratOf)
                    ?: rats.firstOrNull { it.first == entry.mcc && it.second == entry.mnc }?.third?.let(::ratOf)
                val three = (pcs.getOrNull(index)?.takeIf { it.first == entry.mcc && it.second == entry.mnc } ?: pcs.firstOrNull { it.first == entry.mcc && it.second == entry.mnc })?.third == 1
                val s = entry.status
                val found = ScannedNetwork(
                    mcc = entry.mcc,
                    mnc = entry.mnc,
                    mncDigits = if (three || entry.mnc > 99) 3 else 2,
                    name = entry.name,
                    rats = setOfNotNull(rat),
                    serving = s and 0x01 != 0,
                    home = s and 0x04 != 0,
                    roaming = s and 0x08 != 0,
                    forbidden = s and 0x10 != 0,
                    preferred = s and 0x40 != 0,
                    nameSource = sources.getOrNull(index)?.let(::sourceOf),
                )
                val before = byPlmn[key]
                byPlmn[key] = if (before == null) found else before.copy(
                    name = before.name.ifEmpty { found.name }.let { name -> if (before.serving || !found.serving) name else found.name.ifEmpty { name } },
                    rats = before.rats + found.rats,
                    serving = before.serving || found.serving,
                    home = before.home || found.home,
                    roaming = before.roaming || found.roaming,
                    forbidden = before.forbidden || found.forbidden,
                    preferred = before.preferred || found.preferred,
                    nameSource = before.nameSource ?: found.nameSource,
                )
            }
            val order = compareByDescending<ScannedNetwork> { it.serving }.thenByDescending { it.home }.thenBy { it.forbidden }.thenBy { it.mcc }.thenBy { it.mnc }
            return NetworkScanResult(byPlmn.values.sortedWith(order), result)
        }

        private fun ratOf(value: Int): Rat? = when (value) {
            4 -> Rat.GSM
            5, 9 -> Rat.WCDMA
            8 -> Rat.LTE
            12 -> Rat.NR
            else -> null
        }

        private fun sourceOf(value: Int): String? = when (value) {
            1 -> "SIM (PNN)"
            2 -> "SIM (CPHS)"
            3 -> "NITZ"
            4 -> "GSMA list"
            5 -> "MCC/MNC"
            6 -> "SIM (SPN)"
            else -> null
        }
    }
}
