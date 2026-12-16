package com.efira.app.links

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.ui.components.ButtonKind
import com.efira.app.ui.components.GlassModalSheet
import com.efira.app.ui.components.AppButton
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.components.pressable
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Links as last read, so the group opens with them already in place. */
@Volatile
private var lastLinks: List<MlogLink.Link> = emptyList()

/** Links to logs made from this phone ([MlogLink.links]); empty when there are none. [refresh] re-reads them. */
@Composable
fun MlogLinksGroup(refresh: Int) {
    val colors = appColors
    val context = LocalContext.current
    var own by remember { mutableIntStateOf(0) }
    // Start with the last list read, so the first frame already has the links.
    var links by remember { mutableStateOf(lastLinks) }
    var acting by remember { mutableStateOf<MlogLink.Link?>(null) }
    LaunchedEffect(refresh, own) {
        links = withContext(Dispatchers.IO) { runCatching { MlogLink.links(context.applicationContext) }.getOrDefault(emptyList()) }
        lastLinks = links
    }
    // Keep the previous list drawn while the group collapses after the last link is gone.
    val kept = remember { mutableStateOf(links) }
    if (links.isNotEmpty()) kept.value = links
    AnimatedVisibility(
        links.isNotEmpty(),
        enter = expandVertically(tween(LINKS_MS)) + fadeIn(tween(LINKS_MS, delayMillis = 40)),
        exit = shrinkVertically(tween(LINKS_MS)) + fadeOut(tween(LINKS_MS / 2)),
        label = "mlog-links",
    ) {
        Column(Modifier.animateContentSize(tween(LINKS_MS))) {
            val links = kept.value
            Text(stringResource(R.string.mlog_links_group), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
            // Date and time: a link may expire within an hour.
            val dates = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            for (link in links) {
                Row(
                    Modifier.fillMaxWidth().pressable({ acting = link }, shape = RectangleShape, pressedScale = 1f).padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AppIcon(R.drawable.ic_link, tint = colors.mutedForeground, size = 18.dp)
                    Column(Modifier.weight(1f)) {
                        Text(link.name.ifEmpty { link.id }, style = AppType.smMedium, color = colors.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val until = if (link.expires > 0) stringResource(R.string.mlog_link_until, dates.format(Date(link.expires))) else null
                        Text(listOfNotNull(until, link.url.removePrefix("https://")).joinToString(" · "), style = AppType.xs, color = colors.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.size(40.dp).pressable({ acting = link }, shape = CircleShape, pressedScale = 0.9f), contentAlignment = Alignment.Center) {
                        AppIcon(R.drawable.ic_more, tint = colors.mutedForeground, size = 18.dp)
                    }
                }
            }
        }
    }
    MlogLinkActions(acting, { acting = null }) {
        acting = null
        own++
    }
}

@Composable
private fun MlogLinkActions(link: MlogLink.Link?, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shown = remember { mutableStateOf<MlogLink.Link?>(null) }
    link?.let { shown.value = it }
    var confirming by remember(link) { mutableStateOf(false) }
    var deleting by remember(link) { mutableStateOf(false) }
    var failure by remember(link) { mutableStateOf<String?>(null) }
    GlassModalSheet(link != null, onDismiss, cornerRadius = 14.dp) {
        val item = shown.value ?: return@GlassModalSheet
        Text(item.name.ifEmpty { item.id }, style = AppType.base.copy(fontWeight = FontWeight(500)), color = colors.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp))
        Hairline(colors.border)
        if (confirming) {
            Text(stringResource(R.string.mlog_link_delete_confirm, item.name.ifEmpty { item.id }), style = AppType.sm, color = colors.foreground, modifier = Modifier.padding(16.dp))
            failure?.let { Text(it, style = AppType.xs, color = colors.destructive, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) }
            Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppButton(stringResource(R.string.mlog_link_cancel), { confirming = false }, kind = ButtonKind.OUTLINE, height = 38.dp)
                AppButton(stringResource(R.string.mlog_link_delete), {
                    deleting = true
                    failure = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { MlogLink.delete(context.applicationContext, item) }
                            Toast.makeText(context, R.string.mlog_link_deleted, Toast.LENGTH_SHORT).show()
                            onDeleted()
                        } catch (stopped: CancellationException) {
                            throw stopped
                        } catch (wrong: Exception) {
                            failure = context.getString(R.string.mlog_link_delete_failed, wrong.message ?: wrong.javaClass.simpleName)
                        } finally {
                            deleting = false
                        }
                    }
                }, icon = R.drawable.ic_delete, loading = deleting, enabled = !deleting, height = 38.dp)
            }
            return@GlassModalSheet
        }
        Action(R.drawable.ic_share, stringResource(R.string.mlog_link_share)) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, item.url)
            context.startActivity(Intent.createChooser(send, context.getString(R.string.mlog_link_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onDismiss()
        }
        Action(R.drawable.ic_copy, stringResource(R.string.mlog_link_copy)) {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(item.name, item.url))
            Toast.makeText(context, R.string.mlog_link_copied, Toast.LENGTH_SHORT).show()
            onDismiss()
        }
        Action(R.drawable.ic_globe, stringResource(R.string.mlog_link_open)) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            onDismiss()
        }
        Action(R.drawable.ic_delete, stringResource(R.string.mlog_link_delete), destructive = true) { confirming = true }
        Text(stringResource(R.string.mlog_link_password_note), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun Action(icon: Int, title: String, destructive: Boolean = false, onClick: () -> Unit) {
    val colors = appColors
    Row(
        Modifier.fillMaxWidth().pressable(onClick, shape = RectangleShape, pressedScale = 1f).padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppIcon(icon, tint = if (destructive) colors.destructive else colors.foreground, size = 18.dp)
        Text(title, style = AppType.smMedium, color = if (destructive) colors.destructive else colors.foreground)
    }
}

/** Expand/collapse duration of the links group, ms. */
private const val LINKS_MS = 220
