package com.efira.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.efira.app.ui.components.pressable
import com.efira.app.ui.glass.glass
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

/** A group's title above its card. */
@Composable
internal fun Group(title: String) {
    Text(title, style = GroupTitleStyle, color = appColors.mutedForeground, modifier = Modifier.padding(start = 4.dp, top = 22.dp, bottom = 7.dp))
}

/** The glass card (`--glass-background`), 14 dp corners by default; outlined only under [LocalCardOutline]. */
@Composable
internal fun Card(content: @Composable () -> Unit) = Card(14.dp, content)

@Composable
internal fun Card(corner: Dp, content: @Composable () -> Unit) {
    val colors = appColors
    val shape = RoundedCornerShape(corner)
    val outline = LocalCardOutline.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                colors.background.copy(
                    alpha = if (com.efira.app.ui.theme.LocalNachoBgActive.current) {
                        if (colors.isDark) 0.60f else 0.72f
                    } else {
                        if (colors.isDark) 0.5f else 0.56f
                    },
                ),
                shape,
            )
            .then(
                // The faint `--glass-border`.
                if (outline) Modifier.border(1.dp, colors.border.copy(alpha = colors.border.alpha * (if (colors.isDark) 0.44f else 0.42f)), shape)
                else Modifier,
            )
            .then(LocalCardFoot.current),
    ) { content() }
}

/** True keeps [Card] outlines; the modem pages set it so their tables stay boxed. */
internal val LocalCardOutline = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Added under a [Card]'s content; the modem pages use it to keep the last row of bars off the edge. */
internal val LocalCardFoot = androidx.compose.runtime.staticCompositionLocalOf<Modifier> { Modifier }

/** The hairline between a card's rows (`border-t`). */
@Composable
internal fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(appColors.border))
}

/** A setting with a switch on the right; the whole row toggles it. */
@Composable
internal fun SwitchRow(title: String, hint: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .pressable({ if (enabled) onChange(!checked) }, shape = RectangleShape, pressedScale = 1f)
            .padding(horizontal = 16.dp, vertical = ROW_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ROW_GAP),
    ) {
        Column(Modifier.weight(1f)) {
            RowTitle(title)
            if (hint != null) RowHint(plain(hint))
        }
        AppSwitch(checked, enabled, onToggle = { onChange(!checked) })
    }
}
