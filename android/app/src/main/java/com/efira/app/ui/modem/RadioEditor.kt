package com.efira.app.ui.modem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.efira.app.R
import com.efira.app.modem.ModemMonitor
import com.efira.app.modem.qc.ModemSwitch
import com.efira.app.modem.qc.RadioChoice
import com.efira.app.modem.qc.RadioControl
import com.efira.app.modem.qc.RadioGroup
import com.efira.app.modem.qc.RadioSetting
import com.efira.app.modem.qc.RadioSettings
import com.efira.app.ui.components.ButtonKind
import com.efira.app.ui.components.AppButton
import com.efira.app.ui.components.AppTextField
import com.efira.app.ui.components.pressable
import com.efira.app.ui.filters.Reveal
import com.efira.app.ui.settings.CardRows
import com.efira.app.ui.settings.DescriptionStyle
import com.efira.app.ui.settings.Group
import com.efira.app.ui.settings.ROW_GAP
import com.efira.app.ui.settings.ROW_PADDING
import com.efira.app.ui.settings.RowTitleStyle
import com.efira.app.ui.settings.SelectField
import com.efira.app.ui.settings.SelectOption
import com.efira.app.ui.settings.AppSwitch
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.launch

/**
 * Editor for the modem's NV items behind [RadioSettings] (root, Qualcomm) and the switches the modem keeps itself
 * ([RadioSettings.switches]). Writing takes the radio off for about two seconds (modem/qc/RadioControl). Live switches
 * act at once; the rest at the next modem start, which on an X52 restarts the whole phone. A switch the modem
 * refused waits for that start ([RadioControl.State.waiting]); after a restart asked for here the modem is read again.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RadioEditor(modem: ModemMonitor, slot: Int, bottom: Dp) {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<RadioControl.State?>(null) }
    // Pending changes belong to this SIM; the other SIM starts clean.
    var pending by remember(slot) { mutableStateOf(emptyMap<String, RadioChoice>()) }
    var pendingSwitches by remember(slot) { mutableStateOf(emptyMap<String, Boolean>()) }
    // Pending CA combos filter (on, text); null while unchanged.
    var pendingFilter by remember(slot) { mutableStateOf<Pair<Boolean, String>?>(null) }
    // Pending LTE UL CA and DL 256-QAM, written as one LTE category; null while unchanged.
    var pendingCategory by remember(slot) { mutableStateOf<RadioControl.Category?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember(slot) { mutableStateOf<String?>(null) }
    var done by remember(slot) { mutableStateOf<String?>(null) }
    var restart by remember { mutableStateOf(false) }
    // A modem restart asked for here since the last change, and what still did not apply after it.
    var askedHere by remember { mutableStateOf(false) }
    var askedAt by remember { mutableStateOf<Long?>(null) }
    var waitedFor by remember { mutableStateOf(emptyMap<String, RadioChoice>()) }
    var still by remember(slot) { mutableStateOf<String?>(null) }
    val status by modem.restart.collectAsStateWithLifecycle()
    val running = status?.running == true
    val blocked = restartBlock(modem)

    suspend fun reload() {
        state = runCatching { modem.radioRead(slot) }.onFailure { error = it.message ?: it.javaClass.simpleName }.getOrNull()
    }
    LaunchedEffect(slot) {
        busy = true
        reload()
        busy = false
    }
    fun restartModem() {
        askedHere = true
        askedAt = System.currentTimeMillis()
        waitedFor = state?.waiting.orEmpty()
        still = null
        modem.startRestart(slot)
    }
    LaunchedEffect(status) {
        val ended = status?.takeIf { !it.running } ?: return@LaunchedEffect
        val asked = askedAt ?: return@LaunchedEffect
        if (ended.startedAt < asked) return@LaunchedEffect
        askedAt = null
        busy = true
        reload()
        busy = false
        // The restart happened, so nothing waits for it any more.
        if (ended.error == null) {
            restart = false
            done = null
        }
        val now = state?.choices.orEmpty()
        still = waitedFor.entries.filter { (key, choice) -> now[key] != null && now[key] != choice }.joinToString(" ") { (key, choice) ->
            val title = RadioSettings.all.firstOrNull { it.key == key }?.title ?: key
            context.getString(if (choice == RadioChoice.ON) R.string.modem_radio_still_off else R.string.modem_radio_still_on, title)
        }.ifEmpty { null }
        waitedFor = emptyMap()
    }
    fun act(block: suspend () -> RadioControl.Applied) {
        if (busy) return
        busy = true
        error = null
        done = null
        // An earlier restart's outcome does not apply to this change.
        askedHere = false
        still = null
        scope.launch {
            val result = block()
            error = result.error
            if (result.error == null) {
                pending = emptyMap()
                pendingSwitches = emptyMap()
                pendingFilter = null
                pendingCategory = null
                done = context.getString(if (result.needsRestart) R.string.modem_radio_written else R.string.modem_radio_applied)
            }
            restart = restart || result.needsRestart
            reload()
            busy = false
        }
    }

    val now = state
    if (now == null) {
        Column(Modifier.fillMaxSize().padding(bottom = bottom)) {
            error?.let { Problem(stringResource(R.string.modem_forcing_failed, it)) }
            Text(stringResource(if (busy) R.string.modem_forcing_reading else R.string.modem_forcing_unread), style = AppType.sm, color = colors.mutedForeground, modifier = Modifier.padding(16.dp))
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
            for (group in RadioGroup.entries) {
                // Switches the modem lacks are skipped.
                val rows = ORDER.mapNotNull { key ->
                    RadioSettings.all.firstOrNull { it.key == key && it.group == group }
                        ?: RadioSettings.switches.firstOrNull { it.key == key && it.group == group && key in now.switches }
                }
                if (rows.isEmpty()) continue
                Group(group.name)
                CardRows {
                    for (row in rows) when (row) {
                        is RadioSetting -> {
                            val waits = now.waiting[row.key]?.takeIf { row.key !in pending }
                            SettingRow(row, pending[row.key] ?: now.choices.getValue(row.key), changed = row.key in pending, enabled = !busy, waits = waits, restarting = running, blocked = blocked, onRestart = ::restartModem) { choice ->
                                pending = if (choice == now.choices[row.key]) pending - row.key else pending + (row.key to choice)
                            }
                            if (row.key == "lte_ca") {
                                now.filter?.let { held ->
                                    FilterRow(held, pendingFilter ?: (held.on to held.text), changed = pendingFilter != null, enabled = !busy) { on, text ->
                                        // Back to the modem's state is no change, even with text typed while on.
                                        pendingFilter = (on to text).takeUnless { on == held.on && (!on || text.trim() == held.text) }
                                    }
                                }
                                // The modem doesn't report these; see [RadioControl.Category].
                                val category = pendingCategory ?: now.category
                                OnOffRow("LTE UL CA", null, category.uplinkCa, changed = category.uplinkCa != now.category.uplinkCa, enabled = !busy) { on ->
                                    pendingCategory = category.copy(uplinkCa = on).takeUnless { it == now.category }
                                }
                                OnOffRow("LTE DL 256-QAM / 1K-QAM", null, category.dl256, changed = category.dl256 != now.category.dl256, enabled = !busy) { on ->
                                    pendingCategory = category.copy(dl256 = on).takeUnless { it == now.category }
                                }
                            }
                        }
                        is ModemSwitch -> SwitchRow(row, pendingSwitches[row.key] ?: now.switches.getValue(row.key), changed = row.key in pendingSwitches, enabled = !busy) { on ->
                            pendingSwitches = if (on == now.switches[row.key]) pendingSwitches - row.key else pendingSwitches + (row.key to on)
                        }
                    }
                }
            }
            Text(stringResource(R.string.modem_radio_note), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp))
        }
        // Modem-kept switches apply with the radio on; NV writes need the low-power window.
        val window = pending.isNotEmpty() || pendingFilter != null || pendingCategory != null
        val changed = window || pendingSwitches.isNotEmpty()
        val failed = error
        val said = when {
            window -> stringResource(R.string.modem_radio_apply_note)
            restart -> stringResource(R.string.modem_radio_restart_note)
            changed -> null
            else -> done
        }
        val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
        Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = maxOf(bottom, keyboard + 8.dp))) {
            if (failed != null) Problem(stringResource(R.string.modem_forcing_failed, failed))
            if (askedHere) RestartStatusLine(status)
            still?.let { Text(it, style = AppType.sm, color = colors.amber, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) }
            if (failed == null && said != null) Text(said, style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp))
            RestartBlockedLine(blocked.takeIf { restart && now.waiting.isEmpty() }, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (now.backup) AppButton(stringResource(R.string.modem_radio_undo), { act { modem.radioUndo(slot) } }, kind = ButtonKind.OUTLINE, height = 36.dp, enabled = !busy)
                if (restart && now.waiting.isEmpty()) {
                    AppButton(
                        stringResource(if (running) R.string.modem_restart_waiting else R.string.modem_radio_restart),
                        ::restartModem,
                        kind = ButtonKind.OUTLINE, height = 36.dp, enabled = !busy && !running && blocked == null, loading = running,
                    )
                }
                AppButton(
                    stringResource(R.string.modem_forcing_apply), { act { modem.radioApply(slot, pending, pendingSwitches, pendingFilter, pendingCategory) } },
                    height = 36.dp, enabled = !busy && changed, loading = busy,
                )
            }
        }
    }
}

/** A setting row; with [onClick] the whole row toggles. Shared with ShannonPrefsEditor. */
@Composable
internal fun RadioRow(
    title: String, how: Int?, changed: Boolean, enabled: Boolean, onClick: (() -> Unit)? = null,
    below: (@Composable () -> Unit)? = null, control: @Composable () -> Unit,
) {
    val colors = appColors
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.pressable(onClick, enabled = enabled, shape = RectangleShape, pressedScale = 1f) else Modifier)
            .padding(horizontal = 16.dp, vertical = ROW_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ROW_GAP),
    ) {
        Column(Modifier.weight(1f)) {
            val ink by animateColorAsState(if (changed) colors.amber else colors.foreground, tween(CHANGE_MS), label = "radio-changed")
            Text(title, style = RowTitleStyle, color = ink)
            // [how] notes only what differs from the page's other rows (Data preferences: a modem restart); null otherwise.
            if (how != null) Text(stringResource(how), style = DescriptionStyle, color = colors.mutedForeground, modifier = Modifier.padding(top = 1.dp))
            below?.invoke()
        }
        control()
    }
}

/**
 * An NV setting: a three-way choice where the modem may decide itself or be forced on or off, else a switch. With only
 * default and off, the switch's on means [RadioChoice.DEFAULT].
 */
@Composable
private fun SettingRow(
    setting: RadioSetting, choice: RadioChoice, changed: Boolean, enabled: Boolean,
    waits: RadioChoice? = null, restarting: Boolean = false, blocked: String? = null, onRestart: () -> Unit = {}, onChoose: (RadioChoice) -> Unit,
) {
    val how = if (setting.live == null) R.string.modem_radio_after_restart else null
    val below: (@Composable () -> Unit)? = waits?.let { { WaitsForRestart(it, enabled, restarting, blocked, onRestart) } }
    if (RadioChoice.DEFAULT !in setting.choices) {
        OnOffRow(setting.title, how, choice == RadioChoice.ON, changed, enabled, below) { on -> onChoose(if (on) RadioChoice.ON else RadioChoice.OFF) }
        return
    }
    if (RadioChoice.ON !in setting.choices) {
        OnOffRow(setting.title, how, choice != RadioChoice.OFF, changed, enabled, below) { on -> onChoose(if (on) RadioChoice.DEFAULT else RadioChoice.OFF) }
        return
    }
    val labels = mapOf(
        RadioChoice.DEFAULT to stringResource(R.string.modem_radio_default),
        RadioChoice.ON to stringResource(R.string.modem_radio_on),
        RadioChoice.OFF to stringResource(R.string.modem_radio_off),
    )
    val options = setting.choices.map { SelectOption(it, labels.getValue(it)) }
    // Wide enough for the longest choice at any font size.
    val width = with(LocalDensity.current) { CHOICE_ROOM + AppType.sm.fontSize.toDp() * CHOICE_EMS }
    RadioRow(setting.title, how, changed, enabled, below = below) {
        SelectField(choice, options, onChoose, Modifier.width(width), enabled)
    }
}

/** A switch the modem keeps itself; applies at once. */
@Composable
private fun SwitchRow(switch: ModemSwitch, on: Boolean, changed: Boolean, enabled: Boolean, onChoose: (Boolean) -> Unit) {
    OnOffRow(switch.title, null, on, changed, enabled, onChoose = onChoose)
}

@Composable
internal fun OnOffRow(title: String, how: Int?, on: Boolean, changed: Boolean, enabled: Boolean, below: (@Composable () -> Unit)? = null, onChoose: (Boolean) -> Unit) {
    RadioRow(title, how, changed, enabled, onClick = { onChoose(!on) }, below = below) { AppSwitch(on, enabled, onToggle = { onChoose(!on) }) }
}

@Composable
private fun WaitsForRestart(waits: RadioChoice, enabled: Boolean, restarting: Boolean, blocked: String?, onRestart: () -> Unit) {
    Text(
        stringResource(if (waits == RadioChoice.ON) R.string.modem_radio_waits_on else R.string.modem_radio_waits_off),
        style = DescriptionStyle, color = appColors.amber, modifier = Modifier.padding(top = 1.dp),
    )
    AppButton(
        stringResource(if (restarting) R.string.modem_restart_waiting else R.string.modem_radio_restart), onRestart,
        Modifier.padding(top = 8.dp), kind = ButtonKind.OUTLINE, height = 32.dp, enabled = enabled && !restarting && blocked == null, loading = restarting,
    )
    RestartBlockedLine(blocked, Modifier.padding(top = 6.dp))
}

/**
 * The LTE CA combinations the modem may report to the SIM's network, in modem/qc/CaFilter syntax. The modem stores the
 * filter and reads it back; its effect on what the network sees is unverified.
 */
@Composable
private fun FilterRow(held: RadioControl.Filter, value: Pair<Boolean, String>, changed: Boolean, enabled: Boolean, onChange: (Boolean, String) -> Unit) {
    val (on, text) = value
    Column(Modifier.fillMaxWidth()) {
        OnOffRow("LTE CA combos filter · ${held.network.replace(' ', '\u00A0')}", null, on, changed, enabled) { onChange(it, text) }
        Reveal(on) {
            AppTextField(
                text, { onChange(true, it) }, "7c4c 3c4 1a4; 3a4a 1a4", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false), enabled = enabled && on, textStyle = AppType.sm,
            )
        }
    }
}

/** Colour change of a changed row's title, ms. */
private const val CHANGE_MS = 220

/** Three-way choice width: the field's padding and arrow, plus its longest text in ems. */
private val CHOICE_ROOM = 44.dp
private const val CHOICE_EMS = 6.3f

/** Row order by key, NV settings and modem-kept switches together. */
private val ORDER = listOf(
    "lte_ca", "lte_ul_256qam", "lte_rx",
    "endc", "endc_other_sim",
    "nr_ca", "nr_dc", "nr_ul_256qam", "nr_ul_mimo", "nr_dl_256qam", "nr_dl_mimo", "vonr",
    "nr_ul_ca", "nr_ul_mimo_fdd", "nr_ul_mimo_tdd", "nr_4rx_low", "nr_dl_1024qam_tdd", "nr_ul_tx_switch", "nr_ul_tx_switch_r17",
    "nr_nsa_ca_tf", "nr_nsa_ca_ff", "nr_nsa_ca_tt", "nr_segmentation", "nr_dss",
)
