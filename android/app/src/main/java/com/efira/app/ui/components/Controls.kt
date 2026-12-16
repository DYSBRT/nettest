package com.efira.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.modifier.modifierLocalOf
import androidx.compose.ui.modifier.modifierLocalProvider
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.ui.glass.GlassStyle
import com.efira.app.ui.glass.LocalGlass
import com.efira.app.ui.glass.glass
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

@Composable
fun AppIcon(@DrawableRes icon: Int, modifier: Modifier = Modifier, tint: Color = appColors.foreground, size: Dp = 20.dp, description: String? = null) {
    Icon(painterResource(icon), description, modifier.size(size), tint)
}

/**
 * Clickable that shrinks slightly while pressed and springs back; [onLongClick] adds a long press (with haptics). A
 * full-width row ([RectangleShape]) gets a rounded tint inside it, off the hairlines between rows ([rowPressTint]);
 * [wholeTint] tints the whole rectangle instead, for a row with its own full-width shading or a colour tile. Controls
 * inside read [interaction] through [LocalRowPress].
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Modifier.pressable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(12.dp),
    role: Role = Role.Button,
    pressedScale: Float = 0.97f,
    interaction: MutableInteractionSource = remember { MutableInteractionSource() },
    onLongClick: (() -> Unit)? = null,
    wholeTint: Boolean = false,
): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) pressedScale else 1f, spring(dampingRatio = 0.6f, stiffness = 700f), label = "press")
    val tint = if (shape === RectangleShape && !wholeTint) rowPressTint() else pressTint()
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clip(shape)
        .then(
            if (onLongClick == null) Modifier.clickable(interaction, tint, enabled, role = role, onClick = onClick)
            else Modifier.combinedClickable(interaction, tint, enabled, role = role, onLongClick = onLongClick, onClick = onClick),
        )
        .modifierLocalProvider(LocalRowPress) { interaction.takeIf { enabled } }
}

/**
 * The press source of the [pressable] around, for a control inside that handles its own drags: a switch's knob being
 * dragged keeps the row's tint up, as the row's own press is cancelled when the drag starts.
 */
val LocalRowPress = modifierLocalOf<MutableInteractionSource?> { null }

/**
 * Hides a panel floating over a scrolling page from long screenshots. Compose captures one by drawing the whole window
 * into every slice of the scrolled page, so a floating panel would repeat in each slice. On screen and in plain
 * screenshots nothing changes: the panel keeps its place and size and is only skipped while capturing.
 */
@Composable
fun Modifier.hiddenInLongScreenshot(): Modifier = if (longScreenshotTaken()) drawWithContent {} else this

/** True while a long screenshot of the page is being captured (the page scrolls itself for it). */
@Composable
fun longScreenshotTaken(): Boolean = LocalScrollCaptureInProgress.current || com.efira.app.ui.shot.LocalLongShot.current

/**
 * Whether a finger is on the element ([watchFinger]). A scroll without a finger is not a user drag: long screenshots
 * scroll the page the same way (Compose's capture uses the page's scroll action, `NestedScrollSource.UserInput`), and
 * so do accessibility services. A page that collapses when pulled past its top lets such scrolls move only the content.
 */
class FingerOn {
    var down: Boolean = false
        internal set
}

/** Updates [finger] from pointer events on this element, before its children see them. */
fun Modifier.watchFinger(finger: FingerOn): Modifier = pointerInput(finger) {
    awaitPointerEventScope {
        while (true) {
            finger.down = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
        }
    }
}

/**
 * Glass surface over the map: a blurred, tinted panel with a hairline and a shadow. [shadow] defaults to 14 dp; small
 * map buttons use a smaller one.
 */
@Composable
fun GlassBox(
    style: GlassStyle,
    shape: Shape,
    modifier: Modifier = Modifier,
    shadow: Dp = 14.dp,
    contentAlignment: Alignment = Alignment.TopStart,
    /**
     * Cache as offscreen layers, for static panels over frequently redrawn content (map panels and bar, under which the
     * location dot's halo redraws ~30 times a second): such frames reuse the layers instead of recomputing blur and
     * text (a fifth of the render thread on the map). Not for moving or self-animating panels (sheets, popups): each
     * frame would be drawn twice.
     */
    cached: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = appColors
    val shadowColor = if (colors.isDark) Color.Black else Color(0x33101828)
    Box(
        modifier
            // The glass redraws with every map frame, so it gets its own layer (the shadow's) and the content another;
            // only the glass is redrawn. [cached]: both as offscreen layers.
            .then(
                when {
                    cached && shadow > 0.dp -> Modifier.graphicsLayer {
                        shadowElevation = shadow.toPx()
                        this.shape = shape
                        clip = false
                        ambientShadowColor = shadowColor
                        spotShadowColor = shadowColor
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                    shadow > 0.dp -> Modifier.shadow(shadow, shape, clip = false, ambientColor = shadowColor, spotColor = shadowColor)
                    cached -> Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    else -> Modifier.graphicsLayer()
                },
            )
            .glass(LocalGlass.current, shape, style)
            .graphicsLayer {
                this.shape = shape
                clip = true
                if (cached) compositingStrategy = CompositingStrategy.Offscreen
            },
        contentAlignment = contentAlignment,
        content = content,
    )
}

enum class ButtonKind { PRIMARY, OUTLINE, GHOST }

@Composable
fun AppButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.PRIMARY,
    @DrawableRes icon: Int? = null,
    iconTinted: Boolean = true,
    loading: Boolean = false,
    enabled: Boolean = true,
    height: Dp = 44.dp,
    /** Gap between icon and text. */
    iconGap: Dp = 10.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
    /** Icon after the text, e.g. an external-link arrow. */
    @DrawableRes trailingIcon: Int? = null,
) {
    val colors = appColors
    val shape = RoundedCornerShape(10.dp)
    val content = if (kind == ButtonKind.PRIMARY) colors.onPrimary else colors.foreground
    val active = enabled && !loading
    val shown by animateFloatAsState(if (enabled) 1f else 0.5f, tween(150), label = "button-enabled")
    Row(
        modifier
            .height(height)
            .graphicsLayer { alpha = shown }
            .then(
                when (kind) {
                    ButtonKind.PRIMARY -> Modifier.background(colors.primary, shape)
                    ButtonKind.OUTLINE -> Modifier.background(colors.background, shape).border(1.dp, colors.border, shape)
                    ButtonKind.GHOST -> Modifier
                },
            )
            .pressable(onClick, active, shape)
            .padding(contentPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(18.dp), color = content, strokeWidth = 2.dp)
        } else if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), if (iconTinted) content else Color.Unspecified)
        }
        if (loading || icon != null) Spacer(Modifier.width(iconGap))
        Text(text, style = AppType.base.copy(fontWeight = androidx.compose.ui.text.font.FontWeight(600)), color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailingIcon != null) {
            Spacer(Modifier.width(8.dp))
            Icon(painterResource(trailingIcon), null, Modifier.size(16.dp), content.copy(alpha = 0.7f))
        }
    }
}

@Composable
fun AppTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    enabled: Boolean = true,
    textStyle: TextStyle = AppType.base,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    placeholderStyle: TextStyle = textStyle,
) {
    val colors = appColors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        singleLine = true,
        textStyle = textStyle.copy(color = colors.foreground),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        visualTransformation = visualTransformation,
        interactionSource = interaction,
        decorationBox = { inner ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .background(colors.background, shape)
                    .border(if (focused) 1.5.dp else 1.dp, if (focused) colors.primary else colors.input, shape)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) {
                    AppIcon(icon, tint = colors.mutedForeground, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = placeholderStyle, color = colors.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
                if (trailing != null) trailing()
            }
        },
    )
}
