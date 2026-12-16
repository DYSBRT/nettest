package com.efira.app.ui.modem

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.efira.app.R
import com.efira.app.ui.components.AppIcon
import com.efira.app.modem.qc.CaComboSet
import com.efira.app.ui.components.GlassModalSheet
import com.efira.app.ui.components.pressable
import com.efira.app.ui.settings.Segment
import com.efira.app.ui.settings.Segmented
import com.efira.app.ui.settings.Spinner
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Ways to share the combinations. */
private enum class ShareKind {
    SUMMARY, MESSAGE, TEXT, TABLE, PAGE,
    LINK, // a link on efira.app (links/ComboLink)
    LOGS,
    HEX, // a UE Capability Information's containers as one message (ComboSent.message)
}

/** A share result: text for a message, or a file with its MIME type and a caption. */
private sealed class Outgoing {
    class Message(val text: String) : Outgoing()
    class Attached(val file: File, val type: String, val caption: String) : Outgoing()
}

/**
 * Shares the combinations ([shown]: the filtered rows) or the modem's own logs ([sources]: Qualcomm packets in hex,
 * Shannon files, zipped). [source]: where lists that are not this phone's modem lists come from (a UE Capability
 * Information in a log); null: this phone's modem.
 *
 * Anything long goes as a file (cache/share, via the app's FileProvider): text inside the Intent rides one binder
 * transaction of at most 1 MB, and the 7808 EN-DC combinations of a Snapdragon 8 Gen 2 come to 1.4 MB, which throws
 * TransactionTooLargeException or, near the limit, silently opens nothing.
 */
@Composable
internal fun ComboShareSheet(visible: Boolean, onDismiss: () -> Unit, set: CaComboSet?, shown: ComboShown?, sources: List<Pair<String, ByteArray>>, source: ComboSource? = null) {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = stringResource(R.string.app_name)
    var picked by remember(visible) { mutableStateOf(if (shown?.narrowed == true) ComboScope.FOUND else ComboScope.ALL) }
    // The filtered set may be gone when the sheet reopens (search cleared).
    val what = if (picked == ComboScope.FOUND && shown?.narrowed != true) ComboScope.ALL else picked
    var making by remember { mutableStateOf<ShareKind?>(null) }
    var failure by remember(visible) { mutableStateOf<String?>(null) }
    // Each option's size, computed in the background on open: message lines and bytes.
    var sizes by remember { mutableStateOf<Map<ShareKind, Pair<Int, Long>>>(emptyMap()) }

    LaunchedEffect(visible, set, shown, what, source) {
        sizes = emptyMap()
        if (!visible || set == null) return@LaunchedEffect
        sizes = withContext(Dispatchers.Default) {
            val maker = Maker(context, app, set, shown, what, sources, source)
            ShareKind.entries.filter { maker.offers(it) }.associateWith { maker.size(it) }
        }
    }

    // Shared rates count TDD bands with the chosen frames (TddSheet).
    PeakChoices.current()
    GlassModalSheet(visible, onDismiss, cornerRadius = 14.dp) {
        set ?: return@GlassModalSheet
        Text(
            stringResource(R.string.modem_caps_share_title), style = AppType.base.copy(fontWeight = FontWeight(500)), color = colors.foreground,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        )
        Hairline(colors.border)
        if (!set.empty && shown != null) {
            val options = buildList {
                add(Segment(ComboScope.ALL, stringResource(R.string.modem_caps_share_all)))
                add(Segment(ComboScope.LIST, shown.name))
                if (shown.narrowed) add(Segment(ComboScope.FOUND, stringResource(R.string.modem_caps_share_found, shown.rows.size)))
            }
            Segmented(options, what, { picked = it }, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
        }
        Column(Modifier.padding(top = 4.dp, bottom = 10.dp)) {
            val maker = remember(set, shown, what, sources, source) { Maker(context, app, set, shown, what, sources, source) }
            for (kind in ShareKind.entries) {
                if (!maker.offers(kind)) continue
                val size = sizes[kind]
                val note = when {
                    size == null -> ""
                    kind == ShareKind.SUMMARY || (kind == ShareKind.MESSAGE && size.first > 0) -> pluralStringResource(R.plurals.modem_caps_share_lines, size.first, size.first)
                    kind == ShareKind.MESSAGE -> stringResource(R.string.modem_caps_share_as_file, Formatter.formatShortFileSize(context, size.second))
                    kind == ShareKind.LINK -> ""
                    else -> Formatter.formatShortFileSize(context, size.second)
                }
                WayRow(title(kind), hint(kind, sources.isNotEmpty()), note, making == kind, enabled = making == null, external = kind == ShareKind.LINK) {
                    making = kind
                    failure = null
                    scope.launch {
                        try {
                            val out = withContext(Dispatchers.IO) { maker.make(kind) }
                            send(context, out)
                            onDismiss()
                        } catch (wrong: Exception) {
                            failure = context.getString(R.string.modem_caps_share_failed, wrong.message ?: wrong.javaClass.simpleName)
                        } finally {
                            making = null
                        }
                    }
                }
            }
            failure?.let { Text(it, style = AppType.xs, color = colors.destructive, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        }
    }
}

@Composable
private fun title(kind: ShareKind): String = stringResource(
    when (kind) {
        ShareKind.SUMMARY -> R.string.modem_caps_share_summary
        ShareKind.MESSAGE -> R.string.modem_caps_share_message
        ShareKind.TEXT -> R.string.modem_caps_share_text
        ShareKind.TABLE -> R.string.modem_caps_share_table
        ShareKind.PAGE -> R.string.modem_caps_share_page
        ShareKind.LINK -> R.string.combo_link
        ShareKind.LOGS -> R.string.modem_caps_share_logs
        ShareKind.HEX -> R.string.modem_caps_share_hex
    },
)

@Composable
private fun hint(kind: ShareKind, files: Boolean): String = stringResource(
    when (kind) {
        ShareKind.SUMMARY -> R.string.modem_caps_share_summary_hint
        ShareKind.MESSAGE -> R.string.modem_caps_share_message_hint
        ShareKind.TEXT -> R.string.modem_caps_share_text_hint
        ShareKind.TABLE -> R.string.modem_caps_share_table_hint
        ShareKind.PAGE -> R.string.modem_caps_share_page_hint
        ShareKind.LINK -> R.string.combo_link_hint
        ShareKind.LOGS -> if (files) R.string.modem_caps_share_files_hint else R.string.modem_caps_share_logs_hint
        ShareKind.HEX -> R.string.modem_caps_share_hex_hint
    },
)

@Composable
private fun WayRow(title: String, hint: String, note: String, busy: Boolean, enabled: Boolean, external: Boolean = false, onClick: () -> Unit) {
    val colors = appColors
    Row(
        Modifier.fillMaxWidth().pressable(if (enabled) onClick else ({}), shape = RectangleShape, pressedScale = 1f).padding(start = 16.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = AppType.smMedium, color = colors.foreground)
                if (external) AppIcon(R.drawable.ic_external, tint = colors.mutedForeground, size = 13.dp)
            }
            Text(hint, style = AppType.xs, color = colors.mutedForeground)
        }
        Box(contentAlignment = Alignment.CenterEnd) {
            if (busy) Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { Spinner(colors.mutedForeground) }
            else Text(note, style = AppType.xs, color = colors.mutedForeground)
        }
    }
}

/** Builds each share option for the lists in [what]; the texts come from ComboShareText. */
private class Maker(
    private val context: Context,
    app: String,
    private val set: CaComboSet,
    shown: ComboShown?,
    private val what: ComboScope,
    private val sources: List<Pair<String, ByteArray>>,
    given: ComboSource?,
) {
    private val source = given ?: ComboSource(
        app,
        listOf(android.os.Build.MANUFACTURER.replaceFirstChar { it.uppercase() }, android.os.Build.MODEL).filter { it.isNotBlank() }.joinToString(" "),
        android.os.Build.getRadioVersion()?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.distinct()?.joinToString(", ").orEmpty(),
        set.at,
        set.files.joinToString(", ").ifEmpty { listOfNotNull(set.lteVersion?.let { "0xB0CD v$it" }, set.nrVersion?.let { "0xB826 v$it" }).joinToString(", ") },
        android.os.Build.MODEL,
    )
    private val parts = ComboShareText.parts(set, what, shown)
    private val filter = if (what == ComboScope.FOUND) shown?.filter.orEmpty() else ""

    /** Whether an option has content: list options when there are lists, logs when there are any. */
    fun offers(kind: ShareKind): Boolean = when (kind) {
        ShareKind.TEXT -> !set.empty || set.unknown.isNotEmpty()
        ShareKind.LOGS -> sources.isNotEmpty() || set.raw.isNotEmpty()
        ShareKind.HEX -> source.sent?.message != null
        else -> !set.empty
    }

    /** Message lines (0: sent as a file) and size in bytes. */
    fun size(kind: ShareKind): Pair<Int, Long> = when (kind) {
        ShareKind.SUMMARY, ShareKind.MESSAGE -> text(kind).let { if (it.length <= ComboShareText.MESSAGE_MAX) it.lines().size to it.length.toLong() else 0 to it.toByteArray().size.toLong() }
        ShareKind.LOGS -> if (sources.isNotEmpty()) 0 to sources.sumOf { it.second.size.toLong() } else 0 to text(kind).length.toLong()
        else -> 0 to text(kind).toByteArray().size.toLong()
    }

    private fun text(kind: ShareKind): String = when (kind) {
        ShareKind.SUMMARY -> ComboShareText.summary(source, set)
        ShareKind.MESSAGE -> ComboShareText.lines(source, parts, filter)
        ShareKind.TEXT -> ComboShareText.text(source, set, parts, filter)
        ShareKind.TABLE -> ComboShareText.csv(parts)
        ShareKind.PAGE -> ComboShareText.page(context.assets.open("combo_page.html").use { it.readBytes().decodeToString() }, source, parts, filter)
        ShareKind.LOGS -> ComboShareText.logs(source, set)
        ShareKind.LINK -> ComboShareText.upload(source, parts, filter)
        ShareKind.HEX -> source.sent?.message?.let(ComboShareText::messageHex).orEmpty()
    }

    /** Builds the option: a message, or a file written where the FileProvider serves files. Blocking. */
    fun make(kind: ShareKind): Outgoing {
        val caption = ComboShareText.caption(source, parts)
        if (kind == ShareKind.SUMMARY) return Outgoing.Message(text(kind))
        if (kind == ShareKind.LINK) return Outgoing.Message(caption + "\n" + com.efira.app.links.ComboLink.upload(context, text(kind)))
        if (kind == ShareKind.MESSAGE) text(kind).takeIf { it.length <= ComboShareText.MESSAGE_MAX }?.let { return Outgoing.Message(it) }
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        // Only the newest share is kept: the receiving app has read the previous one by now.
        dir.listFiles()?.forEach { it.delete() }
        val logs = kind == ShareKind.LOGS
        val name = ComboShareText.fileName(source.model, set.at, parts, what, if (logs) "modem-logs" else if (kind == ShareKind.HEX) "hex" else null, source.sent != null)
        if (logs && sources.isNotEmpty()) {
            val file = File(dir, "$name.zip")
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                for ((entry, bytes) in sources) {
                    zip.putNextEntry(ZipEntry(entry))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            return Outgoing.Attached(file, "application/zip", caption)
        }
        val (extension, type) = when (kind) {
            ShareKind.TABLE -> "csv" to "text/csv"
            ShareKind.PAGE -> "html" to "text/html"
            else -> "txt" to "text/plain"
        }
        val file = File(dir, "$name.$extension")
        file.writeText(text(kind))
        return Outgoing.Attached(file, type, caption)
    }
}

/** Hands the result to Android's share chooser. */
private fun send(context: Context, out: Outgoing) {
    val send = when (out) {
        is Outgoing.Message -> Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, out.text)
        is Outgoing.Attached -> {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", out.file)
            Intent(Intent.ACTION_SEND).setType(out.type)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, out.file.name)
                .putExtra(Intent.EXTRA_TEXT, out.caption)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .also { it.clipData = ClipData.newRawUri(out.file.name, uri) }
        }
    }
    context.startActivity(Intent.createChooser(send, context.getString(R.string.modem_caps_share_title)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
