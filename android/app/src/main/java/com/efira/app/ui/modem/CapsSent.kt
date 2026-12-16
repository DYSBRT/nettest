package com.efira.app.ui.modem

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.efira.app.R
import com.efira.app.modem.ModemMonitor
import com.efira.app.modem.asn1.AsnNode
import com.efira.app.modem.asn1.CapabilityCombos
import com.efira.app.modem.asn1.CapabilityExchange
import com.efira.app.modem.qc.CaCombo
import com.efira.app.modem.qc.CaComboSet
import com.efira.app.modem.qc.L3Message
import com.efira.app.modem.sec.ShannonCombos
import com.efira.app.modem.sec.ShannonVariant
import com.efira.app.ui.components.AppIcon
import com.efira.app.ui.settings.CardNote
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A UE Capability Information with combinations in it, and its overview with the rest of its exchange. */
internal class SentCapability(val message: L3Message, val overview: CapabilityCombos.Overview)

/**
 * The newest UE Capability Information in [messages] (one SIM's, in time order) with combinations in it, joined with
 * the other answers of its exchange ([CapabilityExchange]). The newest answers often carry only UTRA or GERAN (asked
 * before a call); those are passed over by their summary, and at most [TRIES] others are decoded. Blocking.
 */
internal fun lastSentCapability(messages: List<L3Message>, decode: (L3Message) -> AsnNode?): SentCapability? {
    var tried = 0
    for (index in messages.indices.reversed()) {
        val message = messages[index]
        if (!CapabilityCombos.isCapability(message)) continue
        if (CapabilityExchange.rats(message)?.none { it in LISTED_RATS } == true) continue
        if (++tried > TRIES) break
        val tree = decode(message) ?: continue
        val others = CapabilityExchange.answers(messages, message).map { other -> CapabilityCombos.Answer(other) { decode(other) } }
        val overview = CapabilityCombos.of(tree, others)?.takeIf { !it.empty } ?: continue
        return SentCapability(message, overview)
    }
    return null
}

/**
 * An Exynos 5300's EN-DC and NR CA for this phone: the carrier file's combinations of its hardware variant ([bit]), with
 * LTE CA from the answer that confirmed the variant ([sent]).
 */
internal class VariantCombos(val series: ShannonCombos.Series, val bit: Int, val endc: List<CaCombo>, val nrca: List<CaCombo>, val sent: SentCapability) {
    /** The lists as shown, for sharing. */
    val set: CaComboSet get() = CaComboSet(sent.overview.lte, endc, nrca, null, null, emptySet(), sent.message.at, emptyList(), files = listOf(series.name))
}

/** [series]'s lists for this phone when its model has a known bit ([ShannonVariant.BIT]) that [sent] confirms; null else. */
internal fun variantCombos(series: ShannonCombos.Series, sent: SentCapability): VariantCombos? {
    val bit = series.sku?.let { ShannonVariant.BIT[it.uppercase(Locale.ROOT)] } ?: return null
    val overview = sent.overview
    if (!ShannonVariant.confirms(series.log, bit, overview.endc.orEmpty(), overview.nrca.orEmpty(), overview.requestedLte, overview.requestedNr)) return null
    val (endc, nrca) = series.file.variant(bit)
    return VariantCombos(series, bit, endc, nrca, sent)
}

/** RAT containers that hold combinations. */
private val LISTED_RATS = setOf("eutra", "nr", "eutra-nr")

private const val TRIES = 12

/**
 * Info → CA on a Shannon modem without combination files of its own ([series]: with files of its whole phone series):
 * the combinations of the newest UE Capability Information the SIM in [slot] sent in the live session
 * ([lastSentCapability]), under a note that they are only what the network asked about. With the series' files read
 * ([files]) and the answer confirming the phone's variant, EN-DC and NR CA come from the file instead
 * ([variantCombos]). Looked for again every [LOOK_MS] while shown, so an answer sent meanwhile (after airplane mode)
 * takes the place of the lists. [onSent] and [onVariant] get what is shown, for sharing; [onShown] the list as filtered.
 */
@Composable
internal fun ColumnScope.SentCombos(
    modem: ModemMonitor,
    slot: Int?,
    series: Boolean,
    files: ShannonCombos.Series?,
    onSent: (SentCapability?) -> Unit,
    onVariant: (VariantCombos?) -> Unit,
    onShown: (ComboShown) -> Unit,
) {
    var sent by remember(slot) { mutableStateOf<SentCapability?>(null) }
    var variant by remember(slot) { mutableStateOf<VariantCombos?>(null) }
    var looked by remember(slot) { mutableStateOf(false) }
    val report by rememberUpdatedState(onSent)
    val reportVariant by rememberUpdatedState(onVariant)
    LaunchedEffect(slot, files) {
        var newest: L3Message? = null
        while (true) {
            val list = slot?.let { modem.session.value?.messagesUpTo(it) }.orEmpty()
            val last = list.lastOrNull(CapabilityCombos::isCapability)
            if (last !== newest) {
                newest = last
                val found = if (last == null) null else withContext(Dispatchers.Default) { lastSentCapability(list, modem.decoder::decode) }
                variant = if (found == null || files == null) null else withContext(Dispatchers.Default) { variantCombos(files, found) }
                sent = found
            }
            looked = true
            delay(LOOK_MS)
        }
    }
    LaunchedEffect(sent) { report(sent) }
    LaunchedEffect(variant) { reportVariant(variant) }
    AnimatedContent(
        sent to variant, Modifier.fillMaxSize(),
        transitionSpec = { fadeIn(tween(220, delayMillis = 40)) togetherWith fadeOut(tween(150)) },
        contentKey = { (shown, mine) -> shown?.message to mine?.bit },
        label = "sentCombos",
    ) { (shown, mine) ->
        if (mine != null) {
            Column(Modifier.fillMaxSize()) { VariantLists(mine, (slot ?: 0) + 1, onShown) }
        } else if (shown == null) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = LocalCapsBottom.current)) {
                Spacer(Modifier.height(8.dp))
                AnimatedVisibility(looked, enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) {
                    CardNote(stringResource(if (series) R.string.modem_caps_shannon_series_files else R.string.modem_caps_shannon_no_files, (slot ?: 0) + 1))
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) { SentLists(shown, (slot ?: 0) + 1, series, onShown) }
        }
    }
}

@Composable
private fun ColumnScope.SentLists(sent: SentCapability, sim: Int, series: Boolean, onShown: (ComboShown) -> Unit) {
    val context = LocalContext.current
    val lines = remember(sent) { overviewLines(context, sent.overview, sent.message.at) }
    val fold = rememberComboFold()
    Column(Modifier.fillMaxWidth().folding(fold)) {
        val at = remember(sent) { SimpleDateFormat("dd.MM HH:mm", Locale.US).format(Date(sent.message.at)) }
        SentNote(stringResource(if (series) R.string.modem_caps_sent_note_series else R.string.modem_caps_sent_note, sim, at))
        for ((title, value) in lines) CapsLine(title, value)
    }
    // LTE CA first where there is one, as with the files.
    ComboTabs(sent.overview.lte, sent.overview.endc, sent.overview.nrca, fold = fold, onShown = onShown)
}

@Composable
private fun ColumnScope.VariantLists(mine: VariantCombos, sim: Int, onShown: (ComboShown) -> Unit) {
    val colors = appColors
    val fold = rememberComboFold()
    Column(Modifier.fillMaxWidth().folding(fold)) {
        val format = remember { SimpleDateFormat("dd.MM HH:mm", Locale.US) }
        val asked = if (mine.series.askedAt > 0) " · " + stringResource(R.string.modem_caps_shannon_asked, format.format(Date(mine.series.askedAt))) else ""
        Text(
            mine.series.name.removeSuffix(".binarypb") + asked,
            style = AppType.xs, color = colors.mutedForeground, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
        )
        SentNote(stringResource(R.string.modem_caps_variant_note, mine.series.sku.orEmpty(), sim, format.format(Date(mine.sent.message.at))))
    }
    ComboTabs(mine.sent.overview.lte, mine.endc, mine.nrca, fold = fold, onShown = onShown)
}

/** The amber note over the lists: where they come from, and that they are not the modem's whole list. */
@Composable
private fun SentNote(text: String) {
    val colors = appColors
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp)
            .background(colors.amber.copy(alpha = if (colors.isDark) 0.14f else 0.1f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppIcon(R.drawable.ic_alert_circle, tint = colors.amber, size = 14.dp, modifier = Modifier.padding(top = 1.dp))
        Text(text, style = AppType.xs, color = colors.foreground, modifier = Modifier.weight(1f))
    }
}

/** How often the session is looked at for a newer UE Capability Information while the lists are shown. */
private const val LOOK_MS = 2_000L
