package com.efira.app.modem

import com.efira.app.modem.asn1.AsnNode
import com.efira.app.modem.asn1.MessageCarriers
import com.efira.app.modem.qc.L3Message

/**
 * A carrier of the current site: broadcast by the serving cell for reselection (SIB3 its own, SIB5 other LTE, SIB24
 * NR, SIB6 UMTS) and/or configured for measurement while connected (a reconfiguration's measurement object).
 */
data class SiteCarrier(
    val rat: Rat,
    val channel: Int,
    val band: Int?,
    val widthMhz: Double?,
    /** Reselection priority with the sub-priority as tenths; null if not broadcast. */
    val priority: Double?,
    val broadcast: Boolean,
    val measured: Boolean,
)

/**
 * Carriers each cell named (root, Qualcomm), merged over all its messages (MessageCarriers parses each). Kept in memory
 * per cell ([BroadcastTracker.key]: SIM, EARFCN and PCI of the cell the message came on).
 */
class SiteCarrierTracker(private val decode: (L3Message) -> AsnNode?) {
    private class Seen(var band: Int?, var widthMhz: Double?, var priority: Double?, var broadcast: Boolean, var measured: Boolean)

    private val cells = LinkedHashMap<String, LinkedHashMap<Pair<Rat, Int>, Seen>>()

    /**
     * Each cell's list as last handed out, until the cell changes: a session keeps every snapshot, and one snapshot
     * per change of any cell made a new list for each of up to [KEPT] cells.
     */
    private val lists = HashMap<String, List<SiteCarrier>>()

    /** A snapshot: cell key → its carriers, LTE first, highest priority first. */
    @Synchronized
    fun carriers(): Map<String, List<SiteCarrier>> = cells.mapValues { (key, seen) ->
        lists.getOrPut(key) {
            seen.map { (id, it) -> SiteCarrier(id.first, id.second, it.band, it.widthMhz, it.priority, it.broadcast, it.measured) }
                .sortedWith(compareBy<SiteCarrier>({ it.rat.ordinal != Rat.LTE.ordinal }, { it.rat.ordinal }, { -(it.priority ?: -1.0) }, { it.band ?: 0 }, { it.channel }))
        }
    }

    /**
     * True if the message added something. [serving] is the SIM's serving LTE cell (EARFCN, PCI) from the readings, for
     * logs that don't name the message's cell (Shannon).
     */
    @Synchronized
    fun on(message: L3Message, serving: Pair<Int, Int>? = null): Boolean {
        if (!MessageCarriers.isCandidate(message)) return false
        val earfcn = message.arfcn ?: serving?.first ?: return false
        val pci = message.pci ?: serving?.second ?: return false
        val key = BroadcastTracker.key(message.sim - 1, earfcn, pci)
        val named = MessageCarriers.all(message, decode(message) ?: return false, own = earfcn)
        if (named.isEmpty()) return false
        if (cells.size >= KEPT && key !in cells) {
            cells.clear()
            lists.clear()
        }
        val carriers = cells.getOrPut(key) { LinkedHashMap() }
        var told = false
        for (carrier in named) {
            val broadcast = carrier.source.startsWith("SIB")
            val seen = carriers.getOrPut(carrier.rat to carrier.channel) { told = true; Seen(null, null, null, false, false) }
            val before = listOf(seen.band, seen.widthMhz, seen.priority, seen.broadcast, seen.measured)
            if (carrier.band != null) seen.band = carrier.band
            if (carrier.widthMhz != null) seen.widthMhz = carrier.widthMhz
            if (broadcast && carrier.priority != null) seen.priority = carrier.priority
            seen.broadcast = seen.broadcast || broadcast
            seen.measured = seen.measured || !broadcast
            if (before != listOf(seen.band, seen.widthMhz, seen.priority, seen.broadcast, seen.measured)) told = true
        }
        if (told) lists.remove(key)
        return told
    }

    private companion object {
        const val KEPT = 100
    }
}
