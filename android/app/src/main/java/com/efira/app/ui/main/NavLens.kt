package com.efira.app.ui.main

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.efira.app.ui.modem.GlassLens
import com.efira.app.ui.modem.GlassLensLayer
import com.efira.app.ui.modem.IconPaths
import com.efira.app.ui.modem.lensInk
import com.efira.app.ui.theme.appColors

/** Apple App Store-style Liquid Glass lens size, icon size, and mark dot. */
private val LENS = 52.dp
internal val ICON = 23.dp
private val MARK = 3.5.dp
private val MARK_AT = 12.dp

/** A floating bar stop; [pick] runs on release over it, with [tap] true if the finger never left it. */
internal class NavStop(
    val key: String,
    val icon: IconPaths,
    val marked: Boolean = false,
    /** The mark's colour; amber (a lock is active) by default. */
    val markTint: androidx.compose.ui.graphics.Color? = null,
    val pick: (tap: Boolean) -> Unit,
)

/** The floating bar's lens (GlassLens); icons under it are drawn in the lens ink. */
@Composable
internal fun NavLensLayer(lens: GlassLens, stops: List<NavStop>, modifier: Modifier) {
    val colors = appColors
    val shown by rememberUpdatedState(stops)
    GlassLensLayer(lens, LENS, ICON / 2, modifier) { key, at, zoom ->
        val stop = shown.firstOrNull { it.key == key } ?: return@GlassLensLayer
        stop.icon.draw(this, at, Size(ICON.toPx(), ICON.toPx()), colors.lensInk, zoom)
        if (stop.marked) drawCircle(stop.markTint ?: colors.amber, MARK.toPx() * zoom, Offset(at.x + MARK_AT.toPx() * zoom, at.y - MARK_AT.toPx() * zoom))
    }
}
