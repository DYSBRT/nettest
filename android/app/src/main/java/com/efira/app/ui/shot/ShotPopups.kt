package com.efira.app.ui.shot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.unit.Constraints
import com.efira.app.core.Settings

/** Pop-up bars over the pages, which the app's own shots may leave out ([Settings.screenshotHideReplay] and the rest). */
enum class ShotPopup {
    /** The player of an opened log or a held moment. */
    REPLAY,
    SPEED_TEST,
    SCRIPT,
    /** Update and log loading bars: never in a shot. */
    NEVER,
}

/** Whether shots leave [kind] out; read when the shot's frame is laid out, so a change applies to the next shot. */
internal fun Settings.hidesInShot(kind: ShotPopup): Boolean = when (kind) {
    ShotPopup.REPLAY -> screenshotHideReplay.value
    ShotPopup.SPEED_TEST -> screenshotHideSpeedTest.value
    ShotPopup.SCRIPT -> screenshotHideScript.value
    ShotPopup.NEVER -> true
}

/**
 * A pop-up bar in the column of bars over the pages. In the shot's frame ([Shutter.asShot]) one the settings hide takes
 * no room and is not drawn, so the bars kept move down into its place.
 */
@Composable
fun shotPopup(kind: ShotPopup): Modifier {
    val shutter = LocalShutter.current ?: return Modifier
    return ShotPopupElement(shutter, kind)
}

/** True in the shot's frame for a bar the shot keeps: it is drawn in its place even if swiped aside. */
@Composable
fun keptInShot(kind: ShotPopup): () -> Boolean {
    val shutter = LocalShutter.current
    return remember(shutter, kind) { { shutter != null && shutter.asShot && !shutter.popupsAsShown && !shutter.settings.hidesInShot(kind) } }
}

/**
 * The column of pop-up bars over the pages: left out of long screenshots, Android's and the app's own, as it would
 * repeat in every slice; the app's own full page ends with the bars a shot keeps, drawn once in its last frame.
 */
@Composable
fun popupColumn(): Modifier {
    if (LocalScrollCaptureInProgress.current) return Modifier.drawWithContent {}
    val shutter = LocalShutter.current ?: return Modifier
    return PopupColumnElement(shutter)
}

private data class PopupColumnElement(val shutter: Shutter) : ModifierNodeElement<PopupColumnNode>() {
    override fun create() = PopupColumnNode(shutter)

    override fun update(node: PopupColumnNode) {
        node.shutter = shutter
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "popupColumn"
    }
}

/** Gives the [shutter] the column's place, where a full page's last frame takes the kept bars from. */
private class PopupColumnNode(var shutter: Shutter) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        shutter.popupsTop = coordinates.positionInWindow().y
        shutter.popupsHeight = coordinates.size.height
    }

    override fun ContentDrawScope.draw() {
        if (!shutter.longTaking || shutter.asShot) drawContent()
    }
}

/** The moment the replay bar shows: epoch ms [at] and the opened log's [name]; null for a held moment of the live session. */
class ShotMoment(val at: Long, val name: String?)

/**
 * While composed (the replay bar is up), [moment] is what a shot that leaves the bar out names in its caption instead of
 * the time it was taken.
 */
@Composable
fun ShotMomentSource(moment: () -> ShotMoment?) {
    val shutter = LocalShutter.current ?: return
    val latest by rememberUpdatedState(moment)
    DisposableEffect(shutter) {
        val source = { latest() }
        shutter.moments += source
        onDispose { shutter.moments -= source }
    }
}

/** True in the shot's frame: sizes measured then are the shot's, not the screen's. */
@Composable
fun inShotFrame(): () -> Boolean {
    val shutter = LocalShutter.current
    return remember(shutter) { { shutter?.asShot == true } }
}

private data class ShotPopupElement(val shutter: Shutter, val kind: ShotPopup) : ModifierNodeElement<ShotPopupNode>() {
    override fun create() = ShotPopupNode(shutter, kind)

    override fun update(node: ShotPopupNode) {
        node.swap(shutter, kind)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "shotPopup"
        properties["kind"] = kind
    }
}

/** Counted in [Shutter.changing] and listed in [Shutter.popups] while attached: a shot with a pop-up takes the extra frame. */
private class ShotPopupNode(var shutter: Shutter, var kind: ShotPopup) : Modifier.Node(), LayoutModifierNode {
    override fun onAttach() {
        shutter.changing++
        shutter.popups += kind
    }

    override fun onDetach() {
        shutter.changing--
        shutter.popups -= kind
    }

    fun swap(to: Shutter, next: ShotPopup) {
        if (isAttached) onDetach()
        shutter = to
        kind = next
        if (isAttached) onAttach()
        invalidateMeasurement()
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        if (shutter.asShot && !shutter.popupsAsShown && shutter.settings.hidesInShot(kind)) return layout(0, 0) {}
        return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
}
