package com.efira.app.ui.main

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.efira.app.R
import com.efira.app.core.MapStyleId
import com.efira.app.map.MapStyles
import com.efira.app.map.MyPlaceColor
import com.efira.app.ui.components.GlassBox
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.components.pressable
import com.efira.app.ui.theme.appColors

/** Map control buttons; the full-screen button appears only with [onFullscreen]. */
@Composable
fun MapControls(
    /** Read at draw time, so a rotating map doesn't trigger recomposition. */
    bearing: () -> Double,
    /** The map's tilt, read like the bearing; the compass tilts with the map. */
    pitch: () -> Double,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onNorth: () -> Unit,
    onLocate: () -> Unit,
    onFullscreen: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** Waiting for the first fix (shows a spinner). */
    locating: Boolean = false,
    /** Following the phone's location. */
    tracking: Boolean = false,
) {
    val colors = appColors
    val shape = RoundedCornerShape(8.dp)
    // Animated outside the spinner branch so the state survives while the first fix is awaited.
    val follow by animateFloatAsState(if (tracking) 1f else 0f, tween(FOLLOW_FADE_MS), label = "follow")
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.End) {
        GlassBox(colors.glassControl, shape, shadow = 2.dp, cached = true) {
            Column {
                ControlButton(R.drawable.ic_plus, stringResource(R.string.map_zoom_in), onZoomIn)
                Box(Modifier.width(34.dp).height(1.dp).background(colors.border))
                ControlButton(R.drawable.ic_minus, stringResource(R.string.map_zoom_out), onZoomOut)
            }
        }
        GlassBox(colors.glassControl, shape, shadow = 2.dp, cached = true) {
            ControlButton(R.drawable.ic_compass, stringResource(R.string.map_north), onNorth, Modifier.graphicsLayer { rotationX = pitch().toFloat(); rotationZ = -bearing().toFloat() })
        }
        GlassBox(colors.glassControl, shape, shadow = 2.dp, cached = true) {
            if (locating) {
                Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = colors.foreground, strokeWidth = 1.5.dp)
                }
            } else {
                ControlButtonBox(onLocate) {
                    AppIcon(R.drawable.ic_navigation, tint = lerp(colors.foreground, MyPlaceColor, follow), size = 16.dp, description = stringResource(R.string.map_my_location))
                    if (follow > 0f) AppIcon(R.drawable.ic_navigation_filled, Modifier.graphicsLayer { alpha = follow }, tint = MyPlaceColor, size = 16.dp)
                }
            }
        }
        if (onFullscreen != null) GlassBox(colors.glassControl, shape, shadow = 2.dp, cached = true) {
            ControlButton(R.drawable.ic_maximize, stringResource(R.string.map_fullscreen), onFullscreen)
        }
    }
}

/** Follow-state transition time of the locate button. */
private const val FOLLOW_FADE_MS = 250

@Composable
private fun ControlButton(icon: Int, description: String, onClick: () -> Unit, iconModifier: Modifier = Modifier, tint: Color = appColors.foreground) {
    ControlButtonBox(onClick) { AppIcon(icon, iconModifier, tint = tint, size = 16.dp, description = description) }
}

@Composable
private fun ControlButtonBox(onClick: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.size(34.dp).pressable(onClick, shape = RoundedCornerShape(8.dp), pressedScale = 0.92f), contentAlignment = Alignment.Center, content = content)
}

/** For dark styles shown with the OSM tile: the dark OSM layer's own colour transform. */
private fun thumbnailFilter(style: MapStyleId, dark: Boolean): ColorFilter? =
    MapStyles.thumbnailColorMatrix(style, dark)?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }

/** A base map's thumbnail (its tile at Kyiv), ringed when [selected]. */
@Composable
fun StyleThumbnail(style: MapStyleId, dark: Boolean, selected: Boolean, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.clip(shape).background(appColors.muted), contentAlignment = Alignment.Center) {
        // Fallback icon under the image, visible if it can't load (offline).
        AppIcon(R.drawable.ic_layers, tint = appColors.mutedForeground, size = 16.dp)
        AsyncImage(
            model = MapStyles.thumbnail(style, dark),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            colorFilter = thumbnailFilter(style, dark),
            modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().border(if (selected) 2.dp else 1.dp, if (selected) appColors.primary else appColors.border.copy(alpha = appColors.border.alpha * 0.5f), shape))
    }
}

/** A base map name short enough for a three-column thumbnail grid. */
fun styleShortName(style: MapStyleId): String = when (style) {
    MapStyleId.OPENFREEMAP -> "OpenFreeMap"
    MapStyleId.OSM -> "OSM"
    MapStyleId.GOOGLE_SATELLITE -> "Google"
    MapStyleId.SATELLITE -> "Esri"
    MapStyleId.TOPO -> "Topo"
}

