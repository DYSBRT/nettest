package com.efira.app.ui.modem

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.Rat
import com.efira.app.modem.ResolvedSim
import com.efira.app.modem.qc.DebugCarrier
import com.efira.app.modem.qc.DebugDrx
import com.efira.app.modem.qc.DebugIms
import com.efira.app.modem.qc.ModemDebug
import com.efira.app.ui.settings.Card
import java.util.Locale
import kotlin.math.roundToInt

/*
 * Extra rows for data beyond the usual ([ModemDebug]: MediaTek with the logging agent), present only when the modem
 * reports it.
 */

internal fun ModemDebug.of(cc: Int): DebugCarrier? = carriers.firstOrNull { it.cc == cc }

/** A carrier's PDCCH aggregation level and DCI format shares, laid out like the modulation shares. */
@Composable
internal fun PdcchLines(told: DebugCarrier?) {
    PartLine()
    MatrixTitles(listOf("AL 1", "AL 2", "AL 4"))
    MatrixLine("PDCCH", 3) { Share(portion(told?.levels, it)) }
    MatrixTitles(listOf("AL 8", "AL 16"))
    MatrixLine("PDCCH", 2) { Share(portion(told?.levels, it + 3)) }
    MatrixTitles(listOf("DCI x_0", "DCI x_1"))
    // Formats in counting order: 0_0, 0_1 (UL), 1_0, 1_1 (DL), then those without a grant.
    MatrixLine("Downlink", 2) { Share(portion(told?.formats, it + 2)) }
    MatrixLine("Uplink", 2) { Share(portion(told?.formats, it)) }
}

/** Each carrier's four receive antennas, one column each. */
@Composable
internal fun AntennasCard(sim: ResolvedSim, debug: ModemDebug) {
    val list = nrCarriers(sim)
    if (list.isEmpty()) return
    Card {
        list.forEachIndexed { index, carrier ->
            if (index > 0) PartLine()
            val ink = carrierInk(index)
            val told = debug.of(carrier.cc)
            MatrixTitles((0..3).map { "RX$it" }, label = nrTitle(carrier, index), labelColor = ink)
            MatrixLine("DMRS SNR", 4) { k -> told?.snr?.getOrNull(k).let { LevelBar(Level.SINR, it, it?.let { v -> "${trim(v)} dB" }, rat = Rat.NR) } }
            MatrixLine("Timing Error", 4) { k -> Plain(told?.timingError?.getOrNull(k)?.let { trim(it.toDouble()) }, ink) }
            MatrixLine("Timing Offset", 4) { k -> Plain(told?.timingOffset?.getOrNull(k)?.let { trim(it.toDouble()) }, ink) }
            MatrixLine("Freq. Error", 1) { Plain(told?.frequencyError?.let { trim(it.toDouble()) }, ink) }
        }
    }
    Hint(stringResource(R.string.modem_debug_units))
}

@Composable
internal fun DrxCard(drx: DebugDrx) {
    fun ms(value: Int?): String? = value?.let { "$it ms" }
    fun slots(value: Int?): String? = value?.let { if (it == 1) "1 slot" else "$it slots" }
    Card {
        Section("DRX")
        Facts("State", drx.active?.let { if (it) "Active" else "Inactive" }, "Active Time", drx.awake?.let { "${it.roundToInt()} %" }, "Long Cycle", ms(drx.longCycleMs))
        Facts(
            "On Duration", drx.onDurationMs?.let { "${trim(it)} ms" }, "Inactivity", ms(drx.inactivityMs),
            "Short Cycle", drx.shortCycleMs?.let { if ((drx.shortCycles ?: 0) > 0) "$it ms × ${drx.shortCycles}" else "$it ms" },
        )
        Facts("Retx DL", slots(drx.retransmissionDown), "Retx UL", slots(drx.retransmissionUp), "", "")
        Spacer(Modifier.height(4.dp))
    }
}

/** IMS registration across its sessions. */
@Composable
internal fun ImsCard(ims: DebugIms) {
    Card {
        Section("IMS")
        Facts("Registration", ims.state, "Time Left", ims.leftSeconds?.let(::leftText))
        Facts("P-CSCF", ims.proxy, null, null)
        Spacer(Modifier.height(4.dp))
    }
    Spacer(Modifier.height(10.dp))
}

/** The PA mode as text. */
internal fun paMode(mode: Int?): String? = mode?.let { listOf("High", "Mid", "Low").getOrNull(it) }

/** The antennas a carrier is transmitted from. */
internal fun antennasText(told: DebugCarrier?): String? = told?.antennas?.takeIf { it.isNotEmpty() }?.joinToString(" + ")

/** The share of [kind] in [counts], %; null when nothing was counted. */
internal fun portion(counts: List<Int>?, kind: Int): Double? {
    val all = counts?.sum()?.takeIf { it > 0 } ?: return null
    return (counts.getOrElse(kind) { 0 } * 1000.0 / all).roundToInt() / 10.0
}

internal fun bytesText(bytes: Long): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 1_000_000 -> String.format(Locale.US, "%.1f KB", bytes / 1e3)
    else -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
}

internal fun leftText(seconds: Long): String = when {
    seconds < 60 -> "$seconds s"
    seconds < 3_600 -> "${seconds / 60} min"
    else -> "${seconds / 3_600} h ${seconds % 3_600 / 60} min"
}
