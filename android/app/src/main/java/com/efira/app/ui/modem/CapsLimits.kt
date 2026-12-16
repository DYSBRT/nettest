package com.efira.app.ui.modem

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.qc.ModemPolicy
import com.efira.app.modem.qc.TxLimits
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

/** Policyman state: the country it assumes, RATs and bands its rules allow versus the hardware's, DSS, rule files. */
@Composable
internal fun PolicySection(policy: ModemPolicy) {
    val colors = appColors
    CapsHeading(stringResource(R.string.policy_title))
    policy.mcc?.let { CapsLine(stringResource(R.string.policy_country), "MCC $it") }
    policy.technologies?.let { CapsLine(stringResource(R.string.policy_technologies), it.joinToString(", ")) }
    for ((title, read, cut, prefix) in listOf(
        Quad("LTE", policy.lte, policy.lteCut, "B"),
        Quad("NR", policy.nr, policy.nrCut, "n"),
    )) {
        read ?: continue
        CapsLine(title, if (cut.isEmpty()) stringResource(R.string.policy_all_hardware, read.size) else stringResource(R.string.policy_cut, cut.sorted().joinToString(" ") { prefix + it }))
    }
    policy.dss?.let { CapsLine("DSS", stringResource(if (it) R.string.policy_dss_yes else R.string.policy_dss_no)) }
    if (policy.rules.isNotEmpty()) {
        Text(stringResource(R.string.policy_rules, policy.rules.joinToString(" · ")), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
    }
}

private data class Quad(val title: String, val read: Set<Int>?, val cut: Set<Int>, val prefix: String)

/** SAR state, the modem's active thermal mitigations, and power amplifier and modem temperatures. */
@Composable
internal fun TxLimitsSection(limits: TxLimits) {
    val colors = appColors
    CapsHeading(stringResource(R.string.limits_title))
    limits.sarState?.let { CapsLine("SAR", stringResource(if (it == 0) R.string.limits_sar_none else R.string.limits_sar_state, it)) }
    val active = limits.active
    if (limits.mitigations.isNotEmpty()) {
        CapsLine(
            stringResource(R.string.limits_thermal),
            if (active.isEmpty()) stringResource(R.string.limits_thermal_none, limits.mitigations.size)
            else active.joinToString(", ") { "${it.name} ${it.level}/${it.max}" },
        )
    }
    // Power amplifiers ("pa") first, then the modem's own sensors.
    val shown = limits.temperatures.sortedWith(compareBy({ !it.name.contains("pa", ignoreCase = true) }, { it.name }))
    if (shown.isNotEmpty()) {
        CapsLine(stringResource(R.string.limits_temperatures), shown.joinToString("\n") { "${it.name}  ${String.format(java.util.Locale.US, "%.1f", it.celsius)} °C" })
    }
    if (active.isNotEmpty()) {
        Text(stringResource(R.string.limits_active_note), style = AppType.xs, color = colors.amber, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
    }
}
