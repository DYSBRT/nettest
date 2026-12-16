package com.efira.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Press feedback in addition to [pressable]'s motion: the pressed shape (the clip before the clickable) tinted with the
 * text colour, fading in over 150 ms and out over 220 ms. Replaces Material's ripple, whose wave has sparkles since
 * Android 12.
 *
 * [mark] draws the tint itself, behind the content and unclipped, for rows whose selected state uses the same function
 * so pressed and selected share one outline. Pass a stable reference (a top-level val): it is part of the indication's
 * equality.
 */
@Composable
fun pressTint(mark: (DrawScope.(Color) -> Unit)? = null): Indication {
    val colors = appColors
    val tint = colors.foreground.copy(alpha = if (colors.isDark) 0.1f else 0.07f)
    return remember(tint, mark) { PressTint(tint, mark) }
}

/** [pressTint] of a full-width row: a rounded shape inset from its edges, so it never meets the hairlines between rows. */
@Composable
fun rowPressTint(): Indication = pressTint(RowTint)

/** Inset [ROW_SIDE] × [ROW_END], corners [ROW_CORNER]. */
private val RowTint: DrawScope.(Color) -> Unit = { ink ->
    val side = ROW_SIDE.toPx()
    val end = ROW_END.toPx()
    drawRoundRect(ink, Offset(side, end), Size(size.width - side * 2, size.height - end * 2), CornerRadius(ROW_CORNER.toPx()))
}

private val ROW_SIDE = 6.dp
private val ROW_END = 3.dp

/** Settings cards' 18 dp corner less the 6 dp inset, so a first or last row's tint follows the card. */
private val ROW_CORNER = 12.dp

private class PressTint(private val tint: Color, private val mark: (DrawScope.(Color) -> Unit)?) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressTintNode(interactionSource, tint, mark)

    override fun equals(other: Any?): Boolean = other is PressTint && other.tint == tint && other.mark === mark

    override fun hashCode(): Int = 31 * tint.hashCode() + (mark?.hashCode() ?: 0)
}

private class PressTintNode(
    private val source: InteractionSource,
    private val tint: Color,
    private val mark: (DrawScope.(Color) -> Unit)?,
) : Modifier.Node(), DrawModifierNode {
    private val shown = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            val presses = mutableListOf<PressInteraction.Press>()
            var motion: Job? = null
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> presses += interaction
                    is PressInteraction.Release -> presses -= interaction.press
                    is PressInteraction.Cancel -> presses -= interaction.press
                    else -> return@collect
                }
                val before = motion
                motion = if (presses.isNotEmpty()) {
                    before?.cancel()
                    launch { shown.animateTo(1f, tween(IN_MS, easing = LinearOutSlowInEasing)) { invalidateDraw() } }
                } else {
                    // A tap shorter than the fade-in still shows the full tint before fading out.
                    launch {
                        before?.join()
                        shown.animateTo(0f, tween(OUT_MS, easing = LinearOutSlowInEasing)) { invalidateDraw() }
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val strength = shown.value
        val ink = tint.copy(alpha = tint.alpha * strength)
        if (mark != null) {
            if (strength > 0f) mark.invoke(this, ink)
            drawContent()
        } else {
            drawContent()
            if (strength > 0f) drawRect(ink)
        }
    }
}

private const val IN_MS = 150
private const val OUT_MS = 220
