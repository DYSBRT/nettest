package com.efira.app.modem

import com.efira.app.modem.asn1.AsnNode
import com.efira.app.modem.qc.L3Layer
import com.efira.app.modem.qc.L3Message

/**
 * One TDD pattern (tdd-UL-DL-ConfigurationCommon pattern1 or pattern2): period, downlink slots at the start plus
 * downlink symbols of the next slot, uplink slots at the end plus uplink symbols of the slot before them.
 */
data class TddPattern(val periodMs: Double, val downSlots: Int, val downSymbols: Int, val upSlots: Int, val upSymbols: Int)

/**
 * An NR carrier's band and TDD patterns from RRC (none for FDD). [widthMhz] is the carrier's downlink width
 * (frequencyInfoDL scs-SpecificCarrierList): the whole carrier, not the BWP the phone is in. O2.de's n78 is 189 RBs =
 * 70 MHz with a 162-RB initial BWP, and an Exynos 5400 reports 60 MHz there in idle. An SCell's [pci] and SSB channel
 * ([ssbArfcn]) come from its sCellConfigCommon; an SpCell's are in its frame.
 */
data class NrDuplexing(
    val band: Int?,
    val patterns: List<TddPattern>,
    val widthMhz: Int? = null,
    val pci: Int? = null,
    val ssbArfcn: Long? = null,
    /**
     * An SCell's: whether RRC gave it an uplink (sCellConfigDedicated uplinkConfig or supplementaryUplink). Set when the
     * SCell is added; a change can add one (Need M), only release and add takes it away. vodafone.de SA moves the
     * uplink between its n28 and n3 SCells this way within seconds. Null for an SpCell, which always has one.
     */
    val uplink: Boolean? = null,
    /**
     * The cell's limit on transmit power, dBm: frequencyInfoUL p-Max (vodafone.de: 26 on n78, 23 on n28). Null where
     * RRC gave none: then the phone's own maximum applies.
     */
    val pMax: Int? = null,
)

/** What RRC gave for an NR frequency (keyed by SSB channel): SSB subcarrier spacing (kHz) and band, where given. */
data class SsbCarrier(val spacingKhz: Int?, val band: Int?)

/**
 * A SIM's NR serving-cell frame structure from SA RRC: the SSB subcarrier offset from the PCell's MIB, and the TDD
 * patterns of the PCell and of each SCell by index. [pci] is the PCell these belong to, where a message named it (a
 * handover's target; Shannon's MIB and SIB1 name none).
 */
data class NrFrame(
    val pci: Int? = null,
    val ssbOffset: Int? = null,
    val pcell: NrDuplexing? = null,
    val scells: Map<Int, NrDuplexing> = emptyMap(),
    /**
     * cellGroupId and the SpCell's servCellIndex from CellGroupConfig (vodafone.de's n78 PSCell in NSA: group 1,
     * index 16). SA names no index (the PCell's is 0).
     */
    val group: Int? = null,
    val servCellIndex: Int? = null,
    /**
     * The SpCell's SSB channel from its sync (frequencyInfoDL absoluteFrequencySSB, present only for a new frequency,
     * so kept through a sync on the same one). In the SCG it identifies NR-DC's PSCell among carriers sharing its PCI.
     */
    val ssbArfcn: Long? = null,
    /**
     * NSA: whether the anchor's last SIB2 allows NR for its first PLMN (upperLayerIndication-r15; a SIB2 without it
     * means no). Kept through mobility while connected, since no SIB2 is read then.
     */
    val upperLayer: Boolean? = null,
    /**
     * EN-DC: the NR leg's SCG as the reconfigurations carry it, in the same shape: its PSCell ([pci], [pcell]) and
     * SCells. No MIB offset here (a MIB Shannon logs after the leg is added still applies to the MCG). Null while no
     * leg is configured.
     */
    val secondary: NrFrame? = null,
    /**
     * This frame is NR-DC's secondary group: it came in an NR reconfiguration's nr-SCG (mrdc-SecondaryCellGroupConfig),
     * not as EN-DC's leg. An EN-DC leg can outlive a handover from LTE to NR (MobilityFromEUTRACommand is not read).
     */
    val nrdc: Boolean = false,
    /**
     * Every NR frequency RRC named, by SSB channel, with SSB spacing and band where given: measurement objects (NR
     * MeasObjectNR, LTE MeasObjectNR-r15), SIB4 and LTE SIB24 carriers, configured cells (ServingCellConfigCommon),
     * including the SCG. A cell lock needs the SSB spacing, which in FR2 may be 120 or 240 kHz (Verizon's n261: 240); a
     * neighbour on a channel shared by two bands gets the band the network gave the frequency. Kept as long as the SIM
     * is read, since frequencies belong to the network, not a connection. Top-level frame only.
     */
    val ssbCarriers: Map<Long, SsbCarrier> = emptyMap(),
    /**
     * LTE downlink width of each cell, MHz, as RRC gave it when adding the cell as an SCell
     * (radioResourceConfigCommonSCell dl-Bandwidth-r10), by channel and PCI, for carriers the modem gives no width for
     * ([withLteBands]). Widths are per cell, so kept like the frequencies (the newest 64 cells). Top-level frame only.
     */
    val lteWidths: Map<LteCellId, Double> = emptyMap(),
    /**
     * Whether RRC gave each cell an uplink when it last added it as an SCell (radioResourceConfigCommonSCell
     * ul-Configuration-r10), by channel and PCI. Per addition, not per cell: Telekom.de added B3 1444 with one, then
     * re-added it without when NR came beside it. Kept like [lteWidths] ([withLteBands]).
     */
    val lteUplinks: Map<LteCellId, Boolean> = emptyMap(),
    /**
     * Each cell's transmit antenna ports (CRS ports: 1, 2 or 4) as RRC gave them when adding it as an SCell
     * (radioResourceConfigCommonSCell antennaInfoCommon-r10), by channel and PCI. A Dimensity decodes only its PCell's
     * PBCH, so an SCell's count comes from here. Kept like [lteWidths] ([withLteBands]).
     */
    val lteTxPorts: Map<LteCellId, Int> = emptyMap(),
    /**
     * The cell group's limit on the phone's total transmit power, dBm: the smaller of physicalCellGroupConfig's p-NR-FR1
     * and p-UE-FR1 (vodafone.de: 23 in SA and on the NSA leg). Both are Need R: a physicalCellGroupConfig without them
     * lifts the limit.
     */
    val groupPMax: Int? = null,
)

/** An LTE cell by its downlink channel and PCI. */
data class LteCellId(val earfcn: Long, val pci: Int)

/**
 * Builds [NrFrame] from NR signalling as it passes.
 *
 * - MIB: ssb-SubcarrierOffset (the MIB's four bits as is).
 * - SIB1: band and TDD patterns of the serving cell (servingCellConfigCommon).
 * - RRC Setup, RRC Reconfiguration: the MCG's CellGroupConfig. A sync (handover) names the new PCell with its
 *   spCellConfigCommon, which lacks patterns on FDD (and the band on the same frequency). The MIB offset belongs to
 *   the old cell unless the sync keeps the PCI (Shannon logs the new cell's MIB within a second; 216 handovers on a
 *   vodafone.de drive). SCells are added with sCellConfigCommon, changed without it (keeping theirs) and released by
 *   index; fullConfig resets them. Each SCell's uplink ([NrDuplexing.uplink]) comes from its sCellConfigDedicated.
 * - RRC Setup, RRC Release, RRC Reestablishment: end the connection's SCells and NR-DC's SCG.
 * - NR-DC on SA: the SCG from the nr-SCG an NR reconfiguration carries, read like EN-DC's (PSCell, SCells); released by
 *   the reconfiguration's mrdc-SecondaryCellGroupConfig (or release and add).
 * - NSA: the SCG from the NR reconfiguration inside LTE's (or logged on its own by some modems), read like the MCG
 *   (PSCell from its sync, SCells by index). LTE's nr-Config release (or release and add) ends it, as does LTE's
 *   connection ending or restarting; an NR RRC Setup means the SIM is on SA. LTE SIB2: whether NR may be added
 *   (upperLayerIndication-r15).
 * - LTE reconfigurations: the downlink width and transmit ports of each cell added as an SCell and whether it got an
 *   uplink ([NrFrame.lteWidths], [NrFrame.lteTxPorts], [NrFrame.lteUplinks]).
 * - Power limits: each cell's p-Max with its band (SIB1, a sync, sCellConfigCommon; a sync without frequencyInfoUL
 *   keeps the old one, as for the band), each group's p-NR-FR1 from its CellGroupConfig, ended by RRC Setup and Release.
 */
class NrFrameTracker(private val decode: (L3Message) -> AsnNode?) {
    private val sims = HashMap<Int, NrFrame>()

    /** True if [message] changed anything. */
    @Synchronized
    fun on(message: L3Message): Boolean {
        if (message.uplink == true) return false
        val lte = message.layer == L3Layer.LTE_RRC
        val slot = message.sim - 1
        val learned = learn(message, slot) or learnLteScells(message, slot)
        if (if (lte) message.name !in LTE_NAMES else message.layer != L3Layer.NR_RRC || message.name !in NAMES) return learned
        val before = sims[slot] ?: NrFrame()
        val after = when (message.name) {
            // Also NR-DC's SCG (38.331 5.3.7.2: reestablishment releases it; RRC Release ends the connection).
            "RRC Release" -> before.copy(scells = emptyMap(), secondary = null, groupPMax = null)
            "RRC Reestablishment" -> before.copy(scells = emptyMap(), secondary = null)
            // LTE connection ends or restarts: the NR leg goes too (reestablishment releases it, 36.331 5.3.7.2).
            "RRC Connection Release", "RRC Connection Setup", "RRC Connection Reestablishment" -> before.copy(secondary = null)
            else -> {
                val tree = decode(message) ?: return false
                when (message.name) {
                    "MIB" -> tree.find("ssb-SubcarrierOffset")?.value?.toIntOrNull()?.let { before.copy(pci = message.pci, ssbOffset = it) } ?: before
                    "SIB1" -> tree.find("servingCellConfigCommon")?.let { before.copy(pci = message.pci ?: before.pci, pcell = duplexing(it, sib = true)) } ?: before
                    "RRC Connection Reconfiguration" -> leg(before, tree)
                    // LTE SIB2: the first PLMN's entry (36.331: one per SIB1 PLMN, same order).
                    "System Information" -> tree.all("sib2").firstOrNull()?.let { sib2 ->
                        before.copy(upperLayer = sib2.child("plmn-InfoList-r15")?.children?.firstOrNull()?.child("upperLayerIndication-r15")?.value == "true")
                    } ?: before
                    else -> leg(configured(if (message.name == "RRC Setup") before.copy(scells = emptyMap(), secondary = null, groupPMax = null) else before, tree), tree)
                }
            }
        }
        if (after == before) return learned
        sims[slot] = after
        return true
    }

    /** Adds the NR frequencies [message] names to its SIM's [NrFrame.ssbCarriers]; true if anything was new. */
    private fun learn(message: L3Message, slot: Int): Boolean {
        val names = if (message.layer == L3Layer.LTE_RRC) LTE_TELLING else if (message.layer == L3Layer.NR_RRC) NR_TELLING else return false
        if (message.name !in names) return false
        val told = ssbCarriers(decode(message) ?: return false)
        if (told.isEmpty()) return false
        val before = sims[slot] ?: NrFrame()
        val merged = LinkedHashMap(before.ssbCarriers)
        for ((channel, carrier) in told) {
            val was = merged.remove(channel)
            merged[channel] = SsbCarrier(carrier.spacingKhz ?: was?.spacingKhz, carrier.band ?: was?.band)
        }
        while (merged.size > MAX_FREQUENCIES) merged.remove(merged.keys.first())
        if (merged == before.ssbCarriers) return false
        sims[slot] = before.copy(ssbCarriers = merged)
        return true
    }

    /**
     * Adds widths, transmit ports and uplinks of LTE cells an RRC Connection Reconfiguration adds as SCells
     * ([NrFrame.lteWidths], [NrFrame.lteTxPorts], [NrFrame.lteUplinks]): each sCellToAddModList-r10 (and -Ext-r13)
     * entry with its cell (cellIdentification: PCI and channel; channels above 65535 in dl-CarrierFreq-v1090) and common
     * part. A cell changed without them keeps them. True if any is new.
     */
    private fun learnLteScells(message: L3Message, slot: Int): Boolean {
        if (message.layer != L3Layer.LTE_RRC || message.name != "RRC Connection Reconfiguration") return false
        val tree = decode(message) ?: return false
        val widths = LinkedHashMap<LteCellId, Double>()
        val uplinks = LinkedHashMap<LteCellId, Boolean>()
        val ports = LinkedHashMap<LteCellId, Int>()
        for (item in tree.all("sCellToAddModList-r10").flatMap { it.children } + tree.all("sCellToAddModListExt-r13").flatMap { it.children }) {
            val identity = item.child("cellIdentification-r10") ?: item.child("cellIdentification-r13") ?: continue
            val earfcn = (item.child("dl-CarrierFreq-v1090") ?: identity.child("dl-CarrierFreq-r10") ?: identity.child("dl-CarrierFreq-r13"))
                ?.value?.toLongOrNull() ?: continue
            val pci = (identity.child("physCellId-r10") ?: identity.child("physCellId-r13"))?.value?.toIntOrNull() ?: continue
            val common = item.child("radioResourceConfigCommonSCell-r10") ?: item.child("radioResourceConfigCommonSCell-r13") ?: continue
            val cell = LteCellId(earfcn, pci)
            uplinks[cell] = common.child("ul-Configuration-r10") != null
            val down = common.child("nonUL-Configuration-r10")
            LTE_WIDTHS[down?.child("dl-Bandwidth-r10")?.value]?.let { widths[cell] = it }
            LTE_TX_PORTS[down?.child("antennaInfoCommon-r10")?.child("antennaPortsCount")?.value]?.let { ports[cell] = it }
        }
        if (uplinks.isEmpty()) return false
        val before = sims[slot] ?: NrFrame()
        val after = before.copy(
            lteWidths = newest(before.lteWidths, widths), lteUplinks = newest(before.lteUplinks, uplinks), lteTxPorts = newest(before.lteTxPorts, ports),
        )
        if (after == before) return false
        sims[slot] = after
        return true
    }

    /** [kept] with [told] put last (the newest), at most MAX_LTE_CELLS. */
    private fun <T> newest(kept: Map<LteCellId, T>, told: Map<LteCellId, T>): Map<LteCellId, T> {
        if (told.isEmpty()) return kept
        val merged = LinkedHashMap(kept)
        for ((cell, value) in told) {
            merged.remove(cell)
            merged[cell] = value
        }
        while (merged.size > MAX_LTE_CELLS) merged.remove(merged.keys.first())
        return merged
    }

    /**
     * Frequencies a decoded message names with SSB spacing or band, anywhere in it, including an SCG inside an NR or
     * LTE reconfiguration: NR MeasObjectNR (ssbFrequency, ssbSubcarrierSpacing, freqBandIndicatorNR), SIB4
     * InterFreqCarrierFreqInfo (dl-CarrierFreq, first band), ServingCellConfigCommon (frequencyInfoDL
     * absoluteFrequencySSB and first band, ssbSubcarrierSpacing), LTE MeasObjectNR-r15 and SIB24 CarrierFreqNR-r15
     * (carrierFreq-r15, subcarrierSpacingSSB-r15, bandNR-r15 / multiBandInfoList-r15).
     */
    private fun ssbCarriers(tree: AsnNode): Map<Long, SsbCarrier> {
        val found = LinkedHashMap<Long, SsbCarrier>()
        fun note(channel: Long?, spacing: Int?, band: Int?) {
            if (channel == null || (spacing == null && band == null)) return
            val was = found[channel]
            found[channel] = SsbCarrier(spacing ?: was?.spacingKhz, band ?: was?.band)
        }
        fun firstBand(list: AsnNode?): Int? = list?.children?.firstOrNull()?.let { it.value ?: it.child("freqBandIndicatorNR")?.value }?.toIntOrNull()
        fun walk(node: AsnNode) {
            node.child("ssbFrequency")?.value?.toLongOrNull()?.let { channel ->
                note(channel, khz(node.child("ssbSubcarrierSpacing")), node.find("freqBandIndicatorNR")?.value?.toIntOrNull())
            }
            node.child("dl-CarrierFreq")?.value?.toLongOrNull()?.let { channel ->
                note(channel, khz(node.child("ssbSubcarrierSpacing")), firstBand(node.child("frequencyBandList")))
            }
            node.child("downlinkConfigCommon")?.child("frequencyInfoDL")?.let { info ->
                note(info.child("absoluteFrequencySSB")?.value?.toLongOrNull(), khz(node.child("ssbSubcarrierSpacing")), firstBand(info.child("frequencyBandList")))
            }
            node.child("carrierFreq-r15")?.value?.toLongOrNull()?.let { channel ->
                val spacing = khz(node.child("subcarrierSpacingSSB-r15"))
                val band = node.find("bandNR-r15")?.let { it.value ?: it.child("setup")?.value }?.toIntOrNull()
                    ?: node.child("multiBandInfoList-r15")?.children?.firstOrNull()?.value?.toIntOrNull()
                if (spacing != null) note(channel, spacing, band)
            }
            node.children.forEach(::walk)
        }
        walk(tree)
        return found
    }

    /** "kHz240" → 240. */
    private fun khz(node: AsnNode?): Int? = node?.value?.removePrefix("kHz")?.toIntOrNull()

    @Synchronized
    fun snapshot(): Map<Int, NrFrame> = HashMap(sims)

    private fun configured(before: NrFrame, tree: AsnNode): NrFrame {
        val group = tree.find("masterCellGroup") ?: return before
        return grouped(if (tree.find("fullConfig") != null) before.copy(scells = emptyMap()) else before, group)
    }

    /**
     * The NSA leg: released (or released for re-adding) by LTE's nr-Config, then updated from each SCG in an NR
     * reconfiguration in the message: the one inside LTE's, or the message itself.
     */
    private fun leg(before: NrFrame, tree: AsnNode): NrFrame {
        var secondary = before.secondary
        for (config in tree.all("nr-Config-r15")) {
            if (config.child("release") != null || config.child("setup")?.child("endc-ReleaseAndAdd-r15")?.value == "true") secondary = null
        }
        // NR-DC: the NR reconfiguration's own SCG release (or release and add).
        for (config in tree.all("mrdc-SecondaryCellGroupConfig")) {
            if (config.child("release") != null || config.child("setup")?.child("mrdc-ReleaseAndAdd")?.value == "true") secondary = null
        }
        val nrdcIes = tree.all("nr-SCG").flatMap { it.all("rrcReconfiguration") }
        for (ies in tree.all("rrcReconfiguration")) {
            val group = ies.child("secondaryCellGroup") ?: continue
            val nrdc = nrdcIes.any { it === ies }
            // A group of the other kind is not built upon.
            val frame = secondary?.takeIf { it.nrdc == nrdc } ?: NrFrame(nrdc = nrdc)
            secondary = grouped(if (ies.all("fullConfig").isNotEmpty()) frame.copy(scells = emptyMap()) else frame, group)
        }
        return if (secondary == before.secondary) before else before.copy(secondary = secondary)
    }

    /** Applies a CellGroupConfig: a sync names a new SpCell; SCells are released and added by index. */
    private fun grouped(before: NrFrame, group: AsnNode): NrFrame {
        var frame = before
        group.child("cellGroupId")?.value?.toIntOrNull()?.let { frame = frame.copy(group = it) }
        group.child("spCellConfig")?.child("servCellIndex")?.value?.toIntOrNull()?.let { frame = frame.copy(servCellIndex = it) }
        group.child("physicalCellGroupConfig")?.let { physical ->
            frame = frame.copy(groupPMax = listOfNotNull(physical.child("p-NR-FR1"), physical.child("p-UE-FR1")).mapNotNull { it.value?.toIntOrNull() }.minOrNull())
        }
        group.child("spCellConfig")?.child("reconfigurationWithSync")?.child("spCellConfigCommon")?.let { common ->
            val pci = common.child("physCellId")?.value?.toIntOrNull()
            val same = pci != null && pci == frame.pci
            // An intra-frequency handover has no band or width (frequencyInfoDL comes only for a new one), nor p-Max
            // (frequencyInfoUL likewise): keep them.
            val pcell = duplexing(common, sib = false).let { told ->
                if (told.band != null) told else told.copy(band = frame.pcell?.band, widthMhz = told.widthMhz ?: frame.pcell?.widthMhz)
            }.let { told -> if (common.child("uplinkConfigCommon")?.child("frequencyInfoUL") != null) told else told.copy(pMax = frame.pcell?.pMax) }
            val ssb = common.child("downlinkConfigCommon")?.child("frequencyInfoDL")?.child("absoluteFrequencySSB")?.value?.toLongOrNull()
            frame = frame.copy(pci = pci, ssbOffset = frame.ssbOffset.takeIf { same }, pcell = pcell, ssbArfcn = ssb ?: frame.ssbArfcn)
        }
        val scells = frame.scells.toMutableMap()
        group.child("sCellToReleaseList")?.children?.forEach { item -> item.value?.toIntOrNull()?.let(scells::remove) }
        group.child("sCellToAddModList")?.children?.forEach { entry ->
            val index = entry.child("sCellIndex")?.value?.toIntOrNull() ?: return@forEach
            val dedicated = entry.child("sCellConfigDedicated")
            val uplink = dedicated != null && (dedicated.child("uplinkConfig") != null || dedicated.child("supplementaryUplink") != null)
            val common = entry.child("sCellConfigCommon")
            if (common != null) {
                scells[index] = duplexing(common, sib = false).copy(
                    pci = common.child("physCellId")?.value?.toIntOrNull(),
                    ssbArfcn = common.child("downlinkConfigCommon")?.child("frequencyInfoDL")?.child("absoluteFrequencySSB")?.value?.toLongOrNull(),
                    uplink = uplink,
                )
            } else if (uplink) {
                scells[index]?.let { scells[index] = it.copy(uplink = true) }
            }
        }
        return frame.copy(scells = scells)
    }

    /**
     * Band, patterns, width and p-Max from a ServingCellConfigCommon (SIB1's band list holds NR-MultiBandInfo, RRC's the
     * band).
     */
    private fun duplexing(common: AsnNode, sib: Boolean): NrDuplexing {
        val first = common.child("downlinkConfigCommon")?.child("frequencyInfoDL")?.child("frequencyBandList")?.children?.firstOrNull()
        val band = (if (sib) first?.child("freqBandIndicatorNR")?.value else first?.value ?: first?.child("freqBandIndicatorNR")?.value)?.toIntOrNull()
        val pMax = common.child("uplinkConfigCommon")?.child("frequencyInfoUL")?.child("p-Max")?.value?.toIntOrNull()
        return NrDuplexing(band, patterns(common.child("tdd-UL-DL-ConfigurationCommon")), widthMhz(common, band), pMax = pMax)
    }

    /**
     * Carrier downlink width, MHz, from its RBs at the initial downlink BWP's spacing (TS 38.101-1 / -2 table
     * 5.3.2-1); null without frequencyInfoDL or if the RB count matches no width.
     */
    private fun widthMhz(common: AsnNode, band: Int?): Int? {
        val down = common.child("downlinkConfigCommon") ?: return null
        val carriers = down.child("frequencyInfoDL")?.child("scs-SpecificCarrierList")?.children.orEmpty()
        val spacing = khz(down.child("initialDownlinkBWP")?.child("genericParameters")?.child("subcarrierSpacing"))
        val carrier = carriers.firstOrNull { khz(it.child("subcarrierSpacing")) == spacing } ?: carriers.firstOrNull() ?: return null
        val blocks = carrier.child("carrierBandwidth")?.value?.toIntOrNull() ?: return null
        val scs = khz(carrier.child("subcarrierSpacing")) ?: return null
        val range = if (band != null && band >= 257) 2 else 1
        return NR_WIDTHS.firstOrNull { com.efira.app.modem.qc.nrMaxResourceBlocks(range, scs, it) == blocks }
    }

    private fun patterns(tdd: AsnNode?): List<TddPattern> =
        listOfNotNull(tdd?.child("pattern1"), tdd?.child("pattern2")).mapNotNull { pattern ->
            // Rel-15's 3 ms and 4 ms periods come in an extension next to the original field.
            val period = (pattern.child("dl-UL-TransmissionPeriodicity-v1530") ?: pattern.child("dl-UL-TransmissionPeriodicity"))
                ?.value?.removePrefix("ms")?.replace('p', '.')?.toDoubleOrNull() ?: return@mapNotNull null
            fun count(name: String) = pattern.child(name)?.value?.toIntOrNull()
            TddPattern(
                period, count("nrofDownlinkSlots") ?: return@mapNotNull null, count("nrofDownlinkSymbols") ?: 0,
                count("nrofUplinkSlots") ?: return@mapNotNull null, count("nrofUplinkSymbols") ?: 0,
            )
        }

    private fun AsnNode.child(name: String): AsnNode? = children.firstOrNull { it.name == name }

    /** Every node named [name] in the tree, depth first. */
    private fun AsnNode.all(name: String): List<AsnNode> = buildList {
        fun walk(node: AsnNode) {
            if (node.name == name) add(node)
            node.children.forEach(::walk)
        }
        walk(this@all)
    }

    private companion object {
        /** Allowed NR carrier widths, MHz (TS 38.101-1, -2). */
        private val NR_WIDTHS = listOf(5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 60, 70, 80, 90, 100, 200, 400)

        val NAMES = setOf("MIB", "SIB1", "RRC Setup", "RRC Reconfiguration", "RRC Release", "RRC Reestablishment")
        /** Messages that may name frequencies with SSB spacing or band ([learn]). */
        val NR_TELLING = setOf("RRC Setup", "RRC Reconfiguration", "RRC Resume", "SIB4", "System Information")
        val LTE_TELLING = setOf("RRC Connection Reconfiguration", "RRC Connection Resume", "System Information")
        /** Max frequencies kept per SIM; the oldest is dropped first. */
        const val MAX_FREQUENCIES = 64
        /** Max LTE cell widths kept per SIM; the oldest is dropped first. */
        const val MAX_LTE_CELLS = 64
        /** LTE downlink widths, MHz, by dl-Bandwidth value (RB count). */
        val LTE_WIDTHS = mapOf("n6" to 1.4, "n15" to 3.0, "n25" to 5.0, "n50" to 10.0, "n75" to 15.0, "n100" to 20.0)
        /** LTE transmit antenna ports by antennaPortsCount value (36.331 AntennaInfoCommon). */
        val LTE_TX_PORTS = mapOf("an1" to 1, "an2" to 2, "an4" to 4)
        val LTE_NAMES = setOf(
            "RRC Connection Reconfiguration", "RRC Connection Release", "RRC Connection Setup", "RRC Connection Reestablishment", "System Information",
        )
    }
}
