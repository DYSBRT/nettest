package com.efira.app.ui.speedtest

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.efira.app.R
import com.efira.app.speedtest.Script
import com.efira.app.speedtest.ScriptStep
import com.efira.app.speedtest.Scripts
import com.efira.app.speedtest.StepKind
import com.efira.app.ui.components.ButtonKind
import com.efira.app.ui.components.GlassModalSheet
import com.efira.app.ui.components.AppButton
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.components.pressable
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Shares scripts as a `<name>.json` file (Efira on another phone adds them), as a message, or to the clipboard. Either
 * text can be imported back ([Scripts.import]).
 */
@Composable
internal fun ScriptShareSheet(shared: List<Script>?, onDismiss: () -> Unit, scripts: Scripts) {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Kept while the sheet slides away, so it doesn't go blank.
    val last = remember { mutableStateOf<List<Script>>(emptyList()) }
    shared?.let { last.value = it }
    val list = last.value
    val text = remember(list) { scripts.export(list) }
    var failure by remember(shared) { mutableStateOf<String?>(null) }

    GlassModalSheet(shared != null, onDismiss, cornerRadius = 14.dp) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp)) {
            Text(
                if (list.size == 1) stringResource(R.string.script_share_one) else pluralStringResource(R.plurals.script_share_many, list.size, list.size),
                style = AppType.base.copy(fontWeight = FontWeight(500)), color = colors.foreground,
            )
            Text(list.joinToString(", ") { it.name.ifBlank { "—" } }, style = AppType.xs, color = colors.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Hairline(colors.border)
        Column(Modifier.padding(top = 4.dp, bottom = 10.dp)) {
            val size = Formatter.formatShortFileSize(context, text.toByteArray().size.toLong())
            WayRow(stringResource(R.string.script_share_file), stringResource(R.string.script_share_file_hint), size) {
                failure = null
                scope.launch {
                    try {
                        val file = withContext(Dispatchers.IO) {
                            val dir = File(context.cacheDir, "share").apply { mkdirs() }
                            File(dir, fileName(list)).apply { writeText(text) }
                        }
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
                        val send = Intent(Intent.ACTION_SEND).setType("application/json")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .putExtra(Intent.EXTRA_SUBJECT, file.name)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            .also { it.clipData = ClipData.newRawUri(file.name, uri) }
                        context.startActivity(Intent.createChooser(send, context.getString(R.string.script_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        onDismiss()
                    } catch (wrong: Exception) {
                        failure = context.getString(R.string.script_share_failed, wrong.message ?: wrong.javaClass.simpleName)
                    }
                }
            }
            // An efira.app link; Efira on another phone shows the scripts before adding them.
            var linking by remember(shared) { mutableStateOf(false) }
            WayRow(stringResource(R.string.script_share_link), stringResource(R.string.script_share_link_hint), if (linking) "…" else "", enabled = !linking, external = true) {
                failure = null
                linking = true
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { com.efira.app.links.ShareLink.upload(text) } }
                        .onSuccess { link ->
                            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(list.firstOrNull()?.name.orEmpty(), link))
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                            context.startActivity(Intent.createChooser(send, context.getString(R.string.script_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            onDismiss()
                        }
                        .onFailure { failure = context.getString(R.string.script_share_failed, it.message ?: it.javaClass.simpleName) }
                    linking = false
                }
            }
            val fits = text.length <= MESSAGE_MAX
            WayRow(stringResource(R.string.script_share_message), stringResource(R.string.script_share_message_hint), if (fits) "" else stringResource(R.string.script_share_too_long), enabled = fits) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                context.startActivity(Intent.createChooser(send, context.getString(R.string.script_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                onDismiss()
            }
            WayRow(stringResource(R.string.script_share_copy), stringResource(R.string.script_share_copy_hint), "", enabled = fits) {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(list.firstOrNull()?.name.orEmpty(), text))
                Toast.makeText(context, if (list.size == 1) context.getString(R.string.script_copied) else context.resources.getQuantityString(R.plurals.script_copied_many, list.size, list.size), Toast.LENGTH_SHORT).show()
                onDismiss()
            }
            failure?.let { Text(it, style = AppType.xs, color = colors.destructive, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        }
    }
}

@Composable
private fun WayRow(title: String, hint: String, note: String, enabled: Boolean = true, external: Boolean = false, onClick: () -> Unit) {
    val colors = appColors
    Row(
        Modifier.fillMaxWidth().pressable(if (enabled) onClick else ({}), shape = RectangleShape, pressedScale = 1f).padding(start = 16.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = AppType.smMedium, color = if (enabled) colors.foreground else colors.mutedForeground)
                if (external) AppIcon(R.drawable.ic_external, tint = colors.mutedForeground, size = 13.dp)
            }
            Text(hint, style = AppType.xs, color = colors.mutedForeground)
        }
        if (note.isNotEmpty()) Text(note, style = AppType.xs, color = colors.mutedForeground)
    }
}

/** The script's name made safe for file systems, or "scripts" for several. */
private fun fileName(list: List<Script>): String {
    val name = list.singleOrNull()?.name?.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")?.trim()?.take(60)?.ifEmpty { null } ?: "scripts"
    return "$name.json"
}

/** Intent text travels in one binder transaction (1 MB max); longer text goes only as a file. */
private const val MESSAGE_MAX = 200_000

/**
 * Picks a file of scripts ([ScriptShareSheet]'s, or any text containing scripts) and adds them as new; [onAdded] gets
 * them (none: a toast says the file had no script).
 */
@Composable
internal fun rememberScriptFilePicker(scripts: Scripts, onAdded: (List<Script>) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) { readText(context, uri) }
            val added = text?.let(scripts::import).orEmpty()
            if (added.isEmpty()) Toast.makeText(context, R.string.script_file_bad, Toast.LENGTH_SHORT).show() else onAdded(added)
        }
    }
    return { runCatching { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) } }
}

/** Toast for scripts added from a file, a message or another app. */
internal fun toastAdded(context: Context, added: List<Script>) {
    val text = if (added.size == 1) context.getString(R.string.script_added_one, added.single().name) else context.resources.getQuantityString(R.plurals.script_added_many, added.size, added.size)
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

/** A shared file's text, up to [MAX_TEXT] bytes; null if unreadable or longer. Blocking. */
internal fun readText(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { input ->
        val bytes = readUpTo(input, MAX_TEXT + 1)
        if (bytes.size > MAX_TEXT) null else String(bytes, Charsets.UTF_8)
    }
}.getOrNull()

/** Up to [limit] bytes of [input] (InputStream.readNBytes needs Android 13). */
private fun readUpTo(input: java.io.InputStream, limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val read = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

/**
 * The text of a file another app hands over (a messenger, a file manager) if it is JSON (scripts or settings) rather than
 * a modem log; null otherwise, and a log goes on to the modem pages. Only the first bytes of other types are read.
 * Blocking, short.
 */
internal fun sentJson(context: Context, uri: Uri, type: String?): String? = runCatching {
    if (type != "application/json") {
        val head = context.contentResolver.openInputStream(uri)?.use { readUpTo(it, 64) } ?: return null
        val first = String(head, Charsets.UTF_8).firstOrNull { !it.isWhitespace() && it != '﻿' }
        if (first != '{' && first != '[') return null
    }
    readText(context, uri)
}.getOrNull()

/** Scripts from outside (a file opened with Efira, a link) awaiting confirmation in [AddScriptsSheet]. */
object IncomingScripts {
    val pending = MutableStateFlow<List<Script>?>(null)
}

/** Queues scripts from a handed-over file ([sentJson]) for confirmation ([IncomingScripts]). False if none. */
internal fun openSentScripts(scripts: Scripts, text: String): Boolean {
    val found = scripts.read(text)
    if (found.isEmpty()) return false
    IncomingScripts.pending.value = found
    return true
}

/**
 * Confirms scripts from outside ([IncomingScripts]) over any page. Steps are shown in full, hosts, addresses and
 * numbers included, since a call step calls whatever number it holds. Added after the existing scripts; nothing runs.
 */
@Composable
fun AddScriptsSheet(scripts: Scripts) {
    val colors = appColors
    val context = LocalContext.current
    val pending by IncomingScripts.pending.collectAsStateWithLifecycle()
    // Kept while the sheet slides away, so it doesn't go blank.
    val last = remember { mutableStateOf<List<Script>>(emptyList()) }
    pending?.let { last.value = it }
    val list = last.value
    GlassModalSheet(pending != null, { IncomingScripts.pending.value = null }, cornerRadius = 14.dp) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp)) {
            Text(
                if (list.size == 1) stringResource(R.string.script_add_one) else pluralStringResource(R.plurals.script_add_many, list.size, list.size),
                style = AppType.base.copy(fontWeight = FontWeight(500)), color = colors.foreground,
            )
            Text(stringResource(R.string.script_add_note), style = AppType.xs, color = colors.mutedForeground)
        }
        Hairline(colors.border)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            for (script in list) {
                Text(script.name.ifBlank { "—" }, style = AppType.smMedium, color = colors.foreground, modifier = Modifier.padding(top = 8.dp))
                Text(
                    listOfNotNull(scriptLine(script).ifEmpty { null }, if (script.cellularOnly) stringResource(R.string.speed_option_cellular) else null).joinToString(" · "),
                    style = AppType.xs, color = colors.mutedForeground,
                )
                StepLines(script.steps, 0)
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppButton(stringResource(R.string.script_add_cancel), { IncomingScripts.pending.value = null }, Modifier.weight(1f), kind = ButtonKind.OUTLINE, height = 42.dp)
            AppButton(
                stringResource(R.string.script_add_go),
                {
                    val added = scripts.add(list)
                    IncomingScripts.pending.value = null
                    toastAdded(context, added)
                },
                Modifier.weight(1f), height = 42.dp, icon = R.drawable.ic_plus,
            )
        }
    }
}

/** A script's steps, a group's nested under it, each as its kind and settings. */
@Composable
private fun StepLines(steps: List<ScriptStep>, depth: Int) {
    val colors = appColors
    steps.forEachIndexed { index, step ->
        Row(Modifier.padding(start = (depth * 16).dp, top = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppIcon(kindIcon(step.kind), tint = colors.mutedForeground, size = 14.dp)
            val title = if (step.kind == StepKind.GROUP) step.name.ifBlank { kindName(step.kind) } else kindName(step.kind)
            Text(
                "${index + 1}. $title" + stepLine(step).let { if (it.isEmpty()) "" else " · $it" },
                style = AppType.xs, color = colors.foreground, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (step.kind == StepKind.GROUP && depth < 3) StepLines(step.steps, depth + 1)
    }
}

private const val MAX_TEXT = 16 * 1024 * 1024
