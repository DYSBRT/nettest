package com.efira.app.links

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.ui.components.ButtonKind
import com.efira.app.ui.components.GlassModalSheet
import com.efira.app.ui.components.AppButton
import com.efira.app.ui.components.AppTextField
import com.efira.app.ui.settings.FieldLabel
import com.efira.app.ui.settings.Segment
import com.efira.app.ui.settings.Segmented
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** A log to upload: its source ([uri], [size] bytes), its name on the site, and whether it is the anonymous copy. */
class MlogOutgoing(val uri: Uri, val size: Long, val name: String, val anonymous: Boolean)

/** Uploads a modem log via [MlogLink]; dismissing the sheet cancels a running upload. */
@Composable
fun MlogLinkSheet(outgoing: MlogOutgoing?, onDismiss: () -> Unit) {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shown = remember { mutableStateOf<MlogOutgoing?>(null) }
    outgoing?.let { shown.value = it }
    var password by remember(outgoing) { mutableStateOf(MlogLink.suggestedPassword()) }
    var keep by remember(outgoing) { mutableIntStateOf(MlogLink.keepHours(context)) }
    var sending by remember(outgoing) { mutableStateOf<Float?>(null) }
    var link by remember(outgoing) { mutableStateOf<MlogLink.Link?>(null) }
    var failure by remember(outgoing) { mutableStateOf<String?>(null) }
    var deleting by remember(outgoing) { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun stop() {
        job?.cancel()
        job = null
        sending = null
    }
    LaunchedEffect(outgoing) { if (outgoing == null) stop() }

    GlassModalSheet(outgoing != null, onDismiss, cornerRadius = 14.dp) {
        val item = shown.value ?: return@GlassModalSheet
        Text(
            stringResource(R.string.mlog_link_title),
            style = AppType.base.copy(fontWeight = FontWeight(500)), color = colors.foreground,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        )
        Hairline(colors.border)
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val made = link
            if (made == null) {
                Text(stringResource(R.string.mlog_link_about), style = AppType.xs, color = colors.mutedForeground)
                if (item.anonymous) Text(stringResource(R.string.mlog_link_goes_anonymous), style = AppType.xs, color = colors.mutedForeground)
                else Text(stringResource(R.string.mlog_link_goes_recorded), style = AppType.xs, color = colors.amber)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FieldLabel(stringResource(R.string.mlog_link_keep))
                    val labels = listOf(R.string.mlog_link_keep_1h, R.string.mlog_link_keep_12h, R.string.mlog_link_keep_day, R.string.mlog_link_keep_week, R.string.mlog_link_keep_14d)
                    Segmented(
                        MlogLink.KEEP_HOURS.zip(labels) { hours, label -> Segment(hours, stringResource(label)) }, keep,
                        { keep = it; MlogLink.setKeepHours(context, it) }, Modifier.fillMaxWidth(), enabled = sending == null,
                    )
                }
                AppTextField(
                    password, { password = it; failure = null }, stringResource(R.string.mlog_link_password), Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                    enabled = sending == null,
                )
                val ok = MlogLink.passwordOk(password)
                when {
                    failure != null -> Text(failure!!, style = AppType.xs, color = colors.destructive)
                    !ok && password.isNotEmpty() -> Text(stringResource(R.string.mlog_link_password_short), style = AppType.xs, color = colors.mutedForeground)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppButton(stringResource(R.string.mlog_link_cancel), { if (sending != null) stop() else onDismiss() }, kind = ButtonKind.OUTLINE, height = 38.dp)
                    val progress = sending
                    AppButton(
                        when {
                            progress == null -> stringResource(R.string.mlog_link_upload)
                            progress < 1f -> stringResource(R.string.mlog_link_sending, (progress * 100).toInt().coerceIn(0, 99))
                            else -> stringResource(R.string.mlog_link_checking)
                        },
                        {
                            failure = null
                            sending = 0f
                            val chosen = password
                            job = scope.launch {
                                try {
                                    link = withContext(Dispatchers.IO) {
                                        MlogLink.upload(context.applicationContext, item.uri, item.size, item.name, chosen, keep) { sending = it }
                                    }
                                } catch (stopped: CancellationException) {
                                    throw stopped
                                } catch (wrong: Exception) {
                                    failure = context.getString(R.string.mlog_link_failed, wrong.message ?: wrong.javaClass.simpleName)
                                } finally {
                                    sending = null
                                    job = null
                                }
                            }
                        },
                        enabled = progress == null && ok, height = 38.dp,
                    )
                }
            } else {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(made.url, style = AppType.smMedium, color = colors.foreground)
                        Text(stringResource(R.string.mlog_link_password) + ": " + password, style = AppType.sm, color = colors.foreground)
                    }
                }
                Text(
                    stringResource(R.string.mlog_link_made, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(made.expires))),
                    style = AppType.xs, color = colors.mutedForeground,
                )
                failure?.let { Text(it, style = AppType.xs, color = colors.destructive) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppButton(stringResource(R.string.mlog_link_share), {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, made.url)
                        context.startActivity(Intent.createChooser(send, context.getString(R.string.mlog_link_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }, height = 38.dp)
                    AppButton(stringResource(R.string.mlog_link_copy_password), {
                        val clip = ClipData.newPlainText(context.getString(R.string.mlog_link_password), password)
                        // Android 13+ hides a sensitive clip in its preview.
                        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                        Toast.makeText(context, R.string.mlog_link_password_copied, Toast.LENGTH_SHORT).show()
                    }, kind = ButtonKind.OUTLINE, height = 38.dp)
                }
                AppButton(stringResource(R.string.mlog_link_delete), {
                    deleting = true
                    failure = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { MlogLink.delete(context.applicationContext, made) }
                            Toast.makeText(context, R.string.mlog_link_deleted, Toast.LENGTH_SHORT).show()
                            onDismiss()
                        } catch (stopped: CancellationException) {
                            throw stopped
                        } catch (wrong: Exception) {
                            failure = context.getString(R.string.mlog_link_delete_failed, wrong.message ?: wrong.javaClass.simpleName)
                        } finally {
                            deleting = false
                        }
                    }
                }, kind = ButtonKind.GHOST, loading = deleting, enabled = !deleting, height = 38.dp)
            }
        }
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.ime.exclude(WindowInsets.navigationBars)))
    }
}
