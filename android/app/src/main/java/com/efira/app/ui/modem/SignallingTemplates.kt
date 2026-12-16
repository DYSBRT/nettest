package com.efira.app.ui.modem

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.core.Stored
import com.efira.app.modem.qc.L3Filter
import com.efira.app.modem.qc.L3FilterGroup
import com.efira.app.modem.qc.L3FilterTemplate
import com.efira.app.ui.components.ButtonKind
import com.efira.app.ui.components.AppButton
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.components.AppTextField
import com.efira.app.ui.components.pressable
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

/** Chip and naming panel transitions, matching the filter's lines. */
private const val MOVE_MS = 200
private val MoveEase = CubicBezierEasing(0f, 0f, 0.2f, 1f)

/** What the naming panel is for: a new template, or renaming or deleting the active one. */
private sealed interface TemplateNaming {
    data object New : TemplateNaming
    data class Edit(val id: String) : TemplateNaming
}

/**
 * Saved signalling filter templates. Saving a filter changed from a template proposes that template's name, so it is
 * updated in place; an empty name falls back to a summary of the filter.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilterTemplates(filter: L3Filter, tree: List<L3FilterGroup>, store: Stored<List<L3FilterTemplate>>, onApply: (L3FilterTemplate) -> Unit) {
    val colors = appColors
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val templates by store.state.collectAsState()
    val current = templates.firstOrNull { it.hidden == filter.hidden }
    // The template the filter last matched, offered for update once the filter changes; cleared by a reset.
    var from by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(current?.id, filter.active) {
        if (current != null) from = current.id else if (!filter.active) from = null
    }
    val canSave = filter.active && current == null
    var naming by remember { mutableStateOf<TemplateNaming?>(null) }
    // The panel closes when its subject goes: the filter saved or cleared while naming a new one, or changed while
    // renaming.
    val open = when (val asked = naming) {
        null -> false
        TemplateNaming.New -> canSave
        is TemplateNaming.Edit -> current?.id == asked.id
    }
    LaunchedEffect(open) { if (!open) naming = null }
    // Each opening resets the name; [editing] keeps the panel unchanged while it folds away.
    var openings by remember { mutableIntStateOf(0) }
    fun ask(next: TemplateNaming) {
        openings++
        naming = next
    }
    var editing by remember { mutableStateOf<L3FilterTemplate?>(null) }
    when (val asked = naming) {
        null -> Unit
        TemplateNaming.New -> editing = null
        is TemplateNaming.Edit -> templates.firstOrNull { it.id == asked.id }?.let { editing = it }
    }
    // A deleted template stays in place while it folds out; the store has already dropped it.
    var leaving by remember { mutableStateOf<Pair<L3FilterTemplate, Int>?>(null) }
    val chips = leaving?.let { (template, at) -> templates.toMutableList().apply { add(at.coerceAtMost(size), template) } } ?: templates
    // Chips present when the sheet opens don't animate in; later ones do.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { settled = true }

    val suggestion = L3FilterTemplate.summary(
        filter, tree,
        partly = { context.getString(R.string.modem_filter_template_part, it) },
        allBut = { context.getString(R.string.modem_filter_template_all_but, it) },
        nothing = context.getString(R.string.modem_filter_template_nothing),
    )
    var name by remember(openings) {
        mutableStateOf(editing?.name ?: templates.firstOrNull { it.id == from }?.name.orEmpty())
    }
    val chosen = name.trim().ifEmpty { suggestion }.take(L3FilterTemplate.NAME_MAX)
    val sameName = templates.firstOrNull { it.name.equals(chosen, ignoreCase = true) }
    val renamed = editing
    val canStore = when {
        renamed != null -> chosen != renamed.name && (sameName == null || sameName.id == renamed.id)
        else -> canSave
    }
    fun close() {
        naming = null
        focusManager.clearFocus()
    }
    fun store() {
        if (!canStore) return
        store.set(
            when {
                renamed != null -> templates.map { if (it.id == renamed.id) it.copy(name = chosen) else it }
                // An existing name: update that template in place.
                sameName != null -> templates.map { if (it.id == sameName.id) it.copy(name = chosen, hidden = filter.hidden) else it }
                else -> templates + L3FilterTemplate(L3FilterTemplate.newId(), chosen, filter.hidden)
            },
        )
        close()
    }

    AnimatedVisibility(
        chips.isNotEmpty() || canSave,
        enter = expandVertically(tween(MOVE_MS, easing = MoveEase), expandFrom = Alignment.Top) + fadeIn(tween(MOVE_MS, easing = MoveEase)),
        exit = shrinkVertically(tween(MOVE_MS, easing = MoveEase), shrinkTowards = Alignment.Top) + fadeOut(tween(150)),
    ) {
        Column(Modifier.fillMaxWidth()) {
            FlowRow(
                Modifier.fillMaxWidth().animateContentSize(tween(MOVE_MS, easing = MoveEase)).padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (template in chips) key(template.id) {
                    val gone = leaving?.first?.id == template.id
                    val shown = remember { MutableTransitionState(!settled) }
                    shown.targetState = !gone
                    if (gone && shown.isIdle && !shown.currentState) LaunchedEffect(Unit) { leaving = null }
                    AnimatedVisibility(
                        shown,
                        enter = fadeIn(tween(MOVE_MS, easing = MoveEase)) + scaleIn(tween(MOVE_MS, easing = MoveEase), initialScale = 0.85f) + expandHorizontally(tween(MOVE_MS, easing = MoveEase)),
                        exit = fadeOut(tween(150)) + scaleOut(tween(MOVE_MS, easing = MoveEase), targetScale = 0.85f) + shrinkHorizontally(tween(MOVE_MS, easing = MoveEase)),
                    ) {
                        val on = template.id == current?.id && !gone
                        TemplateChip(template.name, on, open && naming == TemplateNaming.Edit(template.id)) {
                            if (on) {
                                if (naming == TemplateNaming.Edit(template.id)) close() else ask(TemplateNaming.Edit(template.id))
                            } else {
                                close()
                                onApply(template)
                            }
                        }
                    }
                }
                AnimatedVisibility(
                    canSave,
                    enter = fadeIn(tween(MOVE_MS, easing = MoveEase)) + expandHorizontally(tween(MOVE_MS, easing = MoveEase)),
                    exit = fadeOut(tween(150)) + shrinkHorizontally(tween(MOVE_MS, easing = MoveEase)),
                ) {
                    SaveChip(naming == TemplateNaming.New) { if (naming == TemplateNaming.New) close() else ask(TemplateNaming.New) }
                }
            }
            AnimatedVisibility(
                open,
                enter = expandVertically(tween(MOVE_MS, easing = MoveEase), expandFrom = Alignment.Top) + fadeIn(tween(MOVE_MS, easing = MoveEase)),
                exit = shrinkVertically(tween(MOVE_MS, easing = MoveEase), shrinkTowards = Alignment.Top) + fadeOut(tween(150)),
            ) {
                val focus = remember { FocusRequester() }
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) {
                    AppTextField(
                        name, { name = it.take(L3FilterTemplate.NAME_MAX) }, suggestion,
                        Modifier.fillMaxWidth().focusRequester(focus),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { store() }),
                        textStyle = AppType.sm,
                        trailing = {
                            AnimatedVisibility(name.isNotEmpty(), enter = fadeIn(tween(MOVE_MS, easing = MoveEase)), exit = fadeOut(tween(150))) {
                                Box(Modifier.padding(start = 4.dp).size(32.dp).pressable({ name = "" }, shape = CircleShape, pressedScale = 0.9f), contentAlignment = Alignment.Center) {
                                    AppIcon(R.drawable.ic_close, tint = colors.mutedForeground, size = 16.dp, description = stringResource(R.string.modem_signalling_clear))
                                }
                            }
                        },
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                        if (renamed != null) {
                            AppButton(stringResource(R.string.modem_filter_template_delete), {
                                val at = templates.indexOfFirst { it.id == renamed.id }
                                if (at >= 0) {
                                    leaving = renamed to at
                                    store.set(templates.filterNot { it.id == renamed.id })
                                }
                                close()
                            }, kind = ButtonKind.GHOST, height = 36.dp)
                        } else {
                            AppButton(stringResource(R.string.modem_filter_template_cancel), ::close, kind = ButtonKind.GHOST, height = 36.dp)
                        }
                        AppButton(
                            stringResource(if (renamed == null && sameName != null) R.string.modem_filter_template_update else R.string.modem_filter_template_store),
                            ::store, height = 36.dp, enabled = canStore,
                        )
                    }
                }
                LaunchedEffect(openings) { if (naming == TemplateNaming.New) focus.requestFocus() }
            }
            Hairline(colors.border)
        }
    }
}

@Composable
private fun TemplateChip(name: String, on: Boolean, naming: Boolean, onClick: () -> Unit) {
    val colors = appColors
    val shape = RoundedCornerShape(8.dp)
    val lit by animateFloatAsState(if (on) 1f else 0f, tween(MOVE_MS, easing = MoveEase), label = "template-on")
    val deep by animateFloatAsState(if (naming) 1f else 0f, tween(MOVE_MS, easing = MoveEase), label = "template-naming")
    val rest = colors.foreground.copy(alpha = if (colors.isDark) 0.07f else 0.045f)
    Row(
        Modifier
            .background(lerp(lerp(rest, colors.primary.copy(alpha = 0.16f), lit), colors.primary.copy(alpha = 0.26f), deep), shape)
            .pressable(onClick, shape = shape, pressedScale = 0.96f)
            .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = AppType.smMedium, color = lerp(colors.foreground.copy(alpha = 0.85f), colors.foreground, lit), maxLines = 1, overflow = TextOverflow.Ellipsis)
        AnimatedVisibility(
            on,
            enter = fadeIn(tween(MOVE_MS, easing = MoveEase)) + expandHorizontally(tween(MOVE_MS, easing = MoveEase)),
            exit = fadeOut(tween(150)) + shrinkHorizontally(tween(MOVE_MS, easing = MoveEase)),
        ) {
            AppIcon(R.drawable.ic_edit, Modifier.padding(start = 6.dp), tint = colors.primary, size = 14.dp, description = stringResource(R.string.modem_filter_template_edit))
        }
    }
}

@Composable
private fun SaveChip(naming: Boolean, onClick: () -> Unit) {
    val colors = appColors
    val shape = RoundedCornerShape(8.dp)
    val deep by animateFloatAsState(if (naming) 1f else 0f, tween(MOVE_MS, easing = MoveEase), label = "save-naming")
    Row(
        Modifier
            .background(lerp(colors.primary.copy(alpha = 0f), colors.primary.copy(alpha = 0.16f), deep), shape)
            .pressable(onClick, shape = shape, pressedScale = 0.96f)
            .padding(start = 8.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(R.drawable.ic_plus, tint = colors.primary, size = 14.dp)
        Text(stringResource(R.string.modem_filter_template_save), style = AppType.smMedium, color = colors.primary, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
    }
}
