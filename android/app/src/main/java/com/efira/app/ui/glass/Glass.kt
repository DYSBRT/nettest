package com.efira.app.ui.glass

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Website-style glass: panels over the map blur and saturate what lies beneath (CSS `backdrop-filter`).
 *
 * The map is recorded once per frame ([glassSource]); each glass surface draws its own part of that recording through
 * a blur, so there is one copy of the map and one small blur per panel. Before Android 12 there is no blur, so panels
 * are nearly opaque, like the website's "glass off" style.
 *
 * A page that is itself glass (over the map or another page) lets what stands over it (the floating bar, its sheets)
 * blur the page with what is beneath showing through: a state of its own with the page's content ([glassPage]), [base]
 * below it and the page's tint between. The page's own blur is skipped there (it would be recomputed for every surface
 * on every frame), since blurring once or twice looks the same.
 */
@Stable
class GlassState {
    internal var layer: GraphicsLayer? = null
    internal var origin: Offset = Offset.Zero
    internal var sourceSize: IntSize = IntSize.Zero
    internal val nodes = LinkedHashSet<GlassNode>()

    /**
     * What shows through beneath the source, with [baseTint] over it: e.g. the map under a fading floor plan, or the
     * page under a glass page.
     */
    var base: GlassState? = null
    var baseTint: Color = Color.Transparent

    /** Tint all of [base] (for a page), else only where this source is (nowhere without one). */
    var tintWhole: Boolean = true

    /** Opacity of the source and [baseTint] over [base], for page fades; read at draw time. */
    var shown: () -> Float = { 1f }

    /** False if glass is off in settings or the phone can't blur. Snapshot state: readers recompose on change. */
    var enabled: Boolean by mutableStateOf(true)

    /** True if a source with a known position and size exists. */
    private val placed: Boolean get() = layer != null && sourceSize.width > 0 && sourceSize.height > 0

    /** The state whose source bounds limit the blur: the deepest base with a source (the map), or this one. */
    private fun ground(): GlassState? = base?.ground() ?: takeIf { it.placed }

    /** Draws the source over what shows through it, in root pixels. */
    private fun drawSources(scope: DrawScope): Unit = with(scope) {
        val under = base
        val part = if (under == null) 1f else shown().coerceIn(0f, 1f)
        if (under != null) {
            under.drawSources(this)
            val tinted = if (tintWhole) under.ground() else this@GlassState.takeIf { it.placed }
            tinted?.let { drawRect(baseTint, it.origin, Size(it.sourceSize.width.toFloat(), it.sourceSize.height.toFloat()), alpha = part) }
        }
        val source = layer
        if (source != null && part > 0f) translate(origin.x, origin.y) {
            if (part >= 1f) {
                drawLayer(source)
            } else {
                // Not the layer's own alpha, since the screen draws the same layer.
                drawIntoCanvas { it.saveLayer(Rect(0f, 0f, sourceSize.width.toFloat(), sourceSize.height.toFloat()), Paint().apply { alpha = part }) }
                drawLayer(source)
                drawIntoCanvas { it.restore() }
            }
        }
    }

    internal fun redrawSurfaces() {
        for (node in nodes.toList()) node.invalidateDraw()
    }

    /**
     * Records the blurred map beneath an area of the scope's size at [at] (root pixels) into [layer]. Returns the part
     * of the scope it covers (see [drawRecorded]), or null with nothing to blur (no map yet, glass off, old phone). The
     * area gets a margin for the blur but never extends past the map's edges, where the blur repeats edge pixels
     * instead of fading to nothing. Big blurs are recorded at a smaller size, which the blur hides.
     */
    fun record(scope: DrawScope, layer: GraphicsLayer, at: Offset, blur: Dp, saturation: Float, scaleDown: Float, area: Size = scope.size): Rect? = with(scope) {
        if (!supported || !enabled) return null
        val ground = ground() ?: return null
        // Also read here, inside the surface's observed draw, so it redraws as layers over the map fade.
        var state: GlassState? = this@GlassState
        while (state != null) {
            state.shown()
            state = state.base
        }
        val radius = blur.toPx()
        val pad = radius * 2
        val left = max(at.x - pad, ground.origin.x)
        val top = max(at.y - pad, ground.origin.y)
        val right = min(at.x + area.width + pad, ground.origin.x + ground.sourceSize.width)
        val bottom = min(at.y + area.height + pad, ground.origin.y + ground.sourceSize.height)
        if (right <= left || bottom <= top) return null
        layer.renderEffect = effect(radius * scaleDown, saturation)
        // Round up to whole layer pixels: a partly covered last pixel would be transparent, and at the map's edge the
        // blur would repeat it inwards, letting what is under the glass show through sharply.
        val pixels = IntSize(ceil((right - left) * scaleDown).toInt().coerceAtLeast(1), ceil((bottom - top) * scaleDown).toInt().coerceAtLeast(1))
        layer.record(pixels) {
            scale(pixels.width / (right - left), pixels.height / (bottom - top), pivot = Offset.Zero) {
                translate(-left, -top) { drawSources(this) }
            }
        }
        Rect(Offset(left - at.x, top - at.y), Size(right - left, bottom - top))
    }

    /** Draws the layer [record] produced for the [piece] it returned. */
    fun drawRecorded(scope: DrawScope, layer: GraphicsLayer, piece: Rect) = with(scope) {
        translate(piece.left, piece.top) {
            scale(piece.width / layer.size.width, piece.height / layer.size.height, pivot = Offset.Zero) { drawLayer(layer) }
        }
    }

    /** [record] and [drawRecorded] in one go, for a surface drawn once. */
    fun drawBlurred(scope: DrawScope, layer: GraphicsLayer, at: Offset, blur: Dp, saturation: Float, scaleDown: Float = 0.5f): Boolean {
        val piece = record(scope, layer, at, blur, saturation, scaleDown) ?: return false
        drawRecorded(scope, layer, piece)
        return true
    }

    companion object {
        val supported: Boolean = Build.VERSION.SDK_INT >= 31

        private val effects = HashMap<Pair<Int, Int>, RenderEffect>()

        internal fun effect(radiusPx: Float, saturation: Float): RenderEffect? {
            if (!supported || radiusPx <= 0f) return null
            val key = (radiusPx * 4).toInt() to (saturation * 100).toInt()
            return effects.getOrPut(key) { create(radiusPx, saturation) }
        }

        @RequiresApi(31)
        private fun create(radiusPx: Float, saturation: Float): RenderEffect {
            val blur = android.graphics.RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
            if (saturation == 1f) return blur.asComposeRenderEffect()
            val saturate = android.graphics.RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(saturation) }))
            // CSS `blur() saturate()`: blur first, then saturate the result.
            return android.graphics.RenderEffect.createChainEffect(saturate, blur).asComposeRenderEffect()
        }
    }
}

val LocalGlass = staticCompositionLocalOf { GlassState() }

/** State a page records its content into for glass above it ([glassPage]); null if nothing is above. */
val LocalPageGlass = staticCompositionLocalOf<GlassState?> { null }

/** Glass surface style: blur beneath, tint over the blur, hairline border. */
data class GlassStyle(
    val blur: Dp,
    val saturation: Float,
    val tint: Color,
    /** Fill without blur, like the website's "glass off" panels. */
    val solid: Color,
    val border: Color,
    val borderWidth: Dp = 1.dp,
)

/**
 * Records what this element draws (the map) for glass surfaces above it. One layer is kept for the element's lifetime:
 * the surfaces' blurs draw that layer, and replacing it (as a draw cache rebuilt on each recomposition would) leaves
 * them a frame with nothing to blur, so every glass surface blinks.
 */
fun Modifier.glassSource(state: GlassState): Modifier = this then GlassSourceElement(state)

private data class GlassSourceElement(val state: GlassState) : ModifierNodeElement<GlassSourceNode>() {
    override fun create() = GlassSourceNode(state)

    override fun update(node: GlassSourceNode) {
        if (node.state === state) return
        if (node.state.layer === node.layer) node.state.layer = null
        node.state = state
        state.layer = node.layer
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "glassSource"
    }
}

private class GlassSourceNode(var state: GlassState) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    var layer: GraphicsLayer? = null

    override fun onAttach() {
        layer = requireGraphicsContext().createGraphicsLayer().also { state.layer = it }
    }

    override fun onDetach() {
        if (state.layer === layer) state.layer = null
        layer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        layer = null
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        state.origin = coordinates.positionInRoot()
        state.sourceSize = coordinates.size
    }

    override fun ContentDrawScope.draw() {
        val recording = layer
        if (recording == null || !state.enabled) {
            drawContent()
            return
        }
        recording.record { this@draw.drawContent() }
        drawLayer(recording)
        state.redrawSurfaces()
    }
}

/**
 * A page over everything: [style] glass over what is beneath, with its content recorded for glass above the page
 * ([LocalPageGlass]), excluding its own background (see [GlassState]).
 */
@Composable
fun Modifier.glassPage(style: GlassStyle): Modifier {
    val over = LocalPageGlass.current
    val page = glass(LocalGlass.current, RectangleShape, style)
    return if (over != null) page.glassSource(over) else page
}

/** Glass surface: the blurred, saturated map beneath, then tint and hairline border. */
fun Modifier.glass(state: GlassState, shape: Shape, style: GlassStyle): Modifier = this then GlassElement(state, shape, style)

private data class GlassElement(val state: GlassState, val shape: Shape, val style: GlassStyle) : ModifierNodeElement<GlassNode>() {
    override fun create() = GlassNode(state, shape, style)

    override fun update(node: GlassNode) {
        if (node.state !== state) {
            node.state.nodes.remove(node)
            node.state = state
            if (node.isAttached) state.nodes.add(node)
        }
        node.shape = shape
        node.style = style
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "glass"
    }
}

internal class GlassNode(var state: GlassState, var shape: Shape, var style: GlassStyle) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var position = Offset.Unspecified
    private var blurLayer: GraphicsLayer? = null

    override fun onAttach() {
        state.nodes.add(this)
    }

    override fun onDetach() {
        state.nodes.remove(this)
        blurLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        blurLayer = null
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val next = coordinates.positionInRoot()
        if (next != position) {
            position = next
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val outline = shape.createOutline(size, layoutDirection, this)
        val blurred = state.enabled && GlassState.supported && style.blur.value > 0f && position.isSpecified && run {
            val layer = blurLayer ?: requireGraphicsContext().createGraphicsLayer().also { blurLayer = it }
            var drawn = false
            clipOutline(outline) {
                // Small blurs are cheap at full size; big ones are recorded at quarter size, which the blur hides (a
                // 12 dp blur is still 8 px wide there), at a sixteenth of the cost. They are redone on every map frame.
                drawn = state.drawBlurred(this, layer, position, style.blur, style.saturation, if (style.blur >= 12.dp) BIG_BLUR_SCALE else 1f)
            }
            drawn
        }
        drawOutline(outline, if (blurred) style.tint else style.solid)
        if (style.borderWidth.value > 0f && style.border.alpha > 0f) {
            val stroke = style.borderWidth.toPx()
            // The hairline sits inside the shape, like a CSS border.
            drawInsetBorder(outline, stroke, style.border)
        }
        drawContent()
    }
}

/** Recording scale for big blurs. */
private const val BIG_BLUR_SCALE = 0.25f

private inline fun DrawScope.clipOutline(outline: Outline, block: DrawScope.() -> Unit) {
    val path = Path().apply { addOutline(outline) }
    clipPath(path) { block() }
}

private fun DrawScope.drawInsetBorder(outline: Outline, stroke: Float, color: Color) {
    when (outline) {
        is Outline.Rounded -> {
            val box = outline.roundRect
            val half = stroke / 2
            val inset = androidx.compose.ui.geometry.RoundRect(
                box.left + half, box.top + half, box.right - half, box.bottom - half,
                androidx.compose.ui.geometry.CornerRadius((box.topLeftCornerRadius.x - half).coerceAtLeast(0f), (box.topLeftCornerRadius.y - half).coerceAtLeast(0f)),
                androidx.compose.ui.geometry.CornerRadius((box.topRightCornerRadius.x - half).coerceAtLeast(0f), (box.topRightCornerRadius.y - half).coerceAtLeast(0f)),
                androidx.compose.ui.geometry.CornerRadius((box.bottomRightCornerRadius.x - half).coerceAtLeast(0f), (box.bottomRightCornerRadius.y - half).coerceAtLeast(0f)),
                androidx.compose.ui.geometry.CornerRadius((box.bottomLeftCornerRadius.x - half).coerceAtLeast(0f), (box.bottomLeftCornerRadius.y - half).coerceAtLeast(0f)),
            )
            drawPath(Path().apply { addRoundRect(inset) }, color, style = Stroke(stroke))
        }
        is Outline.Rectangle -> {
            val r = outline.rect
            drawRect(color, Offset(r.left + stroke / 2, r.top + stroke / 2), androidx.compose.ui.geometry.Size(r.width - stroke, r.height - stroke), style = Stroke(stroke))
        }
        // Generic path: a double-width stroke clipped to the inside.
        is Outline.Generic -> clipPath(outline.path) { drawPath(outline.path, color, style = Stroke(stroke * 2)) }
    }
}
