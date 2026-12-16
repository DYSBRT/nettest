package com.efira.app.ui.modem

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.efira.app.R
import com.efira.app.modem.ModemMonitor
import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.sec.ShannonCombos
import com.efira.app.modem.sec.UeCapBuild
import com.efira.app.modem.sec.UeCapEdit
import com.efira.app.modem.sec.UeCapModule
import com.efira.app.ui.components.ButtonKind
import com.efira.app.ui.components.AppButton
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.components.AppTextField
import com.efira.app.ui.components.pressable
import com.efira.app.ui.settings.Segment
import com.efira.app.ui.settings.Segmented
import com.efira.app.ui.settings.Spinner
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A user combination in the list: typed here, moved to the top from the file, or saved earlier (inserted ahead of the
 * file's). [add] is how it enters the file: as is, or written out and rebuilt against the file on every save.
 */
private class Own(val id: Int, val combo: CaCombo, val add: UeCapEdit.Addition, val saved: Boolean)

/**
 * Shows typed text in combination case ("3C4A-n78A") whatever the keyboard produced. Display only: rewriting the text
 * while typing makes the keyboard drop letters.
 */
private val Written = VisualTransformation { text -> TransformedText(AnnotatedString(UeCapBuild.tidy(text.text)), OffsetMapping.Identity) }

/** The combination the field was filled from: the file's ([own] false) or a user one. */
private class Taken(val own: Boolean, val id: Int)

/**
 * Edits a Shannon modem's combination files and installs them through the app's root module (modem/sec/UeCapModule).
 * Changes are always relative to the original file, which the module keeps: removed combinations (re-addable later),
 * and user combinations inserted before them, typed (modem/sec/UeCapBuild) or, for LTE, taken from the phone's other
 * LTE files. A file combination re-added unchanged only moves to the top, where the modem's count starts. Saving
 * applies at the next boot, or at once with a modem restart; reverting restores the vendor's (or other module's) file.
 */
@Composable
internal fun ColumnScope.UeCapEditor(modem: ModemMonitor, read: ShannonCombos.Result, onClose: () -> Unit, onSaved: () -> Unit) {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lte by rememberSaveable { mutableStateOf(read.lteFile != null) }
    val name = (if (lte) read.lteFile else read.nrFile) ?: read.nrFile
    var loaded by remember(name) { mutableStateOf<ModemMonitor.UeCapLoaded?>(null) }
    // Removed file combinations (saved and current), user combinations, and the dropped user ones.
    var removed by remember(name) { mutableStateOf(emptySet<Int>()) }
    var savedRemoved by remember(name) { mutableStateOf(emptySet<Int>()) }
    var own by remember(name) { mutableStateOf(emptyList<Own>()) }
    var dropped by remember(name) { mutableStateOf(emptySet<Int>()) }
    var extra by remember(name) { mutableStateOf<List<UeCapEdit.Entry>?>(null) }
    var added by remember(name) { mutableStateOf(emptySet<Int>()) }
    var loadingExtra by remember(name) { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var draft by rememberSaveable(name) { mutableStateOf("") }
    var taken by remember(name) { mutableStateOf<Taken?>(null) }
    var state by remember { mutableStateOf<UeCapModule.State?>(null) }
    var owners by remember(name) { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember(name) { mutableStateOf<String?>(null) }
    var done by remember(name) { mutableStateOf<String?>(null) }
    val restart by modem.restart.collectAsStateWithLifecycle()

    suspend fun reload() {
        val file = modem.uecapLoad(name, lte)
        // How the module's file differs from its original.
        val changes = file.ours?.let { UeCapEdit.changes(file.entries, it) }
        removed = changes?.removed.orEmpty()
        savedRemoved = removed
        own = changes?.added.orEmpty().filter { it.combo.bands.isNotEmpty() }.mapIndexed { id, entry ->
            // An entry pointing at feature sets added for it is rebuilt: those aren't the file's own.
            val whole = lte || file.catalog?.fits(entry.key.bytes) == true
            Own(id, entry.combo, if (whole) UeCapEdit.Addition.entry(entry) else UeCapEdit.Addition.written(UeCapBuild.bands(entry.combo)), saved = true)
        }
        dropped = emptySet()
        extra = null
        added = emptySet()
        taken = null
        loaded = file
    }
    LaunchedEffect(name) {
        error = null
        try {
            reload()
            state = modem.uecapState()
            owners = modem.uecapOwners(name)
        } catch (failure: Exception) {
            error = context.getString(R.string.modem_caps_read_failed, failure.message ?: failure.javaClass.simpleName)
        }
    }
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        done = null
        scope.launch {
            try {
                block()
            } catch (failure: UeCapBuild.Problem) {
                error = problemText(context, failure)
            } catch (failure: Exception) {
                error = context.getString(R.string.modem_forcing_failed, failure.message ?: failure.javaClass.simpleName)
            }
            state = runCatching { modem.uecapState() }.getOrNull() ?: state
            owners = runCatching { modem.uecapOwners(name) }.getOrDefault(owners)
            busy = false
        }
    }
    val ours = state?.files?.contains(name) == true
    val kept = own.filter { it.id !in dropped }
    fun save(now: Boolean) = run {
        val file = loaded ?: return@run
        val copied = extra.orEmpty().filterIndexed { i, _ -> i in added }.map { UeCapEdit.Addition.entry(it) }
        val changed = withContext(Dispatchers.Default) { UeCapEdit.compose(file.base, lte, removed, kept.map { it.add } + copied) }
        if (changed.contentEquals(file.base)) {
            // Everything reverted: the module has nothing to hold.
            if (ours) modem.uecapRemove(name)
            done = context.getString(R.string.uecap_given_back)
        } else {
            modem.uecapSave(name, changed, file.base, now, "−${removed.size} +${kept.size + copied.size}")
            done = context.getString(if (now) R.string.uecap_saved_now else R.string.uecap_saved_boot)
        }
        if (now) modem.startRestart(0)
        reload()
        onSaved()
    }

    // The combination being typed, built against the file on every keystroke so errors show at once.
    val catalog = loaded?.catalog
    val entries = loaded?.entries.orEmpty()
    val preview = remember(draft, catalog, entries, own, dropped, removed, taken) {
        if (draft.isBlank() || catalog == null) null else runCatching {
            catalog.build(UeCapBuild.parse(draft)).also { built ->
                // Already in the list, unless typed from that very one: adding removes the original, so it only moves
                // to the top, where the modem's count starts.
                val from = taken
                val moved = from != null && !from.own && entries.getOrNull(from.id)?.combo == built.combo
                val twin = own.any { it.id !in dropped && it.combo == built.combo && !(from?.own == true && from.id == it.id) } ||
                    (!moved && entries.any { it.index !in removed && it.combo == built.combo })
                if (twin) throw UeCapBuild.Problem(UeCapBuild.Kind.EXISTS)
            }
        }
    }
    fun addDraft() {
        val built = preview?.getOrNull() ?: return
        val from = taken
        // A file combination re-added unchanged goes in as the file has it: it only moves to the top.
        val moved = from?.takeIf { !it.own }?.let { entries.getOrNull(it.id) }?.takeIf { it.combo == built.combo }
        val add = when {
            moved != null -> UeCapEdit.Addition.entry(moved)
            lte -> UeCapEdit.Addition.entry(built.entry)
            else -> UeCapEdit.Addition.written(built.bands)
        }
        own = own + Own((own.maxOfOrNull { it.id } ?: -1) + 1, built.combo, add, saved = false)
        // Typed from a list combination: this one replaces it.
        if (from != null) if (from.own) dropped = dropped + from.id else removed = removed + from.id
        taken = null
        draft = ""
    }
    fun take(combo: CaCombo, from: Taken) {
        if (catalog == null || combo.bands.isEmpty()) return
        draft = UeCapBuild.notation(combo)
        taken = from
    }

    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 16.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).pressable(onClose, shape = CircleShape, pressedScale = 0.9f), contentAlignment = Alignment.Center) {
            AppIcon(R.drawable.ic_arrow_left, tint = colors.foreground, size = 18.dp, description = stringResource(R.string.modem_forcing_back))
        }
        Text(stringResource(R.string.uecap_edit_title), style = AppType.smMedium, color = colors.foreground, modifier = Modifier.weight(1f))
        if (loaded == null || busy) Spinner(colors.mutedForeground)
    }
    if (read.lteFile != null) {
        Segmented(
            listOf(Segment(true, "LTE CA"), Segment(false, "EN-DC · NR CA")), lte, { lte = it; query = "" },
            Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        )
    }
    Text(name.removeSuffix(".binarypb"), style = AppType.monoXs, color = colors.mutedForeground, modifier = Modifier.padding(horizontal = 16.dp))
    if (ours) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.uecap_ours, state?.disabled?.get(name).orEmpty().joinToString(", ").ifEmpty { "—" }), style = AppType.xs, color = colors.amber, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            AppButton(stringResource(R.string.uecap_give_back), { run { modem.uecapRemove(name); done = context.getString(R.string.uecap_given_back); reload(); onSaved() } }, kind = ButtonKind.OUTLINE, height = 32.dp, enabled = !busy)
        }
    } else if (owners.isNotEmpty()) {
        Text(stringResource(R.string.uecap_owner, owners.joinToString(", ")), style = AppType.xs, color = colors.amber, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }
    // Ours and another module both install the file (that one re-enabled, e.g. by its own update): which one wins
    // after a boot is undefined. Saving again disables the other module; reverting leaves the file to it.
    if (ours && owners.isNotEmpty()) {
        Text(stringResource(R.string.uecap_conflict, owners.joinToString(", ")), style = AppType.xs, color = colors.destructive, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }
    error?.let { Problem(it) }
    done?.let { Text(it, style = AppType.xs, color = colors.foreground, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
    RestartStatusLine(restart?.takeIf { done != null })
    AppTextField(
        query, { query = it }, stringResource(R.string.uecap_filter), Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        icon = R.drawable.ic_search, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    if (catalog != null) {
        AppTextField(
            draft, { draft = it; if (it.isBlank()) taken = null }, stringResource(if (lte) R.string.uecap_own_hint_lte else R.string.uecap_own_hint),
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
            icon = R.drawable.ic_plus,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { addDraft() }),
            visualTransformation = Written,
            trailing = {
                if (preview?.isSuccess == true) {
                    Spacer(Modifier.width(8.dp))
                    AppButton(stringResource(R.string.uecap_own_add), ::addDraft, height = 30.dp, contentPadding = PaddingValues(horizontal = 12.dp))
                }
            },
        )
        preview?.fold(
            onSuccess = { built ->
                ComboLine(built.combo, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
                for (note in built.notes) Text(noteText(context, note), style = AppType.xs, color = colors.amber, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
            },
            onFailure = { failure ->
                val text = (failure as? UeCapBuild.Problem)?.let { problemText(context, it) } ?: failure.message.orEmpty()
                if (text.isNotEmpty()) Text(text, style = AppType.xs, color = colors.destructive, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
            },
        )
    }
    Hairline(colors.border.copy(alpha = colors.border.alpha * 0.6f))
    // A number too long for a band ("n2833333333" overflows Int) becomes -1 and matches nothing.
    val wanted = remember(query) { Regex("\\d+").findAll(query).map { it.value.toIntOrNull() ?: -1 }.toList() }
    fun shown(combo: CaCombo) = wanted.all { band -> combo.bands.any { it.band == band } }
    val visible = remember(entries, wanted) { entries.filter { shown(it.combo) } }
    val mine = own.filter { shown(it.combo) }
    LazyColumn(Modifier.weight(1f, fill = false)) {
        item { Text(stringResource(if (lte) R.string.uecap_note_lte else R.string.uecap_note_nr, entries.size), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        if (mine.isNotEmpty()) {
            item { Text(stringResource(R.string.uecap_own_title), style = AppType.smMedium, color = colors.foreground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp)) }
            items(mine, key = { "o" + it.id }) { item ->
                ComboCheckRow(item.combo, item.id !in dropped, { dropped = if (item.id in dropped) dropped - item.id else dropped + item.id }) { take(item.combo, Taken(true, item.id)) }
            }
            item { Hairline(colors.border.copy(alpha = colors.border.alpha * 0.6f), Modifier.padding(top = 6.dp, bottom = 2.dp)) }
        }
        items(visible.take(SHOWN), key = { "e" + it.index }) { entry ->
            ComboCheckRow(entry.combo, entry.index !in removed, { removed = if (entry.index in removed) removed - entry.index else removed + entry.index }) { take(entry.combo, Taken(false, entry.index)) }
        }
        if (visible.size > SHOWN) item { Text(stringResource(R.string.nv_search_more, visible.size - SHOWN), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        if (lte) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.uecap_add_title), style = AppType.smMedium, color = colors.foreground, modifier = Modifier.weight(1f))
                    if (extra == null) {
                        AppButton(stringResource(R.string.uecap_add_show), {
                            if (!loadingExtra) {
                                loadingExtra = true
                                scope.launch {
                                    extra = runCatching { modem.uecapLteExtra(name, (entries.map { it.combo } + own.map { it.combo }).toSet()) }.getOrElse { error = it.message; emptyList() }
                                    loadingExtra = false
                                }
                            }
                        }, kind = ButtonKind.OUTLINE, height = 32.dp, loading = loadingExtra, enabled = !loadingExtra)
                    }
                }
            }
            extra?.let { list ->
                val more = list.withIndex().filter { shown(it.value.combo) }
                if (list.isEmpty()) item { Text(stringResource(R.string.uecap_add_none), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
                items(more.take(SHOWN), key = { "x" + it.index }) { (i, entry) ->
                    ComboCheckRow(entry.combo, i in added, { added = if (i in added) added - i else added + i }, null)
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
    Hairline(colors.border.copy(alpha = colors.border.alpha * 0.6f))
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).padding(bottom = LocalCapsBottom.current), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.uecap_counts, removed.size, kept.size + added.size), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.weight(1f))
        // Unsaved changes: a combination (un)ticked, or a user combination added or dropped.
        val any = removed != savedRemoved || added.isNotEmpty() || own.any { it.saved == (it.id in dropped) }
        AppButton(stringResource(R.string.uecap_save_boot), { save(false) }, kind = ButtonKind.OUTLINE, height = 34.dp, enabled = any && !busy && loaded != null)
        AppButton(stringResource(R.string.uecap_save_now), { save(true) }, height = 34.dp, enabled = any && !busy && loaded != null && restart?.running != true)
    }
}

/**
 * The source of each combination file when root modules install them (the LTE file, the carrier file, and the carrier
 * map that picks it): another module, the app's, or both (a conflict).
 */
@Composable
internal fun UeCapSources(modem: ModemMonitor, read: ShannonCombos.Result) {
    val colors = appColors
    var lines by remember(read) { mutableStateOf<List<Pair<String, Boolean>>>(emptyList()) }
    val ours = stringResource(R.string.uecap_source_ours)
    LaunchedEffect(read) {
        lines = runCatching {
            val state = modem.uecapState()
            listOfNotNull(read.lteFile, read.nrFile, MAP_FILE).distinct().mapNotNull { name ->
                val others = modem.uecapOwners(name)
                val mine = name in state.files
                val who = (if (mine) listOf(ours) else emptyList()) + others
                if (who.isEmpty()) null else "${name.removeSuffix(".binarypb")} ← ${who.joinToString(" + ")}" to (mine && others.isNotEmpty())
            }
        }.getOrDefault(emptyList())
    }
    if (lines.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp)) {
        Text(stringResource(R.string.uecap_sources), style = AppType.xs, color = colors.mutedForeground)
        for ((text, conflict) in lines) {
            Text(text + if (conflict) " — " + stringResource(R.string.uecap_source_conflict) else "", style = AppType.monoXs, color = if (conflict) colors.destructive else colors.mutedForeground)
        }
    }
}

private const val MAP_FILE = "ap_plmn_mapping.binarypb"

/** A combination with a checkbox: kept or added when ticked; a long press ([onHold]) copies it into the field. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ComboCheckRow(combo: CaCombo, checked: Boolean, onToggle: () -> Unit, onHold: (() -> Unit)?) {
    val colors = appColors
    Row(
        Modifier.fillMaxWidth().pressable(onToggle, shape = androidx.compose.ui.graphics.RectangleShape, pressedScale = 1f, onLongClick = onHold).padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(16.dp).background(if (checked) colors.primary else colors.foreground.copy(alpha = 0.12f), RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) { if (checked) AppIcon(R.drawable.ic_check, tint = colors.background, size = 12.dp) }
        }
        Column(Modifier.weight(1f)) {
            Text(downlink(combo, if (checked) colors.foreground else colors.mutedForeground, ModemInk.nr, colors.mutedForeground, LocalHighlights.current), style = AppType.sm, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(uplink(combo, colors.mutedForeground, colors.mutedForeground, LocalHighlights.current), style = AppType.xs, maxLines = 1)
    }
}

@Composable
private fun ComboLine(combo: CaCombo, modifier: Modifier) {
    val colors = appColors
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(downlink(combo, colors.foreground, ModemInk.nr, colors.mutedForeground, LocalHighlights.current), style = AppType.sm, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text(uplink(combo, colors.mutedForeground, colors.mutedForeground, LocalHighlights.current), style = AppType.xs, maxLines = 1)
    }
}

/** Why a combination can't be built, as display text. */
private fun problemText(context: Context, problem: UeCapBuild.Problem): String {
    fun of(text: String) = if (problem.what.isEmpty()) text.replaceFirstChar { it.titlecase() } else "${problem.what}: $text"
    return when (problem.kind) {
        UeCapBuild.Kind.EMPTY -> ""
        UeCapBuild.Kind.SYNTAX -> context.getString(R.string.uecap_p_syntax, problem.what)
        UeCapBuild.Kind.LAYERS -> context.getString(R.string.uecap_p_layers, problem.what)
        UeCapBuild.Kind.UL_LAYERS -> context.getString(R.string.uecap_p_ul_layers, problem.what)
        UeCapBuild.Kind.CLASS -> context.getString(R.string.uecap_p_class, problem.what)
        UeCapBuild.Kind.UL_CLASS -> context.getString(R.string.uecap_p_ul_class, problem.what)
        UeCapBuild.Kind.BAND -> context.getString(R.string.uecap_p_band, problem.what)
        UeCapBuild.Kind.MMWAVE -> context.getString(R.string.uecap_p_mmwave, problem.what)
        UeCapBuild.Kind.NR_IN_LTE -> context.getString(R.string.uecap_p_nr_in_lte, problem.what)
        UeCapBuild.Kind.NO_NR -> context.getString(R.string.uecap_p_no_nr)
        UeCapBuild.Kind.FEW_CARRIERS -> context.getString(R.string.uecap_p_few)
        UeCapBuild.Kind.NO_UPLINK -> context.getString(R.string.uecap_p_no_uplink)
        UeCapBuild.Kind.UPLINK_LTE -> context.getString(R.string.uecap_p_uplink_lte)
        UeCapBuild.Kind.UPLINK_NR -> context.getString(R.string.uecap_p_uplink_nr)
        UeCapBuild.Kind.UPLINK_MANY -> context.getString(R.string.uecap_p_uplink_many)
        UeCapBuild.Kind.TOO_MANY_BANDS -> of(context.getString(R.string.uecap_p_many_bands, problem.number))
        UeCapBuild.Kind.TOO_MANY_CARRIERS -> of(context.getString(R.string.uecap_p_many_carriers, problem.number))
        UeCapBuild.Kind.EXISTS -> context.getString(R.string.uecap_p_exists)
        UeCapBuild.Kind.NO_UL_SET -> context.getString(R.string.uecap_p_no_ul_set, problem.what)
        UeCapBuild.Kind.INTRA -> context.getString(R.string.uecap_p_intra, problem.what)
        UeCapBuild.Kind.TABLE_FULL -> context.getString(R.string.uecap_p_table)
        UeCapBuild.Kind.INTERNAL -> context.getString(R.string.uecap_p_internal)
    }
}

/** Where a combination goes beyond the file's own capabilities, as text. */
private fun noteText(context: Context, note: UeCapBuild.Note): String = when (note.kind) {
    UeCapBuild.NoteKind.LAYERS_ABOVE -> context.getString(R.string.uecap_n_layers, note.what, note.number)
    UeCapBuild.NoteKind.UL_LAYERS_ABOVE -> context.getString(R.string.uecap_n_ul_layers, note.what, note.number)
    UeCapBuild.NoteKind.CLASS_UNSEEN -> context.getString(R.string.uecap_n_class, note.what)
    UeCapBuild.NoteKind.SET_UNSEEN -> context.getString(R.string.uecap_n_set)
}

private const val SHOWN = 400
