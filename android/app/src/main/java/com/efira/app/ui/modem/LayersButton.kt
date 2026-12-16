package com.efira.app.ui.modem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.ui.components.pressable
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Animates on every change of [open], including a dismiss outside the menu, like [HoldLockButton]'s shackle. */
@Composable
internal fun LayersButton(open: Boolean, onClick: () -> Unit, size: Dp = 40.dp) {
    val colors = appColors
    val motion = remember { LayersMotion(open) }
    LaunchedEffect(open) { motion.turn(open) }
    Box(
        // When filled, the button and its touch target shrink by the inset.
        Modifier.size(size).padding(if (open) LAYERS_FILL_INSET else 0.dp).pressable(onClick, shape = CircleShape, pressedScale = 0.9f)
            .drawBehind { if (motion.fill.value > 0f) drawCircle(colors.primary, (size / 2 - LAYERS_FILL_INSET).toPx(), alpha = motion.fill.value) },
        contentAlignment = Alignment.Center,
    ) {
        val glyph = remember { LayersGlyph() }
        Canvas(Modifier.size(20.dp), stringResource(R.string.modem_map_layers)) {
            glyph.draw(this, motion.spread.value, lerp(colors.foreground, colors.onPrimary, motion.fill.value))
        }
    }
}

/** Sheet spread and fill animations. */
@Stable
private class LayersMotion(private var open: Boolean) {
    /** Offset of the top and bottom sheets, in the icon's 24 units: positive apart, negative together. */
    val spread = Animatable(0f)

    /** Button fill, which also drives the icon's colour over it. */
    val fill = Animatable(if (open) 1f else 0f)

    suspend fun turn(to: Boolean) {
        if (to == open) return
        open = to
        coroutineScope {
            // Kicked from the current position, they swing out and back: peak at 0.09 s, settled by 0.5 s.
            launch { spread.animateTo(0f, spring(SPREAD_DAMPING, SPREAD_STIFFNESS), initialVelocity = if (to) OPEN_PUSH else -CLOSE_PUSH) }
            launch { fill.animateTo(if (to) 1f else 0f, tween(LAYERS_FILL_MS, easing = LinearOutSlowInEasing)) }
        }
    }
}

/** `ic_layers` (Hugeicons Layers01, MIT) as three separately drawn sheets. */
private class LayersGlyph {
    private val sheets = SHEETS.map { PathParser().parsePathString(it).toPath() }
    private val line = Stroke(1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)

    fun draw(scope: DrawScope, spread: Float, color: Color) = with(scope) {
        withTransform({ scale(size.width / 24f, size.height / 24f, Offset.Zero) }) {
            // Top sheet up by the spread, middle in place, bottom down.
            sheets.forEachIndexed { index, sheet -> translate(top = spread * (index - 1)) { drawPath(sheet, color, style = line) } }
        }
    }
}

private val SHEETS = listOf(
    "M8.64298 3.14559L6.93816 3.93362C4.31272 5.14719 3 5.75397 3 6.75C3 7.74603 4.31272 8.35281 6.93817 9.56638L8.64298 " +
        "10.3544C10.2952 11.1181 11.1214 11.5 12 11.5C12.8786 11.5 13.7048 11.1181 15.357 10.3544L17.0618 9.56638C19.6873 " +
        "8.35281 21 7.74603 21 6.75C21 5.75397 19.6873 5.14719 17.0618 3.93362L15.357 3.14559C13.7048 2.38186 12.8786 2 12 " +
        "2C11.1214 2 10.2952 2.38186 8.64298 3.14559Z",
    "M20.788 11.0972C20.9293 11.2959 21 11.5031 21 11.7309C21 12.7127 19.6873 13.3109 17.0618 14.5072L15.357 15.284C13.7048 " +
        "16.0368 12.8786 16.4133 12 16.4133C11.1214 16.4133 10.2952 16.0368 8.64298 15.284L6.93817 14.5072C4.31272 13.3109 " +
        "3 12.7127 3 11.7309C3 11.5031 3.07067 11.2959 3.212 11.0972",
    "M20.3767 16.2661C20.7922 16.5971 21 16.927 21 17.3176C21 18.2995 19.6873 18.8976 17.0618 20.0939L15.357 20.8707C13.7048 " +
        "21.6236 12.8786 22 12 22C11.1214 22 10.2952 21.6236 8.64298 20.8707L6.93817 20.0939C4.31272 18.8976 3 18.2995 3 " +
        "17.3176C3 16.927 3.20778 16.5971 3.62334 16.2661",
)

private val LAYERS_FILL_INSET = 2.dp
private const val LAYERS_FILL_MS = 160

/** ζ 0.5 at ω 14 rad/s: peaks at ~0.039 s × the push, overshoots back by a sixth of that, still by 0.5 s. */
private const val SPREAD_DAMPING = 0.5f
private const val SPREAD_STIFFNESS = 200f

/** Initial velocity, units/s: ~2 units apart on open (the stroke is 1.5), ~1.2 together on close. */
private const val OPEN_PUSH = 52f
private const val CLOSE_PUSH = 30f
