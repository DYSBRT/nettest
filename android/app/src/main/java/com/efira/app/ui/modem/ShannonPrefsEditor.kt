package com.efira.app.ui.modem

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.efira.app.R
import com.efira.app.modem.ModemMonitor
import com.efira.app.modem.sec.UeCapPrefs
import com.efira.app.ui.components.ButtonKind
import com.efira.app.ui.components.AppButton
import com.efira.app.ui.settings.CardRows
import com.efira.app.ui.settings.Group
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Data preferences for a Pixel's Shannon modem (root with a module system: Magisk, KernelSU). Its NV has no switches
 * for these, so they edit the combination file the modem builds its capability from (modem/sec/UeCapPrefs), mounted by
 * the app's root module (modem/sec/UeCapModule). Applying restarts the modem, shared_modem_platform first
 * (ModemMonitor.restartModem): about ten seconds without service on both SIMs. Another module mounting the same file is
 * disabled while ours has it. Only rows present in the phone's own file are offered.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShannonPrefsEditor(modem: ModemMonitor, slot: Int, bottom: Dp) {
    val colors = appColors
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ModemMonitor.ShannonPrefs?>(null) }
    var pending by remember { mutableStateOf(emptyMap<UeCapPrefs.Pref, Boolean>()) }
    var busy by remember { mutableStateOf(false) }
    // A read error clears on the next good read; an apply error on the next change.
    var readError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var askedAt by remember { mutableStateOf<Long?>(null) }
    var askedHere by remember { mutableStateOf(false) }
    val status by modem.restart.collectAsStateWithLifecycle()
    val running = status?.running == true

    suspend fun reload() {
        val read = runCatching { modem.shannonPrefs() }
        readError = read.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
        // A failed read keeps the previous state.
        read.getOrNull()?.let { state = it }
    }
    LaunchedEffect(Unit) {
        busy = true
        reload()
        busy = false
    }
    fun restartModem() {
        askedAt = System.currentTimeMillis()
        askedHere = true
        modem.startRestart(slot)
    }
    // After our restart, keep reading until the modem has requested the file. shared_modem_platform records that some
    // seconds after the modem answers, and reading earlier would report the change as not taken.
    LaunchedEffect(status) {
        val ended = status?.takeIf { !it.running } ?: return@LaunchedEffect
        val asked = askedAt ?: return@LaunchedEffect
        if (ended.startedAt < asked) return@LaunchedEffect
        askedAt = null
        busy = true
        for (attempt in 0 until TAKEN_TRIES) {
            reload()
            if (ended.error != null || state?.waiting != true) break
            delay(TAKEN_STEP_MS)
        }
        busy = false
    }
    /** Writes each file of [off] (by name) with those rows off, then restarts the modem. */
    fun apply(off: Map<String, Set<UeCapPrefs.Pref>>) {
        if (off.isEmpty() || busy || running) return
        busy = true
        error = null
        askedHere = false
        scope.launch {
            val failure = runCatching { modem.shannonPrefsApply(off) }.exceptionOrNull()
            if (failure == null) {
                pending = emptyMap()
                restartModem()
            } else {
                error = failure.message ?: failure.javaClass.simpleName
            }
            reload()
            busy = false
        }
    }

    val now = state
    if (now == null) {
        Column(Modifier.fillMaxSize().padding(bottom = bottom)) {
            readError?.let { Problem(stringResource(R.string.modem_forcing_failed, it)) }
            Text(stringResource(if (busy) R.string.modem_forcing_reading else R.string.modem_forcing_unread), style = AppType.sm, color = colors.mutedForeground, modifier = Modifier.padding(16.dp))
        }
        return
    }
    // The LTE CA file comes first, matching the Qualcomm editor's LTE-before-NR order.
    val fileOf = now.files.flatMap { file -> file.available.map { it to file } }.toMap()
    val rows = UeCapPrefs.Pref.entries.filter { it in fileOf }
    fun held(pref: UeCapPrefs.Pref) = pref !in fileOf.getValue(pref).off
    val owners = now.files.flatMap { it.owners }.distinct()
    val disabled = now.files.flatMap { it.disabled }.distinct()
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
            Text(stringResource(R.string.shannon_prefs_note, now.files.joinToString(", ") { it.name }), style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp))
            Said(!now.modules, stringResource(R.string.shannon_prefs_no_modules), colors.destructive)
            // KernelSU 3 and later with no metamodule: nothing mounts the module's files at boot.
            Said(now.modules && now.unmounted, stringResource(R.string.shannon_prefs_no_metamodule), colors.amber)
            Said(now.modules && owners.isNotEmpty(), stringResource(R.string.shannon_prefs_owner, owners.joinToString(", ")), colors.amber)
            Said(disabled.isNotEmpty(), stringResource(R.string.shannon_prefs_disabled, disabled.joinToString(", ")), colors.amber)
            Said(now.waiting && !running, stringResource(R.string.shannon_prefs_waiting), colors.amber)
            if (rows.isEmpty()) {
                Text(stringResource(R.string.shannon_prefs_none), style = AppType.sm, color = colors.mutedForeground, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 14.dp))
            } else {
                for ((lte, group) in rows.groupBy { it.lte }.toList().sortedBy { !it.first }) {
                    Group(if (lte) "LTE" else "NR")
                    CardRows {
                        for (pref in group) {
                            val on = pending[pref] ?: held(pref)
                            // All rows need a modem restart, noted once; only a row narrower than its Qualcomm namesake
                            // gets its own note.
                            val how = if (pref == UeCapPrefs.Pref.LTE_DL_MIMO_CA) R.string.shannon_prefs_how_ca_only else null
                            OnOffRow(pref.title, how, on, changed = pref in pending, enabled = !busy && !running && now.modules) { wanted ->
                                pending = if (wanted == held(pref)) pending - pref else pending + (pref to wanted)
                            }
                        }
                    }
                }
            }
        }
        // Each file whose rows changed, with all of its rows that end up off.
        val off = now.files.associate { file -> file.name to rows.filter { fileOf[it] == file && !(pending[it] ?: held(it)) }.toSet() }
            .filter { (name, prefs) -> prefs != now.files.first { it.name == name }.off }
        val changed = pending.isNotEmpty()
        Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = bottom)) {
            (error ?: readError)?.let { Problem(stringResource(R.string.modem_forcing_failed, it)) }
            if (askedHere) RestartStatusLine(status)
            Said(changed, stringResource(R.string.shannon_prefs_apply_note), colors.mutedForeground, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val anyOff = now.files.filter { it.off.isNotEmpty() }
                if (anyOff.isNotEmpty()) {
                    AppButton(stringResource(R.string.modem_radio_undo), { apply(anyOff.associate { it.name to emptySet() }) }, kind = ButtonKind.OUTLINE, height = 36.dp, enabled = !busy && !running)
                }
                if (now.waiting && !changed) {
                    AppButton(
                        stringResource(if (running) R.string.modem_restart_waiting else R.string.modem_radio_restart), ::restartModem,
                        kind = ButtonKind.OUTLINE, height = 36.dp, enabled = !busy && !running, loading = running,
                    )
                }
                AppButton(stringResource(R.string.modem_forcing_apply), { apply(off) }, height = 36.dp, enabled = !busy && !running && changed && now.modules, loading = busy || running)
            }
        }
    }
}

@Composable
private fun Said(shown: Boolean, text: String, color: Color, modifier: Modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp)) {
    // Keeps the last text while the line folds away.
    val last = remember { arrayOfNulls<String>(1) }
    if (shown) last[0] = text
    AnimatedVisibility(
        shown,
        enter = fadeIn(tween(SAID_MS)) + expandVertically(tween(SAID_MS)),
        exit = fadeOut(tween(SAID_MS)) + shrinkVertically(tween(SAID_MS)),
    ) {
        Text(last[0] ?: text, style = AppType.xs, color = color, modifier = modifier)
    }
}

private const val SAID_MS = 220

/** Wait for the modem to request the file after a restart: 8 reads 2 s apart. */
private const val TAKEN_TRIES = 8
private const val TAKEN_STEP_MS = 2_000L
