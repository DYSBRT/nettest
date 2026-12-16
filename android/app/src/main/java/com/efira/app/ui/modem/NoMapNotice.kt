package com.efira.app.ui.modem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.MapGpu
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

/** [MapGpu.available], checked once and remembered. */
@Composable
fun rememberMapDrawable(): Boolean {
    val context = LocalContext.current
    return remember { MapGpu.available(context) }
}

/** Stands in for the map on a phone that cannot draw it ([MapGpu]); [action] goes under the message. */
@Composable
fun NoMapNotice(modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    val colors = appColors
    Box(modifier.background(colors.background), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 320.dp).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIcon(R.drawable.ic_map, tint = colors.mutedForeground, size = 32.dp)
            Text(stringResource(R.string.map_no_vulkan), style = AppType.sm, color = colors.mutedForeground, textAlign = TextAlign.Center)
            action()
        }
    }
}
