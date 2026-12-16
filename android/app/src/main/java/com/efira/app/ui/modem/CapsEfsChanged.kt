package com.efira.app.ui.modem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.ModemMonitor
import com.efira.app.modem.qc.EfsKept
import com.efira.app.ui.components.pressable
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

/**
 * Paths the EFS editor changed, newest first, each with its previous state: file or item content, a folder, nothing,
 * or an NV item's bytes. Restoring (one or all) or discarding a backup needs the editor unlocked.
 */
@Composable
internal fun ColumnScope.EfsChanged(modem: ModemMonitor, kept: List<EfsKept>, visible: Boolean, editor: EfsEditor) {
    val colors = appColors
    val context = LocalContext.current
    var opened by remember { mutableStateOf<String?>(null) }
    // Discarding a backup is permanent, so it takes a second confirmation.
    var sure by remember(opened) { mutableStateOf(false) }

    fun putBack(list: List<EfsKept>) {
        editor.run(context.getString(R.string.efs_done_back, list.size), { opened = null }) {
            modem.efsPutBack(list)?.let { throw java.io.IOException(it) }
            null
        }
    }

    val open = kept.firstOrNull { it.target == opened }
    androidx.activity.compose.BackHandler(visible && open != null) { opened = null }
    if (open != null) {
        PathRow(open.label, editor.busy) { opened = null }
        Hairline(colors.border.copy(alpha = colors.border.alpha * 0.6f))
        val content = remember(open.target, open.at) { modem.efsKeptContent(open) }
        LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(bottom = LocalCapsBottom.current)) {
            item { EfsNote(keptWas(open) + " · " + efsDate(open.at / 1000)) }
            item {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton(stringResource(R.string.efs_put_back), enabled = editor.unlocked && !editor.busy) { putBack(listOf(open)) }
                    SmallButton(stringResource(if (sure) R.string.efs_forget_sure else R.string.efs_forget), enabled = !editor.busy, danger = sure) {
                        if (!sure) {
                            sure = true
                        } else {
                            modem.efsForget(listOf(open))
                            opened = null
                            editor.refresh()
                        }
                    }
                }
                if (!editor.unlocked) EfsNote(stringResource(R.string.efs_locked_note))
            }
            if (content != null) {
                item { Text(stringResource(R.string.efs_kept_before), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp)) }
                item {
                    // An NV item is 128 bytes, mostly trailing zeros: those are trimmed (at least 8 bytes stay).
                    val shown = if (open.kind == EfsKept.Kind.NV) content.copyOf(maxOf(8, content.indexOfLast { it.toInt() != 0 } + 1)) else content
                    val text = exactText(shown)?.take(SHOWN_BYTES * 4).takeIf { open.kind != EfsKept.Kind.NV } ?: hexLines(shown.copyOf(minOf(shown.size, SHOWN_BYTES))).joinToString("\n")
                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(colors.foreground.copy(alpha = 0.05f), RoundedCornerShape(10.dp)).padding(10.dp)) {
                        SelectionContainer { Text(text, style = AppType.monoXs, color = colors.foreground) }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
        return
    }

    LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(bottom = LocalCapsBottom.current)) {
        item { EfsNote(stringResource(if (kept.isEmpty()) R.string.efs_changed_none else R.string.efs_changed_note)) }
        if (kept.isNotEmpty() && !editor.unlocked) item { EfsNote(stringResource(R.string.efs_locked_note), Modifier.padding(top = 0.dp)) }
        if (kept.size > 1) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
                    SmallButton(stringResource(R.string.efs_put_back_all), enabled = editor.unlocked && !editor.busy) { putBack(kept) }
                }
            }
        }
        items(kept, key = { it.target }) { place ->
            Row(
                Modifier.fillMaxWidth().pressable({ opened = place.target }, shape = RectangleShape, pressedScale = 1f).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(place.label, style = AppType.monoSm, color = colors.foreground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(keptWas(place), style = AppType.xs, color = colors.mutedForeground)
                }
                Spacer(Modifier.width(8.dp))
                SmallButton(stringResource(R.string.efs_put_back), enabled = editor.unlocked && !editor.busy) { putBack(listOf(place)) }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

/** Maximum bytes of a backed-up file shown as hex. */
private const val SHOWN_BYTES = 4096
