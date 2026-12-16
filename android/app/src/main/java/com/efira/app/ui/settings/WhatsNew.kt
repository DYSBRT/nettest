package com.efira.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.efira.app.BuildConfig
import com.efira.app.R
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import com.efira.app.update.Change
import com.efira.app.update.Updater
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Opens the channel's changelog (version.json "changes") only on a tap: nothing opens it automatically after an
 * update. Hidden until a changelog has been fetched.
 */
@Composable
internal fun WhatsNewRow(updater: Updater) {
    val colors = appColors
    val changes by updater.changes.collectAsStateWithLifecycle()
    val newest = changes.firstOrNull() ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    val newer = newest.code > BuildConfig.VERSION_CODE
    SettingsRow(
        stringResource(R.string.update_whats_new),
        onClick = { open = true },
        trailing = {
            Text(newest.label, style = AppType.sm.copy(fontFeatureSettings = "tnum"), color = if (newer) colors.primary else colors.mutedForeground, maxLines = 1)
            AppIcon(R.drawable.ic_arrow_right, tint = colors.mutedForeground, size = 15.dp)
        },
    )
    if (open) WhatsNewDialog(changes) { open = false }
}

/** The changelog, newest first, each build marked relative to the installed one. */
@Composable
internal fun WhatsNewDialog(changes: List<Change>, onDismiss: () -> Unit) {
    val colors = appColors
    SetDialog(
        stringResource(R.string.update_whats_new),
        description = null,
        onDismiss = onDismiss,
        footer = { SetButton(stringResource(R.string.action_close), onDismiss, Modifier.fillMaxWidth()) },
    ) {
        changes.forEach { change ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(change.label, style = AppType.smMedium.copy(fontFeatureSettings = "tnum"), color = colors.foreground)
                    when {
                        change.code > BuildConfig.VERSION_CODE -> SetBadge(stringResource(R.string.update_whats_new_newer))
                        change.code == BuildConfig.VERSION_CODE.toLong() -> SetBadge(stringResource(R.string.update_whats_new_installed), outline = true)
                    }
                    Text(dateOf(change.date), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.weight(1f), maxLines = 1)
                }
                change.notes.forEach { note ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("•", style = DescriptionStyle, color = colors.mutedForeground)
                        Text(note, style = DescriptionStyle, color = colors.foreground, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** "2026-11-21" → "21 Nov 2026"; anything else unchanged. */
private fun dateOf(date: String): String =
    runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)) }.getOrDefault(date)
