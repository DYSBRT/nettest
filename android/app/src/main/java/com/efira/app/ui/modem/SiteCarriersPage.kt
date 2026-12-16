package com.efira.app.ui.modem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.Rat
import com.efira.app.modem.SiteCarrier
import com.efira.app.ui.settings.Card
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

/**
 * Carriers the serving cell names in its broadcast, with reselection priorities (SIB3 its own, SIB5 other LTE, SIB24
 * NR, SIB6 UMTS), plus those the network has the phone measure while connected, gathered from all messages.
 */
@Composable
internal fun SiteCarriersPage(carriers: List<SiteCarrier>, servingChannel: Int?) {
    val colors = appColors
    PageHeading("Site Carriers")
    if (carriers.isEmpty()) {
        Text(stringResource(R.string.modem_carriers_empty), style = AppType.xs, color = colors.mutedForeground, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 6.dp, start = 12.dp, end = 12.dp))
        return
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        HeadCell(stringResource(R.string.modem_band), BAND)
        HeadCell("ARFCN", CHANNEL)
        HeadCell("MHz", WIDTH)
        HeadCell("Prio", PRIORITY)
        HeadCell(stringResource(R.string.modem_carriers_source), SOURCE)
    }
    Card {
        carriers.forEachIndexed { index, carrier ->
            if (index > 0) PartLine()
            val serving = carrier.rat == Rat.LTE && carrier.channel == servingChannel
            val ink = if (serving) colors.foreground else colors.foreground.copy(alpha = if (colors.isDark) 0.75f else 0.7f)
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val label = when (carrier.rat) {
                    Rat.NR -> carrier.band?.let { "n$it" } ?: "NR"
                    Rat.LTE -> carrier.band?.let { "B$it" } ?: "LTE"
                    else -> carrier.rat.label
                }
                ValueCell(label, BAND, ink, bold = serving)
                ValueCell(carrier.channel.toString(), CHANNEL, ink, bold = serving)
                ValueCell(carrier.widthMhz?.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() } ?: "–", WIDTH, ink)
                ValueCell(carrier.priority?.let { if (it % 1.0 == 0.0) it.toInt().toString() else String.format(java.util.Locale.US, "%.1f", it) } ?: "–", PRIORITY, ink)
                val source = listOfNotNull("SIB".takeIf { carrier.broadcast }, "Meas".takeIf { carrier.measured }).joinToString(" · ")
                ValueCell(source, SOURCE, colors.mutedForeground)
            }
        }
    }
    Text(
        stringResource(R.string.modem_carriers_note),
        style = AppType.xs, color = colors.mutedForeground, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp),
    )
}

@Composable
private fun RowScope.HeadCell(text: String, weight: Float) {
    Text(text, style = AppType.px11, color = appColors.mutedForeground, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.weight(weight))
}

@Composable
private fun RowScope.ValueCell(text: String, weight: Float, ink: Color, bold: Boolean = false) {
    Text(
        text,
        style = AppType.sm.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight(if (bold) 600 else 400)),
        color = ink, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.weight(weight),
    )
}

private const val BAND = 0.8f
private const val CHANNEL = 1.2f
private const val WIDTH = 0.7f
private const val PRIORITY = 0.7f
private const val SOURCE = 1.3f
