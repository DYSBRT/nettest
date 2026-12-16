package com.efira.app.ui.modem

import android.content.Context
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.qc.Qam1024
import com.efira.app.modem.qc.Qam1024Use
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.components.GlassModalSheet
import com.efira.app.ui.components.pressable
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

/** Whether some carrier of [combos] can run 1024-QAM, i.e. whether the choice changes anything. */
internal fun hasQam1024(combos: List<CaCombo>): Boolean = combos.any { combo -> combo.downBands.any { 1024 in it.dlQam } }

internal fun qam1024Title(use: Qam1024Use): Int = when (use) {
    Qam1024Use.LIMIT -> R.string.modem_caps_qam1024_limit
    Qam1024Use.ALL -> R.string.modem_caps_qam1024_all
    Qam1024Use.NONE -> R.string.modem_caps_qam1024_none
}

/** "1.25", "0.8", "1". */
private fun factor(value: Double): String = if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()

/** The limits [combos] carry, one line per RAT: LTE weighted layers and scaling, NR rate factors; empty if none. */
private fun limits(context: Context, combos: List<CaCombo>): String {
    val lte = combos.mapNotNull { it.qam1024Limit }.distinct()
    val nr = combos.flatMap { it.bands }.filter { it.nr && 1024 in it.dlQam }.mapNotNull { it.qam1024Scale }.distinct().sorted()
    return listOfNotNull(
        lte.takeIf { it.isNotEmpty() }?.let { limits ->
            context.getString(
                R.string.modem_caps_qam1024_lte,
                limits.map { it.layers }.distinct().sorted().joinToString("/"),
                limits.map { it.scale }.distinct().sorted().joinToString("/", transform = ::factor),
            )
        },
        nr.takeIf { it.isNotEmpty() }?.let { scales -> context.getString(R.string.modem_caps_qam1024_nr, scales.joinToString("/", transform = ::factor)) },
    ).joinToString("\n")
}

/** Picks which carriers peak rates count at 1024-QAM ([Qam1024]). A choice applies to every list and persists. */
@Composable
internal fun Qam1024Sheet(visible: Boolean, onDismiss: () -> Unit, combos: List<CaCombo>) {
    val colors = appColors
    val context = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val version = PeakChoices.current()
    val stated = remember(combos) { limits(context, combos) }
    GlassModalSheet(visible, onDismiss, cornerRadius = 14.dp) {
        Text(
            stringResource(R.string.modem_caps_qam1024_title), style = AppType.base.copy(fontWeight = FontWeight(500)), color = colors.foreground,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
        )
        Text(
            stringResource(R.string.modem_caps_qam1024_hint), style = AppType.xs, color = colors.mutedForeground,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
        )
        Hairline(colors.border)
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            for (use in Qam1024Use.entries) {
                val detail = when (use) {
                    Qam1024Use.LIMIT -> stated.ifEmpty { stringResource(R.string.modem_caps_qam1024_limit_none) }
                    Qam1024Use.ALL -> stringResource(R.string.modem_caps_qam1024_all_detail)
                    Qam1024Use.NONE -> stringResource(R.string.modem_caps_qam1024_none_detail)
                }
                Row(
                    Modifier.fillMaxWidth().pressable({
                        Qam1024.choose(context.applicationContext, use)
                        PeakChoices.version.intValue++
                    }, shape = RectangleShape, pressedScale = 1f).padding(start = 16.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val checked by animateFloatAsState(if (use == Qam1024.use) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium), label = "qam1024-check")
                    Box(Modifier.width(16.dp).graphicsLayer {
                        alpha = checked.coerceIn(0f, 1f)
                        scaleX = 0.5f + 0.5f * checked
                        scaleY = 0.5f + 0.5f * checked
                    }) { AppIcon(R.drawable.ic_check, tint = ModemInk.nr, size = 16.dp) }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(qam1024Title(use)), style = AppType.sm, color = colors.foreground)
                        Text(detail, style = AppType.xs, color = colors.mutedForeground)
                    }
                }
            }
        }
    }
}
