package com.efira.app.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.core.CellFiles
import com.efira.app.core.CellTech
import com.efira.app.core.FileCell
import com.efira.app.core.FileSite
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.components.pressable
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.delay
import java.util.Locale

/** An opened file site: the file, the site's index in it, the site, and the cells a search [found] (to highlight). */
class OpenFileSite(val entry: CellFiles.Entry, val index: Int, val site: FileSite, found: List<FileCell> = emptyList()) {
    /** Empty when the search found all of the site's cells. */
    val marked: Set<FileCell> = if (found.size < site.cells.size) found.toSet() else emptySet()
}

@Composable
fun FileSiteCard(open: OpenFileSite, onClose: () -> Unit) {
    val colors = appColors
    val site = open.site
    val clipboard = LocalClipboardManager.current
    val density = LocalDensity.current
    // Scroll to the first highlighted cell if the card overflows.
    val firstMarked = open.site.cells.firstOrNull { it in open.marked }
    val intoView = remember(open) { BringIntoViewRequester() }
    LaunchedEffect(open) {
        if (firstMarked == null) return@LaunchedEffect
        delay(MARKED_SETTLE_MS)
        val margin = with(density) { MARKED_MARGIN.toPx() }
        intoView.bringIntoView(Rect(0f, -margin, 1f, margin))
    }
    Column(Modifier.fillMaxWidth()) {
        // The header stays fixed above the scrolling cells.
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FileMark(fileColor(site.operator), hollow = site.techs and CellTech.LEGACY.inv() == 0, size = 22.dp)
            Column(Modifier.weight(1f)) {
                Text(site.name, style = AppType.lg, color = colors.foreground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val network = site.operator?.title ?: if (site.mcc >= 0) "${site.mcc} / ${site.mnc.toString().padStart(2, '0')}" else null
                Text(listOfNotNull(network, open.entry.name).joinToString(" · "), style = AppType.xs, color = colors.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(36.dp).pressable(onClose, shape = CircleShape, pressedScale = 0.9f), contentAlignment = Alignment.Center) {
                AppIcon(R.drawable.ic_close, tint = colors.mutedForeground, size = 18.dp, description = stringResource(R.string.file_site_close))
            }
        }
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (tech in CellTech.entries) {
                    val cells = site.cells.count { it.tech == tech }
                    if (cells == 0) continue
                    Box(Modifier.height(24.dp).background(colors.muted, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                        Text("${tech.generation} · $cells", style = AppType.xsSemibold, color = colors.foreground)
                    }
                }
            }
            val place = String.format(Locale.ROOT, "%.5f, %.5f", site.lat, site.lon)
            Row(
                Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AppIcon(R.drawable.ic_location, tint = colors.mutedForeground, size = 14.dp)
                Text(place, style = AppType.sm.copy(fontFeatureSettings = "tnum"), color = colors.foreground, modifier = Modifier.weight(1f))
                Box(Modifier.size(32.dp).pressable({ clipboard.setText(AnnotatedString(place)) }, shape = CircleShape, pressedScale = 0.9f), contentAlignment = Alignment.Center) {
                    AppIcon(R.drawable.ic_copy, tint = colors.mutedForeground, size = 15.dp, description = stringResource(R.string.file_site_copy))
                }
            }
            for (tech in CellTech.entries) {
                val cells = site.cells.filter { it.tech == tech }
                if (cells.isEmpty()) continue
                Text("${tech.title} · ${cells.size}", style = AppType.smSemibold, color = colors.foreground, modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 6.dp))
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    CellRow(listOf(stringResource(R.string.file_site_cell), codeTitle(tech), stringResource(R.string.file_site_channel), stringResource(R.string.file_site_azimuth), areaTitle(tech)), head = true)
                    for (cell in cells) {
                        val marked = cell in open.marked
                        val here = if (marked && cell === firstMarked) Modifier.bringIntoViewRequester(intoView) else Modifier
                        CellRow(
                            listOf(cellText(cell), cell.code.shown(), channelText(cell), if (cell.azimuth >= 0) "${cell.azimuth}°" else "—", cell.area.shown()),
                            modifier = here, marked = marked,
                        )
                        if (cell.name.isNotEmpty() && cell.name != site.name) Text(cell.name, style = AppType.xs, color = colors.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text(stringResource(R.string.file_site_note), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
        }
    }
}

@Composable
private fun CellRow(values: List<String>, modifier: Modifier = Modifier, head: Boolean = false, marked: Boolean = false) {
    val colors = appColors
    val weights = listOf(1.7f, 0.8f, 1.4f, 0.8f, 1f)
    // The highlight extends beyond the row on all sides so the columns don't shift.
    val plate = colors.primary.copy(alpha = 0.18f)
    Row(
        modifier.fillMaxWidth().then(
            if (!marked) Modifier else Modifier.drawBehind {
                val x = 6.dp.toPx()
                val y = 2.5.dp.toPx()
                drawRoundRect(plate, Offset(-x, -y), Size(size.width + 2 * x, size.height + 2 * y), CornerRadius(6.dp.toPx()))
            },
        ),
    ) {
        values.forEachIndexed { index, value ->
            Text(
                value,
                style = (if (head) AppType.xsMedium else AppType.xs).copy(fontFeatureSettings = "tnum"),
                color = if (head) colors.mutedForeground else colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (index == 0) TextAlign.Start else TextAlign.End,
                modifier = Modifier.weight(weights[index]),
            )
        }
    }
}

private fun Int.shown(): String = if (this >= 0) toString() else "—"

/** A cell as its technology names it: CI; RNC / C-Id; eNB / cell; gNB / cell. */
internal fun cellText(cell: FileCell): String = when {
    cell.cell < 0 -> "—"
    cell.tech == CellTech.GSM || cell.node < 0 -> cell.cell.toString()
    else -> "${cell.node} / ${cell.cell}"
}

private fun channelText(cell: FileCell): String = listOfNotNull(cell.channel.takeIf { it >= 0 }?.toString(), cell.band).joinToString(" · ").ifEmpty { "—" }

internal fun codeTitle(tech: CellTech): String = when (tech) {
    CellTech.GSM -> "BSIC"
    CellTech.UMTS -> "PSC"
    else -> "PCI"
}

@Composable
private fun areaTitle(tech: CellTech): String = if (tech == CellTech.GSM || tech == CellTech.UMTS) "LAC" else "TAC"

/** Delay before scrolling to a highlighted cell, so the card has settled. */
private const val MARKED_SETTLE_MS = 260L

/** Margin kept from the card's edges when scrolling to a cell. */
private val MARKED_MARGIN = 120.dp
