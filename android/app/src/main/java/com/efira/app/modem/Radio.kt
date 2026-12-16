package com.efira.app.modem

import com.efira.app.core.Operator
import com.efira.app.modem.qc.lteBandForEarfcn
import com.efira.app.modem.qc.nrBandForArfcn

/**
 * Modem readings in one shape regardless of source: Android's telephony (no root), Qualcomm over QMI and DIAG (root),
 * Shannon (Samsung Exynos) over its diagnostic monitor (root), or a script of synthetic readings (debug builds). Null
 * fields are unknown to the source.
 */
enum class Rat(val label: String) { GSM("GSM"), WCDMA("UMTS"), LTE("LTE"), NR("NR") }

/** Serving cell, an aggregated carrier (SCell, or the NR leg on an LTE anchor), or a neighbour. */
enum class CellRole { PRIMARY, SECONDARY, NEIGHBOUR }

data class RadioCell(
    val rat: Rat,
    val role: CellRole,
    val mcc: String? = null,
    val mnc: String? = null,
    val tac: Int? = null,
    /** ECI (LTE, 28 bits), NCI (NR, 36 bits), CID (UMTS, GSM). */
    val cellId: Long? = null,
    /** PCI (LTE, NR), PSC (UMTS), BSIC (GSM). */
    val pci: Int? = null,
    /** The downlink channel: EARFCN, NR-ARFCN, UARFCN, ARFCN. */
    val arfcn: Int? = null,
    val band: Int? = null,
    val bandwidthKhz: Int? = null,
    /** dBm: RSRP (LTE), SS-RSRP (NR), RSCP (UMTS). */
    val rsrp: Double? = null,
    /** dB. */
    val rsrq: Double? = null,
    /** dBm. */
    val rssi: Double? = null,
    /** dB: SNR (LTE), SS-SINR (NR). */
    val sinr: Double? = null,
    val cqi: Int? = null,
    /** In the modem's units: for LTE, steps of 16 Ts (78.12 m one way). */
    val timingAdvance: Int? = null,
    /** NR: index of the SSB beam the modem measured the cell on. */
    val beam: Int? = null,
    /**
     * NR: CSI-RS levels (dBm, dB, dB) where Android reports them beside or instead of SS levels (no root; some modems
     * report only these in NSA).
     */
    val csiRsrp: Double? = null,
    val csiRsrq: Double? = null,
    val csiSinr: Double? = null,
    /**
     * NR: timing advance as Android reports it (no root), in microseconds one way
     * (CellSignalStrengthNr.getTimingAdvanceMicros, 300 m per µs). Not [timingAdvance], which comes from the modem's
     * diagnostics in steps whose size depends on the subcarrier spacing.
     */
    val timingAdvanceUs: Int? = null,
    /**
     * True if [sinr] comes from Android's SignalStrength report (no root), not the cell's own measurement. Android
     * passes the report on only when the signal level changes, so it lags (X52: 7 dB reported while the modem measured
     * 4–8).
     */
    val sinrReported: Boolean = false,
) {
    /** LTE eNB ID (the ECI without its last 8 bits). */
    val enb: Int? get() = if (rat == Rat.LTE) cellId?.let { (it shr 8).toInt() } else null

    /** LTE cell ID within its eNB (the ECI's last 8 bits). */
    val localCell: Int? get() = if (rat == Rat.LTE) cellId?.let { (it and 0xFF).toInt() } else null

    /** The cell's operator from its PLMN; null if the cell gives none (most neighbours). */
    val operator: Operator? get() = operatorOf(mcc, mnc)

    /** Distance from the timing advance, metres (LTE only: 78.12 m per step, one way). */
    val timingAdvanceMetres: Double? get() = if (rat == Rat.LTE) timingAdvance?.let { it * LTE_TA_STEP_M } else null

    /**
     * Band label ("B3", "n78"): the modem's band, else the band holding the channel, as for neighbours that come
     * without one. An EARFCN lies in one band; an NR-ARFCN maps to the most common band holding it (n78 before n77).
     */
    val bandName: String? get() = (band ?: channelBand)?.let { if (rat == Rat.NR) "n$it" else "B$it" }

    private val channelBand: Int? get() = arfcn?.let {
        when (rat) {
            Rat.LTE -> lteBandForEarfcn(it)
            Rat.NR -> nrBandForArfcn(it.toLong())
            else -> null
        }
    }

    companion object {
        const val LTE_TA_STEP_M = 78.12
    }
}

/** The SIM's network mode as far as the source can tell (CA and NSA are guesses without root). */
enum class NetworkMode(val label: String) {
    NONE("—"), GSM("2G"), WCDMA("3G"), LTE("LTE"), LTE_CA("LTE-A"), NR_NSA("5G NSA"), NR_SA("5G SA")
}

/** One SIM's radio state. */
data class SimRadio(
    val subscriptionId: Int,
    /** SIM slot (0-based); -1 if unknown. */
    val slot: Int,
    /** The SIM's operator name as the phone reports it. */
    val carrier: String,
    val mode: NetworkMode,
    val cells: List<RadioCell>,
    /** The modem's per-carrier diagnostics for the last second (root); null without them. */
    val diag: com.efira.app.modem.qc.DiagStats? = null,
    /** Camped without registration: limited service, emergency calls only (root: reported by the modem). */
    val limited: Boolean = false,
    /**
     * GSM: also GPRS-attached, so the technology is GPRS or EDGE depending on the cell; false for voice only. Null on
     * other technologies or if unknown.
     */
    val packet: Boolean? = null,
    /** GSM: the cell supports EDGE (EGPRS); false for plain GPRS; null if unknown. */
    val egprs: Boolean? = null,
    /**
     * Number of carriers Android reports (ServiceState bandwidths, one per LTE carrier plus NR in NSA). Set only while
     * connected, since an idle SIM keeps its last connection's, and only for sources without better carrier info
     * (Android's readings alone). Null if not reported.
     */
    val carriers: Int? = null,
) {
    val primary: RadioCell? get() = cells.firstOrNull { it.role == CellRole.PRIMARY }
    val secondary: List<RadioCell> get() = cells.filter { it.role == CellRole.SECONDARY }
    val neighbours: List<RadioCell> get() = cells.filter { it.role == CellRole.NEIGHBOUR }
}

enum class SourceKind {
    ANDROID, QUALCOMM, SCRIPT, SHANNON,

    /**
     * MediaTek with root: Android's cells plus the modem's own measurements, signalling and random access (Helio via
     * MediaTek's md_monitor); forcing via AT commands.
     */
    MEDIATEK,

    /**
     * Android's telephony without root, plus what it gives the shell user via Shizuku: aggregated carriers, data
     * connections, and the radio interface's log for events.
     */
    SHIZUKU;

    /** Root source: signalling and the modem's own measurements are available. */
    val rooted: Boolean get() = this == QUALCOMM || this == SHANNON || this == MEDIATEK

    /** Forcing (band, RAT and cell locks) works on every root source. */
    val forcible: Boolean get() = rooted
}

/** One reading of all SIMs. */
data class RadioSnapshot(
    val source: SourceKind,
    /** When it was taken, System.currentTimeMillis(). */
    val takenAt: Long,
    val sims: List<SimRadio>,
)

/** Why a source has no readings. */
enum class Blocked {
    /** Location and phone state permissions are not granted yet. */
    PERMISSION,

    /** Location is off: Android then hides all cells. */
    LOCATION_OFF,

    /** No modem, or no SIM in it. */
    NO_SIM,
}

sealed interface Reading {
    /**
     * [raw] / [sdm]: the modem's undecoded answers where available (root), kept in the log. [stats]: MediaTek
     * statistics per slot as DiagStats JSON, also logged beside the cells.
     */
    data class Cells(
        val snapshot: RadioSnapshot,
        val raw: com.efira.app.modem.qc.QcRaw? = null,
        val sdm: com.efira.app.modem.sec.SdmRaw? = null,
        val stats: Map<Int, String> = emptyMap(),
    ) : Reading
    data class Stopped(val reason: Blocked) : Reading
}

/** NR-ARFCN frequency, MHz (TS 38.104 global raster). */
fun nrArfcnMhz(arfcn: Int): Double = when {
    arfcn < 600_000 -> arfcn * 0.005
    arfcn < 2_016_667 -> 3000 + (arfcn - 600_000) * 0.015
    else -> 24250.08 + (arfcn - 2_016_667) * 0.06
}

/**
 * Sync raster number (GSCN) of an SSB at [ssbArfcn] (TS 38.101-1 and 38.101-2, table 5.4.3.1-1); null if the SSB is
 * off the raster (an SCell's may be).
 */
fun nrGscn(ssbArfcn: Int): Int? {
    val khz = Math.round(nrArfcnMhz(ssbArfcn) * 1000)
    return when {
        khz < 3_000_000 -> {
            val n = khz / 1200
            when (khz - n * 1200) {
                50L -> 3 * n.toInt() - 1
                150L -> 3 * n.toInt()
                250L -> 3 * n.toInt() + 1
                else -> null
            }
        }
        khz < 24_250_000 -> ((khz - 3_000_000) / 1440).takeIf { (khz - 3_000_000) % 1440 == 0L }?.let { 7499 + it.toInt() }
        else -> ((khz - 24_250_080) / 17_280).takeIf { (khz - 24_250_080) % 17_280 == 0L }?.let { 22256 + it.toInt() }
    }
}

/** Ukraine's three operators by PLMN. */
fun operatorOf(mcc: String?, mnc: String?): Operator? {
    if (mcc != "255") return null
    return when (mnc?.toIntOrNull()) {
        1 -> Operator.VODAFONE
        3 -> Operator.KYIVSTAR
        6 -> Operator.LIFECELL
        else -> null
    }
}
