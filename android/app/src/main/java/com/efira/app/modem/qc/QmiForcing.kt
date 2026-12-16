package com.efira.app.modem.qc

import com.efira.app.modem.BandFamily
import com.efira.app.modem.CellLock
import com.efira.app.modem.Forcing
import com.efira.app.modem.ForcingCommand
import com.efira.app.modem.NrMode
import com.efira.app.modem.PlmnLock
import com.efira.app.modem.Rat
import com.efira.app.modem.UsageSetting

/*
 * Forcing on a Qualcomm modem: the QMI requests that restrict it and the readers of its replies. Everything goes to the
 * network access service (NAS) except the hardware band list, which the device management service (DMS) holds. The
 * helper (modemd/efira-qmid.c) only relays the messages.
 */

object QmiService {
    const val DMS = 0x02
    const val NAS = 0x03
    const val UIM = 0x0B
    const val SAR = 0x11
    const val IMSA = 0x21
    const val PDC = 0x24
}

/** QMI error: the request changes nothing (already in effect). */
internal const val QMI_NO_EFFECT = 26

/** QMI error: refused in the current state (older modems; a cell lock with the radio on, see [QmiControl]). */
internal const val QMI_INCOMPATIBLE_STATE = 90

/** QMI error: a value the modem never takes, e.g. the X52 (Snapdragon 750G) given a single NR list. */
internal const val QMI_MISSING_ARGUMENT = 17

/** The modem's operating mode (DMS): online, or low power (all SIM radios off, as in airplane mode). Modem-wide. */
internal object QmiModemMode {
    const val ONLINE = 0
    const val LOW_POWER = 1

    val READ = QmiRequest(0x002D)

    fun set(mode: Int): QmiRequest = qmiRequest(0x002E) { value(0x01) { u8(mode) } }

    fun of(reply: QmiReply): Int? = if (reply.ok) reply.read(0x01) { u8() } else null
}

/** Band bitmask as the modem stores LTE and NR bands: band 1 is the lowest bit of the first byte. */
internal fun bandBits(bands: Iterable<Int>, bytes: Int): ByteArray {
    val bits = ByteArray(bytes)
    for (band in bands) {
        require(band in 1..bytes * 8) { "band $band does not fit $bytes bytes" }
        bits[(band - 1) / 8] = (bits[(band - 1) / 8].toInt() or (1 shl ((band - 1) % 8))).toByte()
    }
    return bits
}

internal fun bandsOf(bits: ByteArray): Set<Int> =
    (1..bits.size * 8).filterTo(LinkedHashSet()) { band -> (bits[(band - 1) / 8].toInt() shr ((band - 1) % 8)) and 1 == 1 }

/**
 * GSM and WCDMA bands share one 64-bit word with obsolete technologies, one bit per band in no particular order; these
 * are the service's bit positions. GSM 900 has two bits (extended and primary), always set together.
 */
internal object LegacyBands {
    private val GSM = mapOf(850 to (1L shl 19), 900 to ((1L shl 8) or (1L shl 9)), 1800 to (1L shl 7), 1900 to (1L shl 21))
    private val WCDMA = mapOf(
        1 to (1L shl 22), 2 to (1L shl 23), 3 to (1L shl 24), 4 to (1L shl 25), 5 to (1L shl 26), 6 to (1L shl 27),
        7 to (1L shl 48), 8 to (1L shl 49), 9 to (1L shl 50), 19 to (1L shl 60), 11 to (1L shl 61),
    )

    private fun table(family: BandFamily) = if (family == BandFamily.GSM) GSM else WCDMA

    fun bands(family: BandFamily, word: Long): Set<Int> = table(family).filterValues { word and it != 0L }.keys.sorted().toCollection(LinkedHashSet())

    /** [word] with the family's bands replaced by [bands]; null if a band has no bit. */
    fun with(family: BandFamily, word: Long, bands: Set<Int>): Long? {
        val places = table(family)
        if (!places.keys.containsAll(bands)) return null
        val all = places.values.fold(0L) { bits, bit -> bits or bit }
        return (word and all.inv()) or bands.fold(0L) { bits, band -> bits or places.getValue(band) }
    }
}

/** Bands the modem hardware supports (DMS 0x0045); [legacy] is the GSM/WCDMA word. */
class QmiHardware(val legacy: Long, val lte: Set<Int>, val nr: Set<Int>) {
    val gsm: Set<Int> get() = LegacyBands.bands(BandFamily.GSM, legacy)
    val wcdma: Set<Int> get() = LegacyBands.bands(BandFamily.WCDMA, legacy)

    fun bands(family: BandFamily): Set<Int> = when (family) {
        BandFamily.LTE -> lte
        BandFamily.NR, BandFamily.NR_NSA, BandFamily.NR_SA -> nr
        BandFamily.WCDMA -> wcdma
        BandFamily.GSM -> gsm
    }

    companion object {
        val REQUEST = QmiRequest(0x0045)

        /** LTE comes as a word for bands 1–64 plus a list that goes past 64; both count. NR is a list. */
        fun of(reply: QmiReply): QmiHardware? {
            if (!reply.ok) return null
            fun numbers(type: Int): Set<Int> = reply.read(type) { list(u16()) { u16() } }.orEmpty().filter { it > 0 }.sorted().toCollection(LinkedHashSet())
            val low = reply.read(0x10) { bandsOf(bytes(8)) }.orEmpty()
            return QmiHardware(reply.read(0x01) { u64() } ?: 0L, (low + numbers(0x12)).sorted().toCollection(LinkedHashSet()), numbers(0x13))
        }
    }
}

/** A SIM's system selection preference (NAS 0x0034): allowed technologies, bands and network. */
class QmiSelection(
    /** Technologies as the service's bits ([TECHNOLOGIES]); null if the reply omits them. */
    val technologyBits: Int?,
    val legacy: Long?,
    val lte: Set<Int>?,
    val nrSa: Set<Int>?,
    val nrNsa: Set<Int>?,
    val nrMode: NrMode?,
    /** The network held by manual selection; not manual under automatic selection. */
    val network: PlmnLock,
    /** Usage setting (voice or data centric); null if not reported or neither. */
    val usage: UsageSetting? = null,
) {
    val technologies: Set<Rat> get() = TECHNOLOGIES.filterValues { (technologyBits ?: 0) and it != 0 }.keys

    companion object {
        val REQUEST = QmiRequest(0x0034)

        val TECHNOLOGIES = linkedMapOf(Rat.GSM to 0x04, Rat.WCDMA to 0x08, Rat.LTE to 0x10, Rat.NR to 0x40)
        private const val MANUAL = 1

        /**
         * LTE bands are in a 256-bit value, or in the older 64-bit one on modems without it. The NR mode is a 4-byte
         * value whose first byte holds it. Network selection comes as a mode byte plus, separately, the manual PLMN
         * with a 3-digit-MNC flag. A modem that reports manual without a network has lost it (radio restart) and holds
         * none.
         */
        fun of(reply: QmiReply): QmiSelection? {
            if (!reply.ok) return null
            val kind = reply.read(0x16) { u8() }
            val held = reply.read(0x1B) {
                val mcc = u16()
                val mnc = u16()
                PlmnLock(true, mcc, mnc, if (flag() || mnc > 99) 3 else 2)
            }
            return QmiSelection(
                technologyBits = reply.read(0x11) { u16() },
                legacy = reply.read(0x12) { u64() },
                lte = reply.read(0x23) { bandsOf(bytes(32)) } ?: reply.read(0x15) { bandsOf(bytes(8)) },
                nrSa = reply.read(0x2C) { bandsOf(bytes(64)) },
                nrNsa = reply.read(0x2D) { bandsOf(bytes(64)) },
                nrMode = reply.read(0x2B) { u8().also { skip(3); end() } }?.let(MODES::get),
                network = held?.takeIf { kind == null || kind == MANUAL } ?: PlmnLock(false, 0, 0),
                usage = reply.read(0x1F) { u32().toInt() }?.let { told -> USAGES.entries.firstOrNull { it.value == told }?.key },
            )
        }

        internal val MODES = mapOf(0 to NrMode.BOTH, 1 to NrMode.NSA, 2 to NrMode.SA)
        internal val USAGES = mapOf(UsageSetting.VOICE to 1, UsageSetting.DATA to 2)
    }
}

/** NR cell lock as the modem reports it (NAS 0x010F). */
class QmiNrLock(
    /** The locked cell or channels, of the kinds the app sets; empty for no lock or another kind. */
    val cells: List<CellLock>,
    /** A lock of a kind the app doesn't set, in a word; null otherwise. */
    val other: String?,
    val none: Boolean,
) {
    companion object {
        val REQUEST = QmiRequest(0x010F)

        private const val CELL = 0
        private const val CHANNELS = 1
        private const val NONE = 2
        private const val SEVERAL = 3
        private const val STATIONS = 4

        /**
         * Lock kind, then its contents in a separate TLV: a cell as PCI, SCS, channel and bands; channels as a counted
         * list of channel and SCS.
         */
        fun of(reply: QmiReply): QmiNrLock? {
            if (!reply.ok) return null
            return when (reply.read(0x10) { u32().toInt() }) {
                CELL -> QmiNrLock(listOfNotNull(reply.read(0x11) { u16().let { pci -> skip(4); CellLock(u32().toInt(), pci) } }), null, false)
                CHANNELS -> QmiNrLock(reply.read(0x12) { list(u8()) { CellLock(u32().toInt(), -1).also { skip(4) } } }.orEmpty(), null, false)
                NONE -> QmiNrLock(emptyList(), null, true)
                SEVERAL -> QmiNrLock(emptyList(), "several cells", false)
                STATIONS -> QmiNrLock(emptyList(), "gNodeBs", false)
                // Unknown or missing kind: no lock to show, but not known to be absent either.
                else -> QmiNrLock(emptyList(), null, false)
            }
        }
    }
}

/**
 * Whether the modem accepts separate NSA and SA band lists, from its replies when each list was written back unchanged
 * (true accepted, false refused, null no reply).
 */
class QmiNrLists(val sa: Boolean?, val nsa: Boolean?) {
    /** Known only when both replied; separate only when both were accepted. */
    val separate: Boolean? get() = if (sa == null || nsa == null) null else sa && nsa
}

/** Everything the modem holds a SIM to, read in one pass. */
class QmiHeld(
    val selection: QmiSelection?,
    val hardware: QmiHardware?,
    /** Locked LTE cells; null if the modem doesn't answer that request. */
    val lteCells: List<CellLock>?,
    val nrLock: QmiNrLock?,
    val nrLists: QmiNrLists?,
    /** Why [selection] is missing, if it is. */
    val failure: String? = null,
) {
    /** The modem has NR and hasn't been probed yet for separate band lists (the first read probes). */
    val unprobed: Boolean get() = nrLists == null && !hardware?.nr.isNullOrEmpty()

    /**
     * The [Forcing] state; null when the selection couldn't be read. [setMode] is the NR mode the app set on this SIM
     * and the modem still holds. NSA counts as forced only then, since a phone may keep a SIM on NSA by itself (dual
     * SIM with SA on the other one, an operator without SA). SA alone is never a default and always counts.
     */
    fun forcing(setMode: NrMode? = null): Forcing? {
        val selection = selection ?: return null
        val mode = selection.nrMode ?: NrMode.BOTH
        val word = selection.legacy ?: 0L
        // GSM/WCDMA: only bands the hardware has; the word names every band the firmware knows.
        val shown = if (hardware != null) word and hardware.legacy else word
        val lists = mapOf(
            BandFamily.LTE to selection.lte.orEmpty(),
            BandFamily.NR_NSA to selection.nrNsa.orEmpty(),
            BandFamily.NR_SA to selection.nrSa.orEmpty(),
            BandFamily.WCDMA to LegacyBands.bands(BandFamily.WCDMA, shown),
            BandFamily.GSM to LegacyBands.bands(BandFamily.GSM, shown),
        )
        return Forcing(
            technologies = selection.technologies,
            // The single NR list is where the two reported lists agree (one write sets both).
            bands = lists + (BandFamily.NR to (selection.nrSa.orEmpty() intersect selection.nrNsa.orEmpty())),
            nrMode = mode,
            nrModeForced = mode == NrMode.SA || mode != NrMode.BOTH && mode == setMode,
            hardware = BandFamily.entries.associateWith { hardware?.bands(it).orEmpty() },
            lteCells = lteCells,
            nrCell = nrLock?.other,
            // A modem with NR that answers the lock query supports a lock.
            nrCells = nrLock?.cells?.takeIf { !hardware?.nr.isNullOrEmpty() },
            nrLockSa = false,
            nrSeparate = nrLists?.separate,
            plmn = selection.network,
            usage = selection.usage,
        )
    }
}

object QmiForcing {
    /** Most cells of one channel in an LTE lock. */
    const val MAX_CELLS = 6

    /** Binds a client to SIM 1 or 2; every client starts bound to SIM 1. */
    fun bind(sim: Int): QmiRequest = qmiRequest(0x0045) { value(0x01) { u8(sim - 1) } }

    val LTE_CELLS = QmiRequest(0x00D7)

    /** Cells of an LTE lock: a counted list of PCI and channel. The channel is 16 bits here whatever was set. */
    fun lteCells(reply: QmiReply): List<CellLock>? {
        if (!reply.ok) return null
        return reply.read(0x10) { list(u8()) { u16().let { pci -> CellLock(u16(), pci) } } }.orEmpty()
    }

    /** A selection preference change, marked permanent (TLV 0x17). */
    private inline fun preference(write: QmiValues.() -> Unit): QmiRequest = qmiRequest(0x0033) {
        value(0x17) { u8(1) }
        write()
    }

    fun technologies(set: Set<Rat>, withMode: NrMode? = null): QmiRequest = preference {
        value(0x11) { u16(set.fold(0) { bits, rat -> bits or QmiSelection.TECHNOLOGIES.getValue(rat) }) }
        if (withMode != null) value(0x2E) { u32(QmiSelection.MODES.entries.first { it.value == withMode }.key.toLong()) }
    }

    /** LTE bands: in the old 64-bit value when all fit, else in the 256-bit one. Never both: modems refuse that. */
    fun lteBands(bands: Set<Int>): QmiRequest =
        if (bands.all { it <= 64 }) preference { raw(0x15, bandBits(bands, 8)) } else preference { raw(0x24, bandBits(bands, 32)) }

    /**
     * NR bands: one list for both NR modes, or the list of one. The modem reports the two lists under other TLVs
     * (0x2C, 0x2D) than it takes them under.
     */
    fun nrBands(family: BandFamily, bands: Set<Int>): QmiRequest = preference {
        raw(
            when (family) {
                BandFamily.NR_SA -> 0x2F
                BandFamily.NR_NSA -> 0x30
                else -> 0x2B
            },
            bandBits(bands, 64),
        )
    }

    /** Both NR SA (0x2F) and NR NSA (0x30) band lists in one preference request (for X52/X55 modems that reject 0x2B). */
    fun nrBothBands(bits64: ByteArray): QmiRequest = preference {
        raw(0x2F, bits64)
        raw(0x30, bits64)
    }

    fun legacyBands(word: Long): QmiRequest = preference { value(0x12) { u64(word) } }

    fun mode(mode: NrMode, withTechnologies: Set<Rat>? = null): QmiRequest = preference {
        if (!withTechnologies.isNullOrEmpty()) {
            value(0x11) { u16(withTechnologies.fold(0) { bits, rat -> bits or QmiSelection.TECHNOLOGIES.getValue(rat) }) }
        }
        value(0x2E) { u32(QmiSelection.MODES.entries.first { it.value == mode }.key.toLong()) }
    }

    /** Usage setting; reported under TLV 0x1F but set under 0x21. */
    fun usage(usage: UsageSetting): QmiRequest = preference { value(0x21) { u32(QmiSelection.USAGES.getValue(usage).toLong()) } }

    /**
     * The network to stay on, or null for automatic selection. A 3-digit MNC starting with 0 needs its own TLV to be
     * told from the 2-digit one; other codes read the same either way.
     */
    fun network(lock: ForcingCommand.LockPlmn?): QmiRequest = preference {
        value(0x16) {
            u8(if (lock == null) 0 else 1)
            u16(lock?.mcc ?: 0)
            u16(lock?.mnc ?: 0)
        }
        if (lock != null && lock.mncDigits == 3 && lock.mnc < 100) value(0x1A) { u8(1) }
    }

    /** Locks to these cells of one LTE channel; an empty list releases. */
    fun lteLock(earfcn: Int, pcis: List<Int>): QmiRequest = qmiRequest(0x00D8) {
        value(0x01) {
            u8(pcis.size)
            for (pci in pcis) {
                u16(pci)
                u32(earfcn.toLong())
            }
        }
        value(0x10) { u8(1) }
    }

    private val SPACINGS = listOf(15, 30, 60, 120, 240)

    private fun spacing(khz: Int): Long = SPACINGS.indexOf(khz).also { require(it >= 0) { "no subcarrier spacing of $khz kHz" } }.toLong()

    /** Locks to one NR cell: PCI, SSB subcarrier spacing and channel, and the band as a single set bit. */
    fun nrCellLock(arfcn: Long, pci: Int, scsKhz: Int, band: Int): QmiRequest = qmiRequest(0x010E) {
        value(0x01) { u32(0) }
        value(0x10) {
            u16(pci)
            u32(spacing(scsKhz))
            u32(arfcn)
            bytes(bandBits(listOf(band), 64))
        }
    }

    fun nrChannelLock(arfcn: Long, scsKhz: Int): QmiRequest = qmiRequest(0x010E) {
        value(0x01) { u32(1) }
        value(0x11) {
            u8(1)
            u32(arfcn)
            u32(spacing(scsKhz))
        }
    }

    /** Releases an NR lock. Most firmware refuses this when there is no lock, so send it only when there is one. */
    val NR_RELEASE: QmiRequest = qmiRequest(0x010E) { value(0x01) { u32(2) } }

    /** A request's short name for the app's log. */
    fun name(request: QmiRequest): String = when (request.message) {
        0x00D8 -> "LTE cell lock"
        0x010E -> "NR cell lock"
        0x0033 -> "Selection preference"
        else -> "NAS 0x%04X".format(request.message)
    }

    /** Whether [request] changes the NR cell lock (re-read separately afterwards, which may take a moment). */
    fun changesNrLock(request: QmiRequest): Boolean = request.message == 0x010E

    fun attach(on: Boolean): QmiRequest = qmiRequest(0x0023) { value(0x10) { u8(if (on) 1 else 2) } }

    /** Bars NR on a network for [ms]; the bar expires by itself unless lifted earlier. */
    fun barNr(mcc: Int, mnc: Int, threeDigits: Boolean, ms: Long): QmiRequest = qmiRequest(0x00DE) {
        value(0x10) { u32(ms) }
        value(0x01) {
            u16(mcc)
            u16(mnc)
            flag(threeDigits || mnc > 99)
        }
    }

    /** LTE detach (the SIM reattaches by itself), and lifting every NR bar. */
    val LTE_DETACH = QmiRequest(0x005D)
    val LIFT_BARS = QmiRequest(0x00E0)

    /**
     * Writes the NSA and SA lists back unchanged, each on its own: a no-op that shows whether the modem accepts such
     * writes. A list the modem doesn't report isn't written.
     */
    fun probe(selection: QmiSelection): Pair<QmiRequest?, QmiRequest?> =
        selection.nrSa?.let { nrBands(BandFamily.NR_SA, it) } to selection.nrNsa?.let { nrBands(BandFamily.NR_NSA, it) }

    /**
     * Resets every band list to the hardware's: the GSM/WCDMA word, LTE, and NR.
     * Modems that take separate SA/NSA lists (e.g. X52/X55) reject combined TLV 0x2B with QMI error 17,
     * so only send 0x2B when separate lists are not confirmed; otherwise send 0x2F and 0x30.
     */
    fun allBands(hardware: QmiHardware, lists: QmiNrLists?): List<QmiRequest> = buildList {
        require(hardware.lte.isNotEmpty()) { "the modem names no LTE bands of its own" }
        add(legacyBands(hardware.legacy))
        add(lteBands(hardware.lte))
        if (hardware.nr.isNotEmpty()) {
            when (lists?.separate) {
                true -> {
                    add(nrBands(BandFamily.NR_SA, hardware.nr))
                    add(nrBands(BandFamily.NR_NSA, hardware.nr))
                }
                false -> add(nrBands(BandFamily.NR, hardware.nr))
                null -> {
                    add(nrBands(BandFamily.NR, hardware.nr))
                    if (lists?.sa != false) add(nrBands(BandFamily.NR_SA, hardware.nr))
                    if (lists?.nsa != false) add(nrBands(BandFamily.NR_NSA, hardware.nr))
                }
            }
        }
    }

    /**
     * The requests for [command], in send order; empty when it asks for nothing. [held] is the modem's current state:
     * band lists are checked against its hardware, the GSM/WCDMA word changes in one family only, and a lock is
     * released only where there is one. An NR lock also needs the band and SSB spacing: from [carriers] (the SIM's NR
     * carriers), else from the channel among the modem's bands. RRC's data for the frequency ([told], by SSB channel:
     * [com.efira.app.modem.NrFrame.ssbCarriers]) wins over the channel's. Throws [IllegalArgumentException] with the
     * reason when this modem can't do the command.
     */
    fun requests(
        command: ForcingCommand, held: QmiHeld, carriers: List<DiagNrCarrier> = emptyList(),
        told: Map<Long, com.efira.app.modem.SsbCarrier> = emptyMap(),
    ): List<QmiRequest> = when (command) {
        is ForcingCommand.Technologies -> if (command.technologies.isEmpty()) emptyList() else {
            // NR-only is illegal while NR mode is NSA (SA disabled); switch NR mode to SA in the same 0x0033 message.
            val fixMode = if (command.technologies == setOf(Rat.NR) && held.selection?.nrMode == NrMode.NSA) NrMode.SA else null
            listOf(technologies(command.technologies, withMode = fixMode))
        }
        is ForcingCommand.Bands -> if (command.bands.isEmpty()) emptyList() else listOf(bands(command.family, command.bands, held))
        is ForcingCommand.Mode -> {
            // NSA requires an LTE anchor; if LTE is currently off (e.g. NR-only), re-enable LTE in the same 0x0033 message.
            val curTech = held.selection?.technologies.orEmpty()
            val fixTech = if (command.mode == NrMode.NSA && curTech.isNotEmpty() && Rat.LTE !in curTech) curTech + Rat.LTE else null
            listOf(mode(command.mode, withTechnologies = fixTech))
        }
        is ForcingCommand.LockCells -> command.pcis.distinct().take(MAX_CELLS).let { if (it.isEmpty()) emptyList() else listOf(lteLock(command.earfcn, it)) }
        ForcingCommand.ReleaseCells -> listOf(lteLock(0, emptyList()))
        is ForcingCommand.LockNrCell -> listOf(nrLock(command, carriers, held.hardware?.nr.orEmpty(), told))
        ForcingCommand.ReleaseNrCell -> nrRelease(held)
        is ForcingCommand.LockPlmn -> listOf(network(command))
        ForcingCommand.ReleasePlmn -> listOf(network(null))
        is ForcingCommand.Usage -> listOf(usage(command.usage))
        is ForcingCommand.LockCellOf -> throw IllegalArgumentException("this modem has no ${command.rat.label} cell lock")
        is ForcingCommand.Aggregation -> throw IllegalArgumentException("this modem has no aggregation switch")
        is ForcingCommand.ClearAll -> buildList {
            val state = command.state
            // Only forced items are written: each change takes the modem a while.
            // Combine technologies + NR mode in one 0x0033 when both are forced so X55 never hits an illegal NR-only+NSA state.
            val openTech = state.technologiesForced && state.available.isNotEmpty()
            if (openTech && state.modeForced) {
                add(technologies(state.openTechnologies, withMode = NrMode.BOTH))
            } else {
                if (openTech) add(technologies(state.openTechnologies))
                if (state.modeForced) add(mode(NrMode.BOTH))
            }
            if (state.families.any(state::forced)) addAll(allBands(requireNotNull(held.hardware) { "the modem does not name its bands" }, held.nrLists))
            if (!state.lteCells.isNullOrEmpty()) add(lteLock(0, emptyList()))
            if (state.nrCell != null || !state.nrCells.isNullOrEmpty()) addAll(nrRelease(held))
            if (state.plmnForced) add(network(null))
            if (state.usageForced) state.usageBefore?.let { add(usage(it)) }
        }
    }

    private fun bands(family: BandFamily, bands: Set<Int>, held: QmiHeld): QmiRequest {
        val hardware = requireNotNull(held.hardware) { "the modem does not name its bands" }
        val unknown = bands - hardware.bands(family)
        require(unknown.isEmpty()) { "${family.title} bands the modem does not have: " + unknown.sorted().joinToString(", ") }
        return when (family) {
            BandFamily.LTE -> lteBands(bands)
            BandFamily.NR, BandFamily.NR_NSA, BandFamily.NR_SA -> nrBands(family, bands)
            BandFamily.GSM, BandFamily.WCDMA -> {
                val word = requireNotNull(held.selection?.legacy) { "the modem does not tell its ${family.title} bands" }
                legacyBands(requireNotNull(LegacyBands.with(family, word, bands)) { "${family.title} bands the modem has no place for" })
            }
        }
    }

    private fun nrRelease(held: QmiHeld): List<QmiRequest> {
        val lock = requireNotNull(held.nrLock) { "the modem does not tell its NR cell lock" }
        return if (lock.none) emptyList() else listOf(NR_RELEASE)
    }

    private fun nrLock(
        command: ForcingCommand.LockNrCell, carriers: List<DiagNrCarrier>, nrBands: Set<Int>, told: Map<Long, com.efira.app.modem.SsbCarrier>,
    ): QmiRequest {
        // QMI sometimes names an SA cell by its carrier's channel; the lock needs the SSB's.
        val asked = command.arfcn.toLong()
        val carrier = carriers.firstOrNull { it.arfcn == asked } ?: carriers.firstOrNull { it.dlArfcn == asked }
        val arfcn = carrier?.arfcn ?: asked
        // Band: the modem's for a carrier it is on, else RRC's for the frequency, else the channel's among the modem's
        // bands (every n261 channel is also in n257, so at 28 GHz only RRC can tell).
        val frequency = told[arfcn]
        val band = carrier?.band?.takeIf { nrBandFitsArfcn(it, arfcn) } ?: frequency?.band?.takeIf { nrBandFitsArfcn(it, arfcn) } ?: nrBandForArfcn(arfcn, nrBands)
        val scs = nrSsbScsKhz(band, carrier?.scsKhz, frequency?.spacingKhz)
        val pci = command.pci ?: return nrChannelLock(arfcn, scs)
        return nrCellLock(arfcn, pci, scs, requireNotNull(band) { "NR-ARFCN $arfcn is in no NR band" })
    }

    /** Why a request failed, in one line; null on success. */
    internal fun failure(answer: QmiPipe.Answer, request: QmiRequest? = null): String? {
        val reply = answer.reply
        return when {
            reply == null -> "no answer from the modem (${answer.failure ?: "unreadable"})"
            reply.ok -> null
            else -> {
                val detail = request?.let { req ->
                    val tlvs = runCatching { requestTlvs(req).keys.joinToString(",") { "0x%02X".format(it) } }.getOrNull()
                    if (!tlvs.isNullOrEmpty()) ", 0x%04X [%s]".format(req.message, tlvs) else ", 0x%04X".format(req.message)
                }.orEmpty()
                "the modem refused (QMI error ${reply.error}$detail)"
            }
        }
    }

    internal fun noEffect(answer: QmiPipe.Answer): Boolean = answer.reply?.let { !it.ok && it.error == QMI_NO_EFFECT } == true

    /** The modem refused the request in its current state (e.g. radio on). */
    internal fun notNow(answer: QmiPipe.Answer): Boolean = answer.reply?.let { !it.ok && it.error == QMI_INCOMPATIBLE_STATE } == true

    /** The modem refused a TLV it does not accept (QMI error 17, e.g. 0x2B vs 0x2F/0x30 or 0x15 vs 0x24 on X52/X55). */
    internal fun missingArgument(answer: QmiPipe.Answer): Boolean = answer.reply?.let { !it.ok && it.error == QMI_MISSING_ARGUMENT } == true

    /** Parses the TLVs of an outgoing [QmiRequest] into (type -> bytes). */
    private fun requestTlvs(request: QmiRequest): Map<Int, ByteArray> {
        val out = LinkedHashMap<Int, ByteArray>()
        val v = QmiValue(request.values)
        while (v.left >= 3) {
            val type = v.u8()
            val len = v.u16()
            if (len > v.left) break
            out[type] = v.bytes(len)
        }
        return out
    }

    internal class MissingArgFallback(val tag: String, val requests: List<QmiRequest>, val learnedNrSeparate: Boolean? = null)

    /**
     * Fallback sequences when NAS 0x0033 returns QMI error 17 (QMI_ERR_MISSING_ARG), modelled on QMIToolBox:
     * - Combined NR 0x2B refused -> try separate SA+NSA (0x2F+0x30 together, then 0x2F and 0x30 individually).
     * - Separate NR 0x2F or 0x30 refused -> fall back to combined NR 0x2B.
     * - Legacy 8-byte LTE 0x15 refused -> try 32-byte LTE extended 0x24 (and vice versa if bands fit in 8 bytes).
     */
    internal fun fallbacksForMissingArg(request: QmiRequest): List<MissingArgFallback> {
        if (request.message != 0x0033) return emptyList()
        val tlvs = runCatching { requestTlvs(request) }.getOrDefault(emptyMap())
        val out = ArrayList<MissingArgFallback>()
        val nrCombined = tlvs[0x2B]
        if (nrCombined != null && nrCombined.size == 64 && 0x2F !in tlvs && 0x30 !in tlvs) {
            out += MissingArgFallback("nr_0x2F_0x30_combined", listOf(nrBothBands(nrCombined)), learnedNrSeparate = true)
            out += MissingArgFallback(
                "nr_0x2F_then_0x30",
                listOf(preference { raw(0x2F, nrCombined) }, preference { raw(0x30, nrCombined) }),
                learnedNrSeparate = true,
            )
        }
        val nrSingle = tlvs[0x2F] ?: tlvs[0x30]
        if (nrSingle != null && nrSingle.size == 64 && 0x2B !in tlvs) {
            out += MissingArgFallback("combined_nr_0x2B", listOf(preference { raw(0x2B, nrSingle) }), learnedNrSeparate = false)
        }
        val lte8 = tlvs[0x15]
        if (lte8 != null && lte8.size == 8 && 0x24 !in tlvs) {
            val lte32 = ByteArray(32).also { lte8.copyInto(it) }
            out += MissingArgFallback("lte_ext_0x24", listOf(preference { raw(0x24, lte32) }))
        }
        val lte32 = tlvs[0x24]
        if (lte32 != null && lte32.size == 32 && 0x15 !in tlvs && (8 until 32).all { lte32[it].toInt() == 0 }) {
            out += MissingArgFallback("lte_legacy_0x15", listOf(preference { raw(0x15, lte32.copyOf(8)) }))
        }
        val modePref = tlvs[0x11]
        if (modePref != null && modePref.size == 2 && 0x2E !in tlvs) {
            val bits = (modePref[0].toInt() and 0xFF) or ((modePref[1].toInt() and 0xFF) shl 8)
            if (bits == 0x40) {
                out += MissingArgFallback("rat_nr_with_sa", listOf(preference { raw(0x11, modePref); value(0x2E) { u32(2) } }))
                out += MissingArgFallback("rat_nr_with_both", listOf(preference { raw(0x11, modePref); value(0x2E) { u32(0) } }))
            }
        }
        val nrMode = tlvs[0x2E]
        if (nrMode != null && nrMode.size == 4 && 0x11 !in tlvs) {
            val m = nrMode[0].toInt() and 0xFF
            if (m == 1) {
                out += MissingArgFallback("mode_nsa_with_lte_nr", listOf(preference { value(0x11) { u16(0x50) }; raw(0x2E, nrMode) }))
            } else if (m == 2) {
                out += MissingArgFallback("mode_sa_with_all_rat", listOf(preference { value(0x11) { u16(0x5C) }; raw(0x2E, nrMode) }))
            }
        }
        return out
    }

    /** Whether the modem itself refused (not the helper or the transport). */
    internal fun refused(answer: QmiPipe.Answer): Boolean = answer.reply?.ok == false

    /** Result of a [probe] write: true accepted (no effect counts), false refused, null no reply or not written. */
    internal fun listTaken(answer: QmiPipe.Answer?): Boolean? = answer?.reply?.let { it.ok || it.error == QMI_NO_EFFECT }

    /**
     * Whether the answer is final for this modem: accepted, or refused as a value it never takes. A busy modem or no
     * reply is probed again at the next app start.
     */
    internal fun lasting(answer: QmiPipe.Answer?): Boolean = answer?.reply?.let { it.ok || it.error == QMI_NO_EFFECT || it.error == QMI_MISSING_ARGUMENT } == true
}
