package com.efira.app.ui.modem

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.qc.ComboBand
import com.efira.app.modem.qc.ComboRate
import com.efira.app.modem.qc.Qam1024
import com.efira.app.modem.qc.TddFrame
import com.efira.app.modem.qc.TddFrames
import com.efira.app.ui.components.GlassModalSheet
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.components.pressable
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlin.math.roundToInt

/**
 * Compose view of what peak rates are counted with — TDD frames and 1024-QAM ([Qam1024]): loaded once, [version]
 * bumped on each choice.
 */
internal object PeakChoices {
    private var loaded = false
    val version = mutableIntStateOf(0)

    /** Read where rates are computed, so they recompute after a choice. */
    @Composable
    fun current(): Int {
        val context = LocalContext.current
        if (!loaded) {
            TddFrames.load(context.applicationContext)
            Qam1024.load(context.applicationContext)
            loaded = true
        }
        return version.intValue
    }
}

/** Distinct TDD bands of [combos], LTE first, then by number. */
internal fun tddBands(combos: List<CaCombo>): List<ComboBand> =
    combos.asSequence().flatMap { it.bands }.filter { ComboRate.frame(it) != null }.distinctBy { TddFrames.key(it) }
        .sortedWith(compareBy({ it.nr }, { it.band })).toList()

/** "74 % down · 20 % up"; [TddFrame.MAX] uses its own text. */
private fun shares(frame: TddFrame): String =
    if (frame == TddFrame.MAX) frame.detail else "${(frame.down * 100).roundToInt()} % down · ${(frame.up * 100).roundToInt()} % up"

/** Picks the frame each TDD band's rates use ([TddFrames]). A choice applies to every list and persists. */
@Composable
internal fun TddSheet(visible: Boolean, onDismiss: () -> Unit, bands: List<ComboBand>) {
    val colors = appColors
    val context = LocalContext.current
    var open by remember { mutableStateOf<String?>(null) }
    @Suppress("UNUSED_VARIABLE") val version = PeakChoices.current()
    val most = stringResource(R.string.modem_caps_tdd_most)
    GlassModalSheet(visible, onDismiss, cornerRadius = 14.dp) {
        Text(
            stringResource(R.string.modem_caps_tdd_title), style = AppType.base.copy(fontWeight = FontWeight(500)), color = colors.foreground,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
        )
        Text(
            stringResource(R.string.modem_caps_tdd_hint), style = AppType.xs, color = colors.mutedForeground,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
        )
        Hairline(colors.border)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            for (band in bands) {
                val key = TddFrames.key(band)
                val now = TddFrames.of(band)
                val default = TddFrames.default(band)
                val expanded = open == key
                val turn by animateFloatAsState(if (expanded) 180f else 0f, spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow), label = "tdd-band")
                Row(
                    Modifier.fillMaxWidth().pressable({ open = if (expanded) null else key }, shape = RectangleShape, pressedScale = 1f)
                        .padding(start = 16.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(key, style = AppType.smMedium, color = colors.foreground, modifier = Modifier.width(48.dp))
                    AnimatedContent(
                        now, Modifier.weight(1f),
                        transitionSpec = { (TURN_IN togetherWith TURN_OUT).using(SizeTransform(clip = false)) },
                        label = "tdd-frame",
                    ) { shown ->
                        Column(Modifier.fillMaxWidth()) {
                            Text(shown.title, style = AppType.sm, color = colors.foreground)
                            Text(shares(shown) + if (shown == default) " · $most" else "", style = AppType.xs, color = colors.mutedForeground)
                        }
                    }
                    AppIcon(R.drawable.ic_arrow_down, Modifier.rotate(turn), tint = colors.mutedForeground, size = 14.dp)
                }
                AnimatedVisibility(expanded, enter = UNFOLD, exit = FOLD) {
                    Column(Modifier.fillMaxWidth()) {
                        for (frame in TddFrames.choices(band)) {
                            Row(
                                Modifier.fillMaxWidth().pressable({
                                    TddFrames.choose(context.applicationContext, key, frame, default)
                                    PeakChoices.version.intValue++
                                }, shape = RectangleShape, pressedScale = 1f).padding(start = 28.dp, end = 16.dp, top = 7.dp, bottom = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                val checked by animateFloatAsState(if (frame == now) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium), label = "tdd-check")
                                Box(Modifier.width(16.dp).graphicsLayer {
                                    alpha = checked.coerceIn(0f, 1f)
                                    scaleX = 0.5f + 0.5f * checked
                                    scaleY = 0.5f + 0.5f * checked
                                }) { AppIcon(R.drawable.ic_check, tint = ModemInk.nr, size = 16.dp) }
                                Column(Modifier.weight(1f)) {
                                    Text(frame.title + if (frame == default) " · $most" else "", style = AppType.sm, color = colors.foreground)
                                    Text(if (frame == TddFrame.MAX) frame.detail else frame.detail + " · " + shares(frame), style = AppType.xs, color = colors.mutedForeground)
                                }
                            }
                        }
                        Hairline(colors.border.copy(alpha = colors.border.alpha * 0.5f))
                    }
                }
            }
            AnimatedVisibility(TddFrames.chosen.isNotEmpty(), enter = UNFOLD, exit = FOLD) {
                Text(
                    stringResource(R.string.modem_caps_tdd_reset), style = AppType.smMedium, color = ModemInk.nr,
                    modifier = Modifier.fillMaxWidth().pressable({
                        TddFrames.reset(context.applicationContext)
                        PeakChoices.version.intValue++
                    }, shape = RectangleShape, pressedScale = 1f).padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}

/** Space opens first, rows fade in slightly behind. */
private val UNFOLD = expandVertically(spring(dampingRatio = 1f, stiffness = 400f, visibilityThreshold = IntSize.VisibilityThreshold)) +
    fadeIn(tween(220, delayMillis = 60))
private val FOLD = shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f, visibilityThreshold = IntSize.VisibilityThreshold)) + fadeOut(tween(140))

private val TURN_IN = slideInVertically(tween(220)) { it / 3 } + fadeIn(tween(220, delayMillis = 40))
private val TURN_OUT = slideOutVertically(tween(180)) { -it / 3 } + fadeOut(tween(140))
