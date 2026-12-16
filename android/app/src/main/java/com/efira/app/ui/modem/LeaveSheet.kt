package com.efira.app.ui.modem

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.ModemService
import com.efira.app.ui.components.ButtonKind
import com.efira.app.ui.components.GlassModalSheet
import com.efira.app.ui.components.AppButton
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

@Composable
internal fun LeaveSheet(visible: Boolean, onDismiss: () -> Unit) {
    val colors = appColors
    val context = LocalContext.current
    GlassModalSheet(visible, onDismiss, cornerRadius = 14.dp) {
        Text(
            stringResource(R.string.modem_exit_confirm), style = AppType.base.copy(fontWeight = FontWeight(500)), color = colors.foreground,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        )
        Hairline(colors.border)
        Text(stringResource(R.string.modem_leave_description), style = AppType.sm, color = colors.foreground, modifier = Modifier.padding(16.dp))
        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppButton(stringResource(R.string.modem_leave_background), {
                onDismiss()
                context.activity()?.moveTaskToBack(true)
            }, kind = ButtonKind.OUTLINE, height = 38.dp)
            AppButton(stringResource(R.string.modem_exit_button), {
                onDismiss()
                ModemService.exit(context)
            }, icon = R.drawable.ic_power_off, height = 38.dp)
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
