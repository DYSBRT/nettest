package com.efira.app.ui.modem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.efira.app.core.SCC_STEPS
import com.efira.app.core.SccColors
import com.efira.app.core.SccTemplate
import com.efira.app.ui.theme.appColors

/** SCell colour transition, ms. */
internal const val SCC_GLIDE_MS = 320

/**
 * Animated SCell colours: any change (template, own colour, reset, another SIM's choice) glides every SCell to its new
 * colour through OKLab, continuing from the current colours if interrupted. Read it in the draw phase, so each step
 * only redraws.
 */
@Stable
internal class SccGlide(inks: List<Color>) {
    private class Leg(val from: List<Color>, val to: List<Color>) {
        val along = Animatable(0f)
    }

    private var leg by mutableStateOf(Leg(inks, inks))

    /** Current colour of SCell [slot], 1-based. */
    operator fun get(slot: Int): Color = leg.let { lerp(it.from[slot - 1], it.to[slot - 1], it.along.value) }

    suspend fun to(inks: List<Color>) {
        if (inks == leg.to) return
        val next = Leg((1..SCC_STEPS).map { this[it] }, inks)
        leg = next
        next.along.animateTo(1f, tween(SCC_GLIDE_MS, easing = FastOutSlowInEasing))
    }
}

/** Animated colours of [value] over template [of]. A theme change switches at once; the screen has its own fade. */
@Composable
internal fun rememberSccGlide(value: SccColors, of: SccTemplate = value.template): SccGlide {
    val dark = appColors.isDark
    val inks = remember(value, of, dark) { (1..SCC_STEPS).map { opaque(value.rgb(it, dark, of)) } }
    val glide = remember(dark) { SccGlide(inks) }
    LaunchedEffect(glide, inks) { glide.to(inks) }
    return glide
}
