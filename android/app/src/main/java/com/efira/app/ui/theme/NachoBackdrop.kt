package com.efira.app.ui.theme

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.efira.app.core.NachoAccent
import com.efira.app.core.NachoMood
import kotlin.math.roundToInt

/**
 * High-performance cached Compose GPU backdrop rendering the ambient gradient mesh
 * and full-body Nachoneko artwork (696x1650, head-to-shoes) with zero per-frame allocations.
 */
@Composable
fun NachoBackdropLayer(
    enabled: Boolean,
    dark: Boolean,
    accent: NachoAccent,
    mood: NachoMood,
    alpha: Float,
    xPct: Float,
    yPct: Float,
    scalePct: Float,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val bmp: ImageBitmap? = remember(enabled, mood) {
        if (!enabled) return@remember null
        runCatching {
            context.assets.open(mood.asset).use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }.getOrNull()
    }

    val accentColor = Color(if (dark) accent.darkHex else accent.lightHex)
    val baseTop = if (dark) Color(0xFF0A0D16) else Color(0xFFEEF2FB)
    val baseBot = if (dark) Color(0xFF0E1322) else Color(0xFFF6F8FE)

    Spacer(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val bgBrush = Brush.verticalGradient(listOf(baseTop, baseBot))
                val orb1Center = Offset(size.width * 0.18f, size.height * 0.16f)
                val orb1Radius = size.width * 0.72f
                val orb1Brush = Brush.radialGradient(
                    colors = listOf(accentColor.copy(alpha = if (dark) 0.24f else 0.16f), Color.Transparent),
                    center = orb1Center,
                    radius = orb1Radius,
                )
                val orb2Center = Offset(size.width * 0.85f, size.height * 0.82f)
                val orb2Radius = size.width * 0.65f
                val orb2Brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF38BDF8).copy(alpha = if (dark) 0.14f else 0.11f), Color.Transparent),
                    center = orb2Center,
                    radius = orb2Radius,
                )
                val imgLayout = if (enabled && bmp != null && bmp.width > 0 && bmp.height > 0) {
                    val scale = scalePct.coerceIn(30f, 100f) / 100f
                    val targetH = (size.height * scale).roundToInt().coerceAtLeast(1)
                    val aspect = bmp.width.toFloat() / bmp.height.toFloat()
                    val targetW = (targetH * aspect).roundToInt().coerceAtLeast(1)
                    val cx = size.width * (xPct.coerceIn(0f, 100f) / 100f)
                    val left = (cx - targetW / 2f).roundToInt()
                    val top = (size.height * (yPct.coerceIn(0f, 85f) / 100f)).roundToInt()
                    Triple(IntOffset(left, top), IntSize(targetW, targetH), alpha.coerceIn(0.05f, 0.92f))
                } else null

                onDrawBehind {
                    drawRect(brush = bgBrush, size = size)
                    if (!enabled) return@onDrawBehind
                    drawCircle(brush = orb1Brush, radius = orb1Radius, center = orb1Center)
                    drawCircle(brush = orb2Brush, radius = orb2Radius, center = orb2Center)
                    if (bmp != null && imgLayout != null) {
                        drawImage(
                            image = bmp,
                            dstOffset = imgLayout.first,
                            dstSize = imgLayout.second,
                            alpha = imgLayout.third,
                        )
                    }
                }
            },
    )
}
