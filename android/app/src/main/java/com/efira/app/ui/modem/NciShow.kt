package com.efira.app.ui.modem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.efira.app.R
import com.efira.app.EfiraApp
import com.efira.app.core.NrCellIdFormat
import com.efira.app.core.PciFormat
import com.efira.app.core.Settings
import com.efira.app.modem.GnbLengthInfo
import com.efira.app.modem.GnbLengths
import com.efira.app.modem.NciSplit
import com.efira.app.modem.Rat
import androidx.compose.material3.Text
import com.efira.app.ui.settings.SelectField
import com.efira.app.ui.settings.SelectOption
import com.efira.app.ui.settings.plain
import com.efira.app.ui.statistics.Hairline
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors

/**
 * How NR cell identities are written: the chosen format and the gNB ID length to split at, either fixed or, on auto,
 * the network's as learned by [GnbLengths] (24 bits until known).
 */
@Immutable
class NciShow(val format: NrCellIdFormat, private val picked: Int, private val learned: Map<String, GnbLengthInfo>) {
    /** gNB ID length for splitting this network's NCIs. */
    fun bits(mcc: String?, mnc: String?): Int =
        if (picked != Settings.GNB_LENGTH_AUTO) picked else GnbLengths.key(mcc, mnc)?.let { learned[it]?.bits } ?: NciSplit.DEFAULT

    val title: String get() = if (format.split) "gNB / Cell" else "Cell ID"

    /** A gNB number in the format's base. */
    fun number(value: Long): String = if (format.hex) value.toString(16).uppercase() else value.toString()

    fun write(nci: Long, mcc: String?, mnc: String?): String = NciSplit.format(nci, format, bits(mcc, mnc))

    /** The whole NCI in the format's base. */
    fun whole(nci: Long): String = NciSplit.format(nci, if (format.hex) NrCellIdFormat.HEX else NrCellIdFormat.DECIMAL, NciSplit.DEFAULT)

    /** The NCI split into gNB and cell, in the format's base. */
    fun split(nci: Long, mcc: String?, mnc: String?): String =
        NciSplit.format(nci, if (format.hex) NrCellIdFormat.GNB_CELL_HEX else NrCellIdFormat.GNB_CELL, bits(mcc, mnc))
}

/** Provided along with the page size by ModemSized. */
val LocalNciShow = staticCompositionLocalOf { NciShow(NrCellIdFormat.GNB_CELL, Settings.GNB_LENGTH_AUTO, emptyMap()) }

/** NR identity format for the SIM in [slot]: its own settings, else those for all SIMs. */
@Composable
internal fun rememberNciShow(services: EfiraApp.Services, slot: Int?): NciShow {
    val format = services.settings.nrCellIdFormat.collect(slot)
    val picked = services.settings.gnbLength.collect(slot)
    val learned by services.modem.gnbLengths.state.collectAsStateWithLifecycle()
    return remember(format, picked, learned) { NciShow(format, picked, learned) }
}

/** PCI format, provided along with the page size by ModemSized. */
val LocalPciFormat = staticCompositionLocalOf { PciFormat.PCI_PHYID }

/**
 * A PCI in the chosen format. UMTS scrambling codes stay as they are; a GSM BSIC is written as NCC and BCC, one digit
 * each ("21" for NCC 2, BCC 1).
 */
internal fun PciFormat.id(rat: Rat, value: Int): String = when (rat) {
    Rat.LTE, Rat.NR -> write(value)
    Rat.GSM -> "${(value shr 3) and 7}${value and 7}"
    else -> value.toString()
}

@Composable
internal fun PciOption(state: InScope<PciFormat>, example: Int?) {
    val pci = example ?: 494
    ScopedStackedRow(stringResource(R.string.modem_pci_format), state) {
        SelectField(
            state.value,
            listOf(
                SelectOption(PciFormat.DECIMAL, stringResource(R.string.modem_nci_decimal), hint = PciFormat.DECIMAL.write(pci)),
                SelectOption(PciFormat.HEX, stringResource(R.string.modem_nci_hex), hint = PciFormat.HEX.write(pci)),
                SelectOption(PciFormat.GROUP_PHYID, stringResource(R.string.modem_pci_group_phyid), hint = PciFormat.GROUP_PHYID.write(pci)),
                SelectOption(PciFormat.PCI_PHYID, stringResource(R.string.modem_pci_pci_phyid), hint = PciFormat.PCI_PHYID.write(pci)),
            ),
            state::set,
        )
    }
}

@Composable
internal fun NciOptions(services: EfiraApp.Services, scope: Int?, mcc: String?, mnc: String?, network: String?) {
    val colors = appColors
    val format = services.settings.nrCellIdFormat.inScope(scope)
    val picked = services.settings.gnbLength.inScope(scope)
    val learned by services.modem.gnbLengths.state.collectAsStateWithLifecycle()
    ScopedStackedRow(stringResource(R.string.modem_nci_format), format) {
        SelectField(
            format.value,
            listOf(
                SelectOption(NrCellIdFormat.DECIMAL, stringResource(R.string.modem_nci_decimal)),
                SelectOption(NrCellIdFormat.HEX, stringResource(R.string.modem_nci_hex)),
                SelectOption(NrCellIdFormat.GNB_CELL, stringResource(R.string.modem_nci_gnb_cell)),
                SelectOption(NrCellIdFormat.GNB_CELL_HEX, stringResource(R.string.modem_nci_gnb_cell_hex)),
            ),
            format::set,
        )
    }
    Hairline(colors.border.copy(alpha = colors.border.alpha * 0.6f))
    @Composable
    fun bits(count: Int) = pluralStringResource(R.plurals.modem_bits, count, count)
    @Composable
    fun split(gnb: Int) = stringResource(R.string.modem_gnb_length_split, bits(gnb), bits(NciSplit.NCI_BITS - gnb))
    val plmn = GnbLengths.key(mcc, mnc)
    val info = plmn?.let { learned[it] }
    val auto = info?.bits ?: NciSplit.DEFAULT
    val name = plmn?.let { key -> network?.let { "$it (${key.replace('-', ' ')})" } ?: key.replace('-', ' ') }
    val guess = info?.guess
    val status = when {
        name == null -> null
        info?.broadcast != null -> stringResource(R.string.modem_gnb_auto_broadcast, name, split(info.broadcast))
        guess != null && guess.sure -> stringResource(R.string.modem_gnb_auto_cells, name, split(guess.bits), guess.gnbs)
        guess != null -> stringResource(R.string.modem_gnb_auto_few, name, split(auto), split(guess.bits), guess.gnbs, NciSplit.ENOUGH_GNBS)
        info != null && info.ncis > 0 -> stringResource(R.string.modem_gnb_auto_unclear, name, split(auto), info.ncis)
        else -> stringResource(R.string.modem_gnb_auto_none, name, split(auto))
    }
    ScopedStackedRow(stringResource(R.string.modem_gnb_length), picked) {
        val options = listOf(SelectOption(Settings.GNB_LENGTH_AUTO, stringResource(R.string.modem_gnb_length_auto), hint = "$auto + ${NciSplit.NCI_BITS - auto}")) +
            NciSplit.LENGTHS.map { SelectOption(it, split(it)) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectField(picked.value, options, picked::set)
            if (status != null) Text(status, style = AppType.xs, color = colors.mutedForeground)
        }
    }
}
