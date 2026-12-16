package com.efira.app.ui.modem

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.ResolvedSim
import com.efira.app.modem.SimSessions
import com.efira.app.modem.UmtsCellInfo
import com.efira.app.ui.settings.Card
import com.efira.app.ui.settings.hideId
import java.util.Locale

/**
 * WCDMA pages. RRC fields come from [UmtsCellInfo] (any rooted modem); RACH and DCH power control measurements from
 * Shannon's 3G items (DiagWcdma). Fields with an unconfirmed meaning show a dash: preambles sent, message length,
 * AICH, uplink TPC commands, speech quality.
 */

@Composable
internal fun WcdmaRachPage(sim: ResolvedSim, info: UmtsCellInfo?) {
    PageHeading("WCDMA RACH Analysis")
    sim.primary?.cell ?: return
    val wcdma = sim.sim.diag?.wcdma
    Card {
        Spacer(Modifier.height(4.dp))
        Facts("Establish Cause", info?.cause?.let(::words), null, null)
        Facts("Preamble Count", null, "Max Preamble", wcdma?.rachMaxPreambles?.toString())
        Facts("Preamble Offset", wcdma?.rachPowerOffset?.let { "${trim(it.toDouble())} dB" }, "TxPower", wcdma?.rachTxPower?.let(::dbm))
        Facts("Message Length", null, "Max TxPower", (info?.maxTxPower ?: wcdma?.rachMaxTxPower)?.let { dbm(it.toDouble()) })
        Facts("AICH Status", null, null, null)
        Spacer(Modifier.height(4.dp))
    }
    if (info?.cause == null) Hint(stringResource(R.string.modem_wcdma_rach_wait))
}

/** Speech quality (MOS, delays) is left out: the modem doesn't measure it. */
@Composable
internal fun WcdmaDedicatedPage(sim: ResolvedSim, info: UmtsCellInfo?) {
    PageHeading("WCDMA Dedicated Mode")
    sim.primary?.cell ?: return
    val diag = sim.sim.diag
    val spoken = diag?.speech
    // The modem's own state where it reports one (MediaTek engineering messages), else RRC signalling's.
    val rrc = diag?.wcdma?.rrcState ?: info?.rrcState
    Card {
        Spacer(Modifier.height(4.dp))
        Facts("RRC State", rrc, null, null)
        Facts("SIR", diag?.wcdma?.sir?.let { "${trim(it)} dB" }, "UE TxPower", diag?.wcdma?.txPower?.let(::dbm))
        Facts("Power Ctrl Alg.", info?.powerControlAlgorithm?.let { "PCA $it" }, "TxPower Command UL", null)
        Facts("TPC Step Size", info?.tpcStepDb?.let { "$it dB" }, "TxPower Command DL", diag?.wcdma?.tpcDown?.let { "${trim(it)} %" })
        Facts("Speech Codec DL", spoken?.down?.let(::kbpsNamed), "Speech Codec UL", spoken?.up?.let(::kbpsNamed))
        Facts("Speech Quality DL", null, "Speech Quality UL", null)
        Spacer(Modifier.height(4.dp))
    }
    if (rrc != "CELL_DCH") Hint(stringResource(R.string.modem_wcdma_dedicated_none))
}

/** PDP contexts as their SM messages set them up. */
@Composable
internal fun WcdmaSessionsPage(sessions: SimSessions?) {
    PageHeading("WCDMA UTRA Sessions")
    val contexts = sessions?.pdp.orEmpty()
    if (contexts.isEmpty()) {
        Hint(stringResource(R.string.modem_sessions_none))
        return
    }
    for ((index, context) in contexts.withIndex()) {
        if (index > 0) Spacer(Modifier.height(10.dp))
        Card {
            TitleChip("Session #${index + 1}", ModemInk.second)
            val qos = context.qos
            Facts("Context", "Primary", "NSAPI", context.nsapi?.toString())
            Facts("APN", context.apn, "State", if (context.active) "Active" else "Activating")
            Facts("MBR DL/UL", pair(qos?.maxDownKbps, qos?.maxUpKbps), "GBR DL/UL", pair(qos?.guaranteedDownKbps, qos?.guaranteedUpKbps))
            // Zero-width spaces let a long IPv6 address wrap after a colon, not inside a group.
            Facts("PDN IP", hideId(context.address?.replace(":", ":\u200B")), null, null)
            Spacer(Modifier.height(4.dp))
        }
    }
}

/** Down and up bit rates as "2048 / 512 kbps"; null when neither is known. */
private fun pair(down: Int?, up: Int?): String? =
    if (down == null && up == null) null else "${down ?: "–"} / ${up ?: "–"} kbps"


/** Splits a camelCase value into words: "originatingConversationalCall" to "Originating Conversational Call". */
private fun words(value: String): String =
    value.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").replace('-', ' ').replaceFirstChar { it.titlecase(Locale.US) }

private fun dbm(value: Double): String = (if (value % 1.0 == 0.0) "${value.toInt()} dBm" else String.format(Locale.US, "%.1f dBm", value)).replace('-', '−')
