package com.efira.app.ui.modem

import android.content.Context
import com.efira.app.modem.CellRole
import com.efira.app.modem.PlmnNames
import com.efira.app.modem.Reading
import com.efira.app.modem.asn1.CapabilityCombos
import com.efira.app.modem.asn1.CapabilityMessage
import com.efira.app.modem.log.ModemSession
import com.efira.app.modem.qc.CaComboSet
import com.efira.app.modem.qc.L3Message

/**
 * The phone a UE Capability Information went from, as its log describes it, and the network it went to: the serving
 * cell's MCC and MNC (null if no reading names them).
 */
internal class CapabilityOrigin(val device: String, val baseband: String, val mcc: String?, val mnc: String?)

/**
 * [CapabilityOrigin] of a message sent at [at] by the SIM in [slot]. The serving network is the reading's at that
 * moment, else the first one after it that names a network, up to [PLMN_AFTER_MS] later: the capability goes out while
 * the phone registers, and readings name the network only once it has. Blocking: unpacks up to one reading a second.
 */
internal fun capabilityOrigin(session: ModemSession, slot: Int, at: Long): CapabilityOrigin {
    val serving = (0..PLMN_AFTER_MS step 1_000L).asSequence().mapNotNull { after ->
        (session.readingAt(at + after).first as? Reading.Cells)?.snapshot?.sims?.firstOrNull { it.slot == slot }?.cells
            ?.firstOrNull { it.role == CellRole.PRIMARY && !it.mcc.isNullOrEmpty() && !it.mnc.isNullOrEmpty() }
    }.firstOrNull()
    // Android's baseband version repeats itself on some phones ("MPSS…,MPSS…").
    val baseband = session.meta.baseband.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty).distinct().joinToString(", ")
    return CapabilityOrigin(session.meta.device, baseband, serving?.mcc, serving?.mnc)
}

private const val PLMN_AFTER_MS = 60_000L

/**
 * A UE Capability Information's combinations as ComboShareSheet shares them: the lists, where they went (without
 * [origin], this phone and an unknown network), and the containers they come from as one message ([containersOf]
 * gives each answer's). Blocking: loads the network names and decodes the answers.
 */
internal fun capabilityShare(
    context: Context,
    app: String,
    message: L3Message,
    overview: CapabilityCombos.Overview,
    origin: CapabilityOrigin?,
    containersOf: (L3Message) -> List<Pair<String, ByteArray>>,
): Pair<CaComboSet, ComboSource> {
    val set = CaComboSet(overview.lte, overview.endc, overview.nrca, null, null, emptySet(), message.at, emptyList())
    val mcc = origin?.mcc
    val mnc = origin?.mnc
    val network = if (mcc == null || mnc == null) "" else PlmnNames.of(context).network(mcc, mnc)?.let { "$it ($mcc $mnc)" } ?: "$mcc $mnc"
    val asked = listOf(overview.requestedLte.joinToString(" ") { "B$it" }, overview.requestedNr.joinToString(" ") { "n$it" }).filter { it.isNotEmpty() }.joinToString(" ")
    val device = origin?.device ?: "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
    val from = if (overview.joined.isEmpty()) message.name else "${overview.joined.size + 1} × ${message.name}"
    val source = ComboSource(app, device, origin?.baseband.orEmpty(), message.at, from, sent = ComboSent(network, asked, joinedMessage(message, overview, containersOf)))
    return set to source
}

/**
 * The containers the overview shows as one UE Capability Information, in the RRC of [message] (LTE where NR has no
 * value for a container's RAT), in the order they were sent; null if a container cannot be had.
 */
private fun joinedMessage(message: L3Message, overview: CapabilityCombos.Overview, containersOf: (L3Message) -> List<Pair<String, ByteArray>>): ByteArray? {
    val own = containersOf(message).takeIf { it.isNotEmpty() } ?: return null
    val taken = overview.joined.sortedBy { it.message.at }.map { joined ->
        joined.message.at to containersOf(joined.message).filter { it.first in joined.rats }.takeIf { it.size == joined.rats.size }
    }
    if (taken.any { it.second == null }) return null
    val all = (taken.mapNotNull { (at, containers) -> containers?.let { at to it } } + (message.at to own)).sortedBy { it.first }.flatMap { it.second }
    val nr = message.layer == com.efira.app.modem.qc.L3Layer.NR_RRC
    return (if (nr) CapabilityMessage.nr(all) else null) ?: CapabilityMessage.lte(all)
}
