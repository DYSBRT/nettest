package com.efira.app.ui.modem

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.ModemMonitor
import com.efira.app.modem.qc.DiagRefusal
import com.efira.app.modem.qc.EfsImport
import com.efira.app.modem.qc.NvItem
import com.efira.app.ui.components.AppButton
import com.efira.app.ui.components.AppTextField
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.launch

/**
 * EFS tools: NV item read and write (the old value is backed up), the SPC some modems require before such writes, raw
 * DIAG packets, and batch NV changes from JSON (modem/qc/EfsImport) through the editor. Only reading an item works
 * without the editor unlocked.
 */
@Composable
internal fun ColumnScope.EfsTools(modem: ModemMonitor, slot: Int, editor: EfsEditor) {
    val colors = appColors
    val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = maxOf(LocalCapsBottom.current, keyboard + 8.dp))) {
        if (!editor.unlocked) EfsNote(stringResource(R.string.efs_locked_note))
        NvTool(modem, slot, editor)
        Hairline(colors.border.copy(alpha = colors.border.alpha * 0.6f), Modifier.padding(top = 10.dp))
        CodeTool(modem, editor)
        Hairline(colors.border.copy(alpha = colors.border.alpha * 0.6f), Modifier.padding(top = 10.dp))
        PacketTool(modem, editor)
        Hairline(colors.border.copy(alpha = colors.border.alpha * 0.6f), Modifier.padding(top = 10.dp))
        ImportTool(modem, editor)
    }
}

@Composable
private fun ToolTitle(text: String, note: String? = null) {
    val colors = appColors
    Text(text, style = AppType.smMedium, color = colors.foreground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
    if (note != null) Text(note, style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
}

@Composable
private fun Bytes(bytes: ByteArray) {
    val colors = appColors
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).background(colors.foreground.copy(alpha = 0.05f), RoundedCornerShape(10.dp)).padding(10.dp)) {
        SelectionContainer { Text(hexLines(bytes).joinToString("\n"), style = AppType.monoXs, color = colors.foreground) }
    }
}

private val HEX_KEYS = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)

@Composable
private fun NvTool(modem: ModemMonitor, slot: Int, editor: EfsEditor) {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var number by rememberSaveable { mutableStateOf("") }
    var sim by rememberSaveable { mutableStateOf(slot) }
    // The last item read, with its SIM: (number, SIM).
    var read by remember { mutableStateOf<NvItem?>(null) }
    var of by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }

    suspend fun load(item: Int, ofSim: Int) {
        reading = true
        error = null
        try {
            val answer = modem.nvItemRead(item, ofSim)
            read = answer
            of = item to ofSim
            value = hexOf(used(answer.content))
        } catch (failure: Exception) {
            read = null
            error = failure.message ?: failure.javaClass.simpleName
        }
        reading = false
    }

    ToolTitle(stringResource(R.string.efs_nv_title))
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        AppTextField(
            number, { typed -> number = typed.filter(Char::isDigit).take(5) }, stringResource(R.string.efs_nv_number), Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), textStyle = AppType.monoSm,
        )
        Spacer(Modifier.width(8.dp))
        AppButton(stringResource(R.string.efs_nv_read), {
            val item = number.toIntOrNull()?.takeIf { it in 0..0xFFFF }
            if (item == null) error = context.getString(R.string.efs_nv_bad_number) else scope.launch { load(item, sim) }
        }, height = 40.dp, enabled = !reading && number.isNotEmpty(), loading = reading)
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (index in 0..1) ChoicePill(sim == index, "SIM ${index + 1}", { sim = index })
    }
    error?.let { Problem(it) }
    val answer = read
    val whose = of
    if (answer != null && whose != null) {
        val status = statusText(answer.status)
        EfsNote("NV ${whose.first} · SIM ${whose.second + 1}" + if (status != null) " · $status" else "", Modifier.padding(top = 2.dp))
        if (answer.status == 0) Bytes(used(answer.content))
        if (editor.unlocked && (answer.status == 0 || answer.status == NV_UNSET)) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                AppTextField(value, { value = it }, stringResource(R.string.efs_nv_value_hint), Modifier.weight(1f), keyboardOptions = HEX_KEYS, textStyle = AppType.monoSm)
                Spacer(Modifier.width(8.dp))
                AppButton(stringResource(R.string.efs_write), {
                    val bytes = EfsImport.bytes(value)?.takeIf { it.size <= 128 }
                    if (bytes == null) {
                        error = context.getString(R.string.efs_edit_bad_hex)
                    } else {
                        val (item, ofSim) = whose
                        editor.run(context.getString(R.string.efs_nv_done, item), { load(item, ofSim) }) {
                            val taken = try {
                                modem.nvItemWrite(item, ofSim, bytes)
                            } catch (refusal: DiagRefusal) {
                                throw if (refusal.locked) java.io.IOException(context.getString(R.string.efs_nv_locked)) else refusal
                            }
                            if (taken != 0) throw java.io.IOException(nvStatus(context, taken))
                            null
                        }
                    }
                }, height = 40.dp, enabled = !editor.busy && !reading)
            }
        }
    }
}

@Composable
private fun CodeTool(modem: ModemMonitor, editor: EfsEditor) {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by rememberSaveable { mutableStateOf("000000") }
    var sending by remember { mutableStateOf(false) }
    // SPC result: accepted, wrong code, or why it couldn't be sent.
    var taken by remember { mutableStateOf<Boolean?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    ToolTitle(stringResource(R.string.efs_spc_title), stringResource(R.string.efs_spc_note))
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        AppTextField(
            code, { typed -> code = typed.filter(Char::isDigit).take(6); taken = null; error = null }, "000000", Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), textStyle = AppType.monoSm,
        )
        Spacer(Modifier.width(8.dp))
        AppButton(stringResource(R.string.efs_spc_send), {
            sending = true
            error = null
            taken = null
            scope.launch {
                runCatching { modem.serviceCode(code) }.onSuccess { taken = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
                sending = false
            }
        }, height = 40.dp, enabled = editor.unlocked && !sending && code.length == 6, loading = sending)
    }
    when {
        error != null -> Problem(error!!)
        taken == true -> Text(stringResource(R.string.efs_spc_taken), style = AppType.xs, color = colors.emerald, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        taken == false -> Problem(stringResource(R.string.efs_spc_wrong))
        code.length != 6 -> EfsNote(stringResource(R.string.efs_spc_bad))
    }
}

@Composable
private fun PacketTool(modem: ModemMonitor, editor: EfsEditor) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var packet by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<ByteArray?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    ToolTitle(stringResource(R.string.efs_packet_title), stringResource(R.string.efs_packet_note))
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        AppTextField(packet, { packet = it }, "4b 13 0f 00 2f 00", Modifier.weight(1f), keyboardOptions = HEX_KEYS, textStyle = AppType.monoSm)
        Spacer(Modifier.width(8.dp))
        AppButton(stringResource(R.string.efs_packet_send), {
            val bytes = EfsImport.bytes(packet)?.takeIf { it.size <= 2048 }
            if (bytes == null) {
                error = context.getString(R.string.efs_edit_bad_hex)
            } else {
                sending = true
                error = null
                scope.launch {
                    runCatching { modem.diagPacket(bytes) }.onSuccess { answer = it }.onFailure { answer = null; error = it.message ?: it.javaClass.simpleName }
                    sending = false
                }
            }
        }, height = 40.dp, enabled = editor.unlocked && !sending && packet.isNotBlank(), loading = sending)
    }
    error?.let { Problem(it) }
    answer?.let { bytes ->
        EfsNote(stringResource(R.string.efs_packet_answer, bytes.size), Modifier.padding(top = 2.dp))
        Bytes(bytes)
    }
}

@Composable
private fun ImportTool(modem: ModemMonitor, editor: EfsEditor) {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var ops by remember { mutableStateOf<List<EfsImport.Op>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var at by remember { mutableStateOf<Int?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            ops = null
            error = null
            runCatching {
                val (picked, bytes) = readPicked(context, uri)
                name = picked
                if (bytes.size > IMPORT_MAX) throw java.io.IOException(context.getString(R.string.efs_too_long, bytes.size))
                EfsImport.parse(String(bytes, Charsets.UTF_8))
            }.onSuccess { ops = it }.onFailure { error = context.getString(R.string.efs_import_bad, it.message ?: it.javaClass.simpleName) }
        }
    }
    ToolTitle(stringResource(R.string.efs_import_title), stringResource(R.string.efs_import_note))
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton(stringResource(R.string.efs_import_pick), enabled = !editor.busy) { pick.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
        val list = ops
        if (list != null) {
            SmallButton(stringResource(R.string.efs_import_apply, list.size), enabled = editor.unlocked && !editor.busy) {
                editor.run(context.getString(R.string.efs_import_title) + " · " + name, { at = null; ops = null }) {
                    val failures = modem.efsImport(list) { at = it }
                    val failed = failures.mapIndexedNotNull { index, failure -> failure?.let { list[index].path.substringAfterLast('/') + ": " + it } }
                    context.getString(R.string.efs_import_done, list.size - failed.size, list.size) + if (failed.isEmpty()) "" else "\n" + failed.take(FAILED_SHOWN).joinToString("\n")
                }
            }
        }
    }
    error?.let { Problem(it) }
    ops?.let { list ->
        EfsNote(stringResource(R.string.efs_import_found, name, list.size) + (at?.let { " · ${it + 1} / ${list.size}" } ?: ""), Modifier.padding(top = 2.dp))
        for (op in list.take(OPS_SHOWN)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                Text(op.path.removePrefix("/nv/item_files/"), style = AppType.monoXs, color = colors.foreground, modifier = Modifier.weight(1f))
                Text(
                    op.content?.let { "${it.size} B" } ?: stringResource(R.string.efs_import_remove),
                    style = AppType.monoXs, color = if (op.content == null) colors.destructive else colors.mutedForeground, modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        if (list.size > OPS_SHOWN) EfsNote(stringResource(R.string.efs_import_more, list.size - OPS_SHOWN))
    }
}

private const val NV_UNSET = 5
private const val IMPORT_MAX = 1_048_576
private const val OPS_SHOWN = 40
private const val FAILED_SHOWN = 5

/** An NV item's bytes without trailing zeros (at least the first eight). */
private fun used(content: ByteArray): ByteArray = content.copyOf(minOf(content.size, maxOf(8, content.indexOfLast { it.toInt() != 0 } + 1)))

private fun hexOf(bytes: ByteArray): String = bytes.joinToString(" ") { "%02x".format(it) }

/** An NV item status as text; null for success. */
@Composable
private fun statusText(status: Int): String? = if (status == 0) null else nvStatus(LocalContext.current, status)

private fun nvStatus(context: android.content.Context, status: Int): String = when (status) {
    NV_UNSET -> context.getString(R.string.efs_nv_status_unset)
    6 -> context.getString(R.string.efs_nv_status_none)
    7 -> context.getString(R.string.efs_nv_status_readonly)
    else -> context.getString(R.string.efs_nv_status, status)
}
