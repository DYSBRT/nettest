package com.efira.app.ui.files

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.efira.app.R
import com.efira.app.core.CellFiles
import com.efira.app.core.CellTech
import com.efira.app.core.Operator
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.components.pressable
import com.efira.app.ui.filters.ToggleChip
import com.efira.app.ui.settings.SettingsGroup
import com.efira.app.ui.settings.SettingsRow
import com.efira.app.ui.settings.AppSwitch
import com.efira.app.ui.settings.plain
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.NumberFormat

/** Cell file actions: add a file (picker, then its sheet), save the template, open an added file, show the format. */
@Stable
class FileActions internal constructor(
    val add: () -> Unit,
    val template: () -> Unit,
    val open: (CellFiles.Entry) -> Unit,
    val format: () -> Unit,
)

/**
 * Hosts the file pickers and sheets behind [FileActions]. [onShow]: show a file on the map; [onAdded]: a file was just
 * added (defaults to [onShow]; settings keep it in their list instead). [onLeave]: the caller's menu closes as a
 * picker or sheet opens.
 */
@Composable
fun rememberFileActions(
    files: CellFiles,
    onShow: (CellFiles.Entry) -> Unit,
    onLeave: () -> Unit,
    onAdded: (CellFiles.Entry) -> Unit = onShow,
): FileActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf<FileSheet?>(null) }
    var formatOpen by remember { mutableStateOf(false) }
    val show by rememberUpdatedState(onShow)
    val added by rememberUpdatedState(onAdded)
    val leave by rememberUpdatedState(onLeave)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        sheet = FileSheet.Reading
        scope.launch {
            sheet = try {
                FileSheet.New(files.read(uri))
            } catch (failure: IOException) {
                FileSheet.Failed(if (failure.message == "too big") context.getString(R.string.file_too_big) else failure.message.orEmpty())
            } catch (failure: SecurityException) {
                FileSheet.Failed(failure.message.orEmpty())
            }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(CellFiles.TEMPLATE.toByteArray()) } }.isSuccess
            }
            if (saved) Toast.makeText(context, R.string.files_template_saved, Toast.LENGTH_SHORT).show()
        }
    }
    val actions = remember(files) {
        FileActions(
            add = {
                leave()
                pick.launch(arrayOf("*/*"))
            },
            template = {
                leave()
                save.launch(TEMPLATE_NAME)
            },
            open = { entry ->
                leave()
                sheet = FileSheet.Kept(entry)
            },
            format = {
                leave()
                formatOpen = true
            },
        )
    }
    CellFileSheet(
        sheet,
        onDismiss = { sheet = null },
        onNetwork = { network ->
            (sheet as? FileSheet.New)?.let { pending -> scope.launch { sheet = FileSheet.New(files.withNetwork(pending.pending, network)) } }
        },
        onAdd = {
            (sheet as? FileSheet.New)?.let { pending ->
                scope.launch {
                    val entry = files.add(pending.pending)
                    sheet = null
                    added(entry)
                }
            }
        },
        onShow = {
            (sheet as? FileSheet.Kept)?.let { kept ->
                sheet = null
                if (!kept.entry.enabled) files.setEnabled(kept.entry.id, true)
                show(kept.entry)
            }
        },
        onDelete = {
            (sheet as? FileSheet.Kept)?.let { kept ->
                sheet = null
                files.remove(kept.entry.id)
            }
        },
    )
    FileFormatSheet(
        formatOpen,
        onDismiss = { formatOpen = false },
        onTemplate = {
            formatOpen = false
            save.launch(TEMPLATE_NAME)
        },
    )
    return actions
}

private const val TEMPLATE_NAME = "efira-cells.csv"

@Composable
fun FilesMenuSection(files: CellFiles, actions: FileActions) {
    val colors = appColors
    val kept by files.files.collectAsStateWithLifecycle()
    val techs by files.techs.collectAsStateWithLifecycle()
    val count = remember { NumberFormat.getIntegerInstance() }
    Column(Modifier.widthIn(max = 300.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.files_menu_title).uppercase(), style = AppType.px10.copy(fontWeight = FontWeight(600), letterSpacing = 0.25.sp),
                color = colors.mutedForeground, modifier = Modifier.weight(1f),
            )
            Box(Modifier.size(32.dp).pressable(actions.format, shape = CircleShape, pressedScale = 0.9f), contentAlignment = Alignment.Center) {
                AppIcon(R.drawable.ic_help_circle, tint = colors.mutedForeground, size = 16.dp, description = stringResource(R.string.files_format))
            }
        }
        if (kept.isEmpty()) {
            Text(stringResource(R.string.files_empty), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp))
        }
        for (entry in kept) {
            val toggle = { files.setEnabled(entry.id, !entry.enabled) }
            Row(
                Modifier.fillMaxWidth().height(44.dp).pressable(toggle, shape = RoundedCornerShape(6.dp), pressedScale = 0.99f)
                    .padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FileMark(fileColor(entry.data?.networks?.firstOrNull()?.first), hollow = false, size = 12.dp)
                Text(entry.name, style = AppType.sm, color = colors.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(entry.data?.sites?.size?.let(count::format) ?: "…", style = AppType.xs.copy(fontFeatureSettings = "tnum"), color = colors.mutedForeground)
                AppSwitch(entry.enabled, onToggle = toggle)
                Box(Modifier.size(32.dp).pressable({ actions.open(entry) }, shape = RoundedCornerShape(6.dp), pressedScale = 0.9f), contentAlignment = Alignment.Center) {
                    AppIcon(R.drawable.ic_more, tint = colors.mutedForeground, size = 16.dp)
                }
            }
        }
        // Technology filter: a site with any selected technology is shown.
        if (kept.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (tech in CellTech.entries) {
                    val on = techs and tech.bit != 0
                    ToggleChip(on, tech.generation, { files.setTechs(techs xor tech.bit) }, Modifier.weight(1f))
                }
            }
        }
        MenuLink(R.drawable.ic_add, stringResource(R.string.files_add), actions.add)
        MenuLink(R.drawable.ic_download, stringResource(R.string.files_template), actions.template)
        Text(stringResource(R.string.files_note), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
    }
}

/** Cell files in settings; [onShow] opens the map with the file in view. */
@Composable
fun FilesSettingsGroup(files: CellFiles, onShow: (CellFiles.Entry) -> Unit) {
    val colors = appColors
    val actions = rememberFileActions(files, onShow = onShow, onLeave = {}, onAdded = {})
    val kept by files.files.collectAsStateWithLifecycle()
    val techs by files.techs.collectAsStateWithLifecycle()
    val count = remember { NumberFormat.getIntegerInstance() }
    SettingsGroup(stringResource(R.string.files_menu_title)) {
        for (entry in kept) {
            val toggle = { files.setEnabled(entry.id, !entry.enabled) }
            Row(
                Modifier.fillMaxWidth().pressable(toggle, shape = RectangleShape, pressedScale = 1f)
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FileMark(fileColor(entry.data?.networks?.firstOrNull()?.first), hollow = false, size = 14.dp)
                Text(entry.name, style = AppType.smMedium, color = colors.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(entry.data?.sites?.size?.let(count::format) ?: "…", style = AppType.xs.copy(fontFeatureSettings = "tnum"), color = colors.mutedForeground)
                AppSwitch(entry.enabled, onToggle = toggle)
                Box(Modifier.size(36.dp).pressable({ actions.open(entry) }, shape = RoundedCornerShape(8.dp), pressedScale = 0.9f), contentAlignment = Alignment.Center) {
                    AppIcon(R.drawable.ic_more, tint = colors.mutedForeground, size = 18.dp)
                }
            }
        }
        // Technology filter: a site with any selected technology is shown.
        if (kept.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (tech in CellTech.entries) {
                    val on = techs and tech.bit != 0
                    ToggleChip(on, tech.generation, { files.setTechs(techs xor tech.bit) }, Modifier.weight(1f).height(28.dp))
                }
            }
        }
        SettingsRow(
            stringResource(R.string.files_add), plain(stringResource(R.string.files_note)), icon = R.drawable.ic_add, onClick = actions.add,
            trailing = {
                RowIconButton(R.drawable.ic_download, stringResource(R.string.files_template), actions.template)
                RowIconButton(R.drawable.ic_help_circle, stringResource(R.string.files_format), actions.format)
            },
        )
    }
}

/** Icon-only row button; [description] is for TalkBack. */
@Composable
private fun RowIconButton(icon: Int, description: String, onClick: () -> Unit) {
    Box(Modifier.size(36.dp).pressable(onClick, shape = RoundedCornerShape(8.dp), pressedScale = 0.9f), contentAlignment = Alignment.Center) {
        AppIcon(icon, tint = appColors.mutedForeground, size = 18.dp, description = description)
    }
}

@Composable
private fun MenuLink(icon: Int, text: String, onClick: () -> Unit) {
    val colors = appColors
    Row(
        Modifier.fillMaxWidth().height(44.dp).pressable(onClick, shape = RoundedCornerShape(6.dp), pressedScale = 0.99f).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppIcon(icon, tint = colors.foreground, size = 16.dp)
        Text(text, style = AppType.sm, color = colors.foreground, maxLines = 1)
    }
}

/** File site marker as drawn on the map: a diamond, hollow for sites with only 2G/3G. */
@Composable
internal fun FileMark(color: Color, hollow: Boolean, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val path = Path().apply {
            moveTo(w / 2, w * 0.08f)
            lineTo(w * 0.92f, w / 2)
            lineTo(w / 2, w * 0.92f)
            lineTo(w * 0.08f, w / 2)
            close()
        }
        if (hollow) {
            drawPath(path, Color(0xE60B0F12), style = Fill)
            drawPath(path, color, style = Stroke(width = w * 0.15f))
        } else {
            drawPath(path, color, style = Fill)
            drawPath(path, Color.White, style = Stroke(width = w * 0.09f))
        }
    }
}

/** The operator colour for file sites on the map. */
internal fun fileColor(operator: Operator?): Color = Color(operator?.color ?: CellFiles.OTHER_COLOR)
