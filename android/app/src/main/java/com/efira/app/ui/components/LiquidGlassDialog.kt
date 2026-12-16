package com.efira.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.efira.app.core.GlassMaterialMode
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.LocalGlassMaterial
import com.efira.app.ui.theme.LocalLiquidOpacity
import com.efira.app.ui.theme.appColors

/**
 * Unified Liquid Glass modal dialog with specular top sheen, adjustable translucency,
 * and optional secondary + highlighted primary action buttons.
 */
@Composable
fun LiquidGlassDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    dismissText: String? = null,
    onDismissAction: (() -> Unit)? = null,
) {
    val colors = appColors
    val isLiquid = LocalGlassMaterial.current == GlassMaterialMode.LIQUID
    val opacity = LocalLiquidOpacity.current
    val shape = RoundedCornerShape(18.dp)

    val bgAlpha = if (isLiquid) {
        (opacity + 0.08f).coerceIn(0.60f, 0.94f)
    } else {
        0.97f
    }
    val surfaceColor = if (colors.isDark) Color(0xFF111626).copy(alpha = bgAlpha) else Color(0xFFFCFDFF).copy(alpha = (bgAlpha + 0.04f).coerceAtMost(0.97f))
    val borderColor = colors.border

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = 14.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.42f else 0.16f),
                    spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.42f else 0.16f),
                )
                .clip(shape)
                .background(surfaceColor, shape)
                .border(1.dp, borderColor, shape),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Text(
                    text = title,
                    style = AppType.lg.copy(fontWeight = FontWeight.Bold),
                    color = colors.foreground,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = message,
                    style = AppType.sm,
                    color = colors.foreground.copy(alpha = 0.88f),
                )
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (dismissText != null) {
                        AppButton(
                            text = dismissText,
                            onClick = { (onDismissAction ?: onDismiss).invoke() },
                            kind = ButtonKind.OUTLINE,
                            height = 38.dp,
                        )
                    }
                    AppButton(
                        text = confirmText,
                        onClick = onConfirm,
                        kind = ButtonKind.PRIMARY,
                        height = 38.dp,
                    )
                }
            }
        }
    }
}
