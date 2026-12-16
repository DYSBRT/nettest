package com.efira.app.ui.modem

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.res.vectorResource
import kotlin.math.ceil

/** Supersampling factor: the bitmap is this many times finer than the icon, downscaled when drawn. */
private const val FINER = 2f

/** Bitmap margin beyond the icon's edges, in bitmap px. */
private const val ROOM = 2

/** Cached tints: the bar's and the lens's in both themes, plus those passed through during a theme switch. */
private const val INKS = 8

/**
 * A line icon that scales and moves: its paths are drawn once into a larger bitmap, which is drawn from then on. A
 * vector painter caches one size and shimmers at others, while drawing the paths at each animation step hands the
 * renderer a new shape every time, which it rasterises on the CPU and caches: hundreds per tap, all revisited every
 * frame after. Group transforms aren't applied (the app's icons have none).
 */
internal class IconPaths(vector: ImageVector) {
    private class Line(val path: Path, val stroke: Stroke?)

    private val viewport = Size(vector.viewportWidth, vector.viewportHeight)
    private val lines = buildList { collect(vector.root) }

    /** The bitmap and the icon size it was drawn for. */
    private var picture: ImageBitmap? = null
    private var pictured = Size.Unspecified

    private val inks = HashMap<Color, ColorFilter>()

    private fun MutableList<Line>.collect(group: VectorGroup) {
        for (node in group) when (node) {
            is VectorGroup -> collect(node)
            is VectorPath -> {
                val path = node.pathData.toPath().apply { fillType = node.pathFillType }
                if (node.fill != null) add(Line(path, null))
                if (node.stroke != null) add(Line(path, stroke(node.strokeLineWidth, node.strokeLineMiter, node.strokeLineCap, node.strokeLineJoin)))
            }
        }
    }

    private fun stroke(width: Float, miter: Float, cap: StrokeCap, join: StrokeJoin) = Stroke(width, miter, cap, join)

    /** Draws the icon at [size] times [zoom], in [color], centred on [middle]. */
    fun draw(scope: DrawScope, middle: Offset, size: Size, color: Color, zoom: Float = 1f) = with(scope) {
        val picture = picture(this, size)
        withTransform({
            translate(middle.x, middle.y)
            scale(zoom / FINER, zoom / FINER, Offset.Zero)
            translate(-picture.width / 2f, -picture.height / 2f)
        }) {
            drawImage(picture, colorFilter = ink(color))
        }
    }

    private fun ink(color: Color): ColorFilter = inks[color] ?: ColorFilter.tint(color).also {
        if (inks.size >= INKS) inks.clear()
        inks[color] = it
    }

    private fun picture(scope: DrawScope, size: Size): ImageBitmap {
        picture?.let { if (pictured == size) return it }
        val wide = size.width * FINER
        val tall = size.height * FINER
        val image = ImageBitmap(ceil(wide).toInt() + ROOM * 2, ceil(tall).toInt() + ROOM * 2)
        CanvasDrawScope().draw(scope, scope.layoutDirection, Canvas(image), Size(image.width.toFloat(), image.height.toFloat())) {
            withTransform({
                translate((image.width - wide) / 2, (image.height - tall) / 2)
                scale(wide / viewport.width, tall / viewport.height, Offset.Zero)
            }) {
                for (line in lines) if (line.stroke == null) drawPath(line.path, Color.White) else drawPath(line.path, Color.White, style = line.stroke)
            }
        }
        picture = image
        pictured = size
        return image
    }
}

@Composable
internal fun iconPaths(@DrawableRes id: Int): IconPaths {
    val vector = ImageVector.vectorResource(id)
    return remember(vector) { IconPaths(vector) }
}
