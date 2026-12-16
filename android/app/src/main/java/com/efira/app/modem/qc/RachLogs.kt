package com.efira.app.modem.qc

/** A raw item from the DIAG helper, in the modem's logging order: a signalling message or a RACH log. */
sealed interface ModemLog {
    /** The helper's sequence number for the log. */
    val number: Long

    /** System.currentTimeMillis() when the helper received it. */
    val at: Long

    /** The modem's subscription, 1 or 2. */
    val sim: Int
}

/** A time on the cell's clock: radio frame (0–1023) and subframe (0–9, 1 ms each). */
data class RadioTick(val frame: Int, val subframe: Int) {
    /** Milliseconds from [earlier] to this one, across the clock's wrap (every 10.24 s). */
    fun since(earlier: RadioTick): Int = ((frame * 10 + subframe) - (earlier.frame * 10 + earlier.subframe)).mod(10_240)

    override fun toString(): String = "$frame.$subframe"
}

/** The cell's random access settings (SIB2) as the modem's MAC applied them. */
data class RachConfig(
    /** preambleInitialReceivedTargetPower, dBm. */
    val targetPower: Int,
    /** powerRampingStep, dB. */
    val rampingStep: Int,
    /** sizeOfRA-PreamblesGroupA and numberOfRA-Preambles. */
    val groupASize: Int,
    val preambles: Int,
    /** preambleTransMax: preambles sent before the access gives up. */
    val maxPreambles: Int,
    /** mac-ContentionResolutionTimer, ms. */
    val contentionTimerMs: Int,
    /**
     * messageSizeGroupA, bytes. Fields from here to [highSpeed] are null where the modem doesn't log them (Shannon:
     * only the MAC's preamble, power ramping and supervision settings).
     */
    val groupAMessageBytes: Int?,
    /** The phone's power limit on the cell, dBm. */
    val maxPower: Int?,
    /** deltaPreambleMsg3, dB. */
    val msg3Offset: Int?,
    val prachConfigIndex: Int?,
    val zeroCorrelationZone: Int?,
    val rootSequence: Int?,
    val frequencyOffset: Int?,
    val highSpeed: Boolean?,
    /** maxHARQ-Msg3Tx. */
    val maxMsg3Transmissions: Int,
    /** ra-ResponseWindowSize, subframes. */
    val responseWindow: Int,
)

/**
 * A random access response's uplink grant, as TS 36.213 §6.2 packs it into 20 bits, without its resource blocks: those
 * depend on the carrier bandwidth, which the log lacks, and Msg3's own log gives them directly.
 */
data class RachGrant(val hopping: Boolean, val mcs: Int, val tpcDb: Int, val delayed: Boolean, val csiRequest: Boolean)

/**
 * The modem's LTE random access logs: the trigger, the four messages and how each try ended. A field is null when the
 * log version's layout isn't known; the log still counts as an event. Nothing identifying the subscriber is kept: the
 * contention identity (part of the S-TMSI) is skipped.
 */
sealed class RachLog : ModemLog

/** 0xB061: the MAC starts an access. */
class RachTrigger(
    override val number: Long, override val at: Long, override val sim: Int,
    /** 0 connection request, 1 radio link failure, 2 uplink data, 3 downlink data, 4 handover. */
    val reason: Int?,
    val contention: Boolean?,
    /** Path loss the preamble power is computed from, dB. */
    val pathLoss: Int?,
    val config: RachConfig?,
) : RachLog()

/** 0xB167: a preamble sent. */
class RachMsg1(
    override val number: Long, override val at: Long, override val sim: Int,
    val preamble: Int?,
    /** Zadoff–Chu root and cyclic shift of the preamble. */
    val root: Int?,
    val cyclicShift: Int?,
    /** Power asked for by the cell's settings and path loss, and power actually sent, dBm. */
    val txPower: Int?,
    val actualTxPower: Int?,
    val sent: RadioTick?,
    /** The response window. */
    val windowStart: RadioTick?,
    val windowEnd: RadioTick?,
    val raRnti: Int?,
) : RachLog()

/** 0xB168: the random access response. */
class RachMsg2(
    override val number: Long, override val at: Long, override val sim: Int,
    val received: RadioTick?,
    /** In steps of 16 Ts, 78 m each. */
    val timingAdvance: Int?,
    val temporaryRnti: Int?,
) : RachLog()

/** 0xB169: the phone's first scheduled transmission (Msg3). */
class RachMsg3(
    override val number: Long, override val at: Long, override val sim: Int,
    val sent: RadioTick?,
    val rbStart: Int?,
    val rbCount: Int?,
    val mcs: Int?,
    val harq: Int?,
) : RachLog()

/** 0xB16A: contention resolution. */
class RachMsg4(
    override val number: Long, override val at: Long, override val sim: Int,
    val received: RadioTick?,
    val passed: Boolean?,
) : RachLog()

/** 0xB062: one access try ended. */
class RachAttemptEnd(
    override val number: Long, override val at: Long, override val sim: Int,
    /** Try number, from 1. */
    val counter: Int?,
    /** 0 success, 1 no response (Msg2), 2 contention timer expired, 3 contention lost, 4 aborted. */
    val result: Int?,
    val contention: Boolean?,
    val preamble: Int?,
    /** PREAMBLE_RECEIVED_TARGET_POWER of this try, dBm: the cell's target plus ramping so far. */
    val targetPower: Int?,
    val backoffMs: Int?,
    val temporaryRnti: Int?,
    val timingAdvance: Int?,
    val grant: RachGrant?,
    /** Msg3 size, bytes. */
    val grantBytes: Int?,
    val uplinkEarfcn: Int?,
    /**
     * Where the modem logs the try in one record (Shannon 0x17): the power asked for by settings and path loss, the
     * power sent (dBm), and the RA-RNTI. Qualcomm's come with Msg1.
     */
    val txPower: Int? = null,
    val actualTxPower: Int? = null,
    val raRnti: Int? = null,
    /**
     * The cell's settings and path loss when they arrive only after the trigger (Shannon sends them during connection
     * setup); the access uses them when its trigger had none.
     */
    val config: RachConfig? = null,
    val pathLoss: Int? = null,
    /** The try's cell, where the record names it (Shannon 0x17). */
    val earfcn: Int? = null,
    val pci: Int? = null,
) : RachLog()

/** A step of an NR random access try (Shannon 0xF1 20, its last byte). */
enum class NrRachStep {
    /** Preamble sent. */
    MSG1,
    /** No response within the window: the next try follows, or the access gives up. */
    NO_RESPONSE,
    /** RAR received for the preamble; it carries the timing advance. */
    RESPONSE,
    /** Contention resolved. */
    RESOLVED,
    SUCCESS,
    /** The access gave up: the cell's maximum number of preambles went unanswered. */
    FAILURE,
}

/**
 * One step of an NR random access try (Shannon 0xF1 20, one record per step): the try number within the access, the
 * preamble, the target SSB and its level, and the RAR's timing advance once received.
 */
class NrRachRecord(
    override val number: Long, override val at: Long, override val sim: Int,
    val step: NrRachStep,
    val counter: Int?,
    val preamble: Int?,
    val ssb: Int?,
    /** The SSB's RSRP as measured for the try, dBm. */
    val ssbRsrp: Int?,
    val timingAdvance: Int?,
) : RachLog()

/**
 * The PRACH as the physical layer sent it (Shannon 0xF1 12): the cell's configuration index and the power, 0.1 dBm.
 * The modem logs it without a SIM ([sim] 0); it belongs to the access in progress.
 */
class NrPrachSent(
    override val number: Long, override val at: Long, override val sim: Int,
    val configIndex: Int?,
    val powerTenths: Int?,
    /** Try number within the access and preamble, matching an [NrRachRecord] try. */
    val counter: Int?,
    val preamble: Int?,
) : RachLog()

/** The C-RNTI the NR connection got from its access; null once it ends (Shannon 0xF2 62). */
class NrConnectionRnti(
    override val number: Long, override val at: Long, override val sim: Int,
    val rnti: Int?,
) : RachLog()

/**
 * 0xB889 (Qualcomm): the NR MAC starts an access. Reason in the MAC's numbering: 0 connection request, 1 radio link
 * failure, 2 handover, 3 uplink data, 4 downlink data, 6 beam failure, 7 system information request, 8 resume, 9 back
 * in service, 10 DRX cycle clash, 11 timing out of range. Also: whether it has a dedicated preamble (contention free;
 * null where the modem leaves it to the try), the target C-RNTI, and the contention kind (0 contention free,
 * 1 resolved by a downlink MAC CE, 2 by an uplink grant, 3 by a PDCCH to the C-RNTI, 4 mixed).
 */
class NrRachTrigger(
    override val number: Long, override val at: Long, override val sim: Int,
    val reason: Int?,
    val contentionFree: Boolean?,
    val cRnti: Int?,
    val contentionKind: Int? = null,
) : RachLog()

/**
 * 0xB88A (Qualcomm): one NR random access try as the MAC summarizes it at its end: try number, target SSB, [result]
 * (modem numbering: 0 success; 1 no response in the window, 2 response for another preamble, 3 pruned, 4 backoff only,
 * i.e. the four with no response for this preamble; 5 contention timer expired, 6 contention lost, 7 aborted), the
 * cell's PRACH configuration, the preamble with its root and RA-RNTI, the preamble's and response's times on the
 * cell's clock (frame, subframe), and the response's temporary C-RNTI and timing advance. Unknown versions give the
 * log without fields.
 */
class NrRachTry(
    override val number: Long, override val at: Long, override val sim: Int,
    val counter: Int?,
    val ssb: Int?,
    val result: Int?,
    val contentionFree: Boolean?,
    /** The try got the response (Msg2) and the contention resolution (Msg4). */
    val answered: Boolean,
    val resolved: Boolean,
    val prachConfig: Int?,
    val preamble: Int?,
    val root: Int?,
    val raRnti: Int?,
    val sentAt: RadioTick?,
    val answeredAt: RadioTick?,
    val temporaryRnti: Int?,
    val timingAdvance: Int?,
    /** The preamble power, dBm, and its cell (MediaTek logs them with the try). */
    val txPower: Int? = null,
    val pci: Int? = null,
) : RachLog()

/**
 * Reads the random access logs the DIAG helper passes on (modemd/efira-diagd.c). The layouts come from a Snapdragon
 * 750G (X52), checked against the cell's SIB2 and across logs: preamble, temporary RNTI and timing advance each appear
 * in two logs; Msg3 goes six subframes after Msg2 and the ACK four after Msg4; the cyclic shift is the preamble number
 * times the cell's zone. Other log versions give the log without fields.
 * The X105's MAC subpackets (SM8975: settings 9, reason 5, try 7) were checked against both
 * cells' SIB2 (setup and handover with a dedicated preamble) and the phone's Msg2 and Msg3 logs.
 */
object RachLogs {
    const val MAC_TRIGGER = 0xB061
    const val MAC_ATTEMPT = 0xB062
    const val ML1_MSG1 = 0xB167
    const val ML1_MSG2 = 0xB168
    const val ML1_MSG3 = 0xB169
    const val ML1_MSG4 = 0xB16A
    const val NR_MAC_TRIGGER = 0xB889
    const val NR_MAC_ATTEMPT = 0xB88A

    fun parse(number: Long, at: Long, sim: Int, code: Int, p: ByteArray): RachLog? = when (code) {
        MAC_TRIGGER -> trigger(number, at, sim, p)
        MAC_ATTEMPT -> attempt(number, at, sim, p)
        ML1_MSG1 -> msg1(number, at, sim, p)
        ML1_MSG2 -> msg2(number, at, sim, p)
        ML1_MSG3 -> msg3(number, at, sim, p)
        ML1_MSG4 -> msg4(number, at, sim, p)
        NR_MAC_TRIGGER -> nrTrigger(number, at, sim, p)
        NR_MAC_ATTEMPT -> nrAttempt(number, at, sim, p)
        else -> null
    }

    // ── NR MAC logs (Qualcomm): version (minor, major: 16 bits each), then fixed fields ──

    private fun nrVersion(p: ByteArray): Int = if (p.size >= 4) u16(p, 2) shl 16 or u16(p, 0) else -1

    /**
     * Where 0xB889 holds the C-RNTI, reason and contention kind in each version. 2.1 is from an X52; 3.14 reads an
     * SM8850's (X85) accesses whole (a handover's C-RNTI is its try's temporary one). From 3.8 the reason has seven
     * bits (the values fit either way). The contention kind is 0 for a dedicated preamble, 4 for mixed (the try then
     * says which). 5.0 and 5.1 come from an SM8975 (X105); 5.2 is 5.1 with the L1/L2-triggered mobility part appended.
     */
    private val NR_TRIGGER: Map<Int, IntArray> = buildMap {
        fun versions(major: Int, minors: IntRange, cRnti: Int, reason: Int, contention: Int) {
            for (minor in minors) put(major shl 16 or minor, intArrayOf(cRnti, reason, contention))
        }
        versions(1, 0..0, 16, 18, 20); versions(1, 1..2, 16, 18, 21)
        versions(2, 0..0, 16, 18, 20); versions(2, 1..1, 16, 18, 21); versions(2, 2..3, 20, 22, 25); versions(2, 4..4, 20, 22, 29)
        versions(3, 0..1, 8, 10, 13); versions(3, 2..5, 12, 14, 17); versions(3, 6..6, 12, 14, 25)
        versions(3, 7..11, 12, 14, 22); versions(3, 12..14, 12, 14, 26)
        versions(4, 0..0, 12, 14, 22); versions(4, 1..2, 12, 14, 20)
        versions(5, 0..2, 12, 14, 30)
    }

    private fun nrTrigger(number: Long, at: Long, sim: Int, p: ByteArray): NrRachTrigger {
        val where = NR_TRIGGER[nrVersion(p)]?.takeIf { p.size > it[2] } ?: return NrRachTrigger(number, at, sim, null, null, null)
        val contention = u8(p, where[2])
        return NrRachTrigger(
            number, at, sim, reason = u8(p, where[1]) and 0x7F,
            contentionFree = if (contention == NR_MIXED) null else contention == 0, cRnti = u16(p, where[0]).takeIf { it != 0 },
            contentionKind = contention,
        )
    }

    /** Contention kind "mixed mode": the access may go either way. */
    private const val NR_MIXED = 4

    /**
     * One version's offsets in 0xB88A: the head fields, where Msg1's part starts and its layout ([shape]), where the
     * response's part starts and whether its grant precedes the temporary C-RNTI ([grant]).
     */
    private class NrTryLayout(
        val counter: Int, val ssb: Int, val result: Int, val contention: Int, val mask: Int,
        val msg1: Int, val shape: Int, val msg2: Int, val grant: Boolean,
    ) {
        /** The last byte read with the response; a shorter payload is not this version. */
        val size: Int get() = msg2 + if (grant) 14 else 10
    }

    /**
     * 0xB88A by version. After the head (try number, SSB, result, contention kind, and messages reached: bit 0 Msg1,
     * 1 Msg2, 2 Msg3, 3 Msg4) comes Msg1's part: its time (frame in the low 10 bits of 16, subframe in the top 6), then
     * by [NrTryLayout.shape]: 0 PRACH configuration (8 bits at +5), preamble (+7), root (16 bits at +10), RA-RNTI
     * (+14); 1 configuration in 9 bits at +6, preamble at +8, RA-RNTI at +14 (the root may be 7 bits there: not read);
     * 2 configuration, root, preamble and RA-RNTI at +6, +8, +10, +16. The response's part: its time, then temporary
     * C-RNTI and timing advance at +6 and +8, or +10 and +12 when the grant comes first. Checked: 2.7 on a Snapdragon
     * 750G (X52) and 3.19 on an SM8850 (X85) against the cell's settings (RA-RNTI = 1 + first symbol + 14 ×
     * the preamble's subframe, TS 38.321; TS 38.211 gives the format from the configuration); 2.7, 3.8, 3.10, 3.14,
     * 3.18 and 3.19 against the helper's timing advance offsets (efira-diagd.c, B88A_TA). Versions before 2.3 keep the
     * head elsewhere and give the log without fields.
     */
    private val NR_TRY: Map<Int, NrTryLayout> = buildMap {
        fun versions(major: Int, minors: IntRange, head: IntArray, msg1: Int, shape: Int, msg2: Int, grant: Boolean = false) {
            for (minor in minors) put(major shl 16 or minor, NrTryLayout(head[0], head[1], head[2], head[3], head[4], msg1, shape, msg2, grant))
        }
        val two = intArrayOf(16, 18, 21, 22, 23)
        versions(2, 3..7, two, 28, 0, 56); versions(2, 8..9, two, 28, 1, 56); versions(2, 10..11, two, 28, 2, 64)
        val three = intArrayOf(8, 10, 13, 14, 15)
        versions(3, 0..0, three, 20, 0, 48); versions(3, 1..1, three, 20, 1, 48)
        val later = intArrayOf(8, 10, 14, 15, 16)
        versions(3, 2..5, later, 24, 2, 60); versions(3, 6..6, later, 24, 2, 64); versions(3, 7..7, later, 60, 2, 100)
        versions(3, 8..8, later, 52, 2, 96); versions(3, 9..9, later, 56, 2, 100)
        // With the power ramping count after the try number.
        val ramped = intArrayOf(8, 11, 15, 18, 19)
        versions(3, 10..10, ramped, 68, 2, 112); versions(3, 11..12, ramped, 84, 2, 128); versions(3, 13..15, ramped, 84, 2, 128, grant = true)
        versions(3, 16..17, ramped, 92, 2, 136, grant = true); versions(3, 18..18, ramped, 120, 2, 164, grant = true)
        versions(3, 19..19, ramped, 128, 2, 172, grant = true)
        versions(4, 0..0, ramped, 28, 2, 64, grant = true); versions(4, 1..1, ramped, 84, 2, 128, grant = true)
        // 5.0–5.4 (not seen from a modem yet): 5.0 and 5.1 are laid out as 3.19; from 5.2, four more bytes before
        // Msg1's part (5.3 and 5.4 use two for the L1/L2-triggered mobility flags) and the response's part 12 later.
        versions(5, 0..1, ramped, 128, 2, 172, grant = true); versions(5, 2..4, ramped, 132, 2, 184, grant = true)
    }

    private fun nrAttempt(number: Long, at: Long, sim: Int, p: ByteArray): NrRachTry {
        val l = NR_TRY[nrVersion(p)]?.takeIf { p.size >= it.size } ?: return NrRachTry(
            number, at, sim, null, null, null, null, answered = false, resolved = false, prachConfig = null, preamble = null,
            root = null, raRnti = null, sentAt = null, answeredAt = null, temporaryRnti = null, timingAdvance = null,
        )
        val mask = u8(p, l.mask)
        val answered = mask and 2 != 0
        val first = l.msg1
        val answer = l.msg2 + if (l.grant) 10 else 6
        return NrRachTry(
            number, at, sim,
            counter = u16(p, l.counter), ssb = u8(p, l.ssb), result = u8(p, l.result), contentionFree = u8(p, l.contention) == 0,
            answered = answered, resolved = mask and 8 != 0,
            prachConfig = when (l.shape) { 0 -> u8(p, first + 5); 1 -> u16(p, first + 6) and 0x1FF; else -> u16(p, first + 6) },
            preamble = u8(p, first + when (l.shape) { 0 -> 7; 1 -> 8; else -> 10 }),
            root = when (l.shape) { 0 -> u16(p, first + 10); 1 -> null; else -> u16(p, first + 8) },
            raRnti = u16(p, first + if (l.shape == 2) 16 else 14),
            sentAt = nrTick(u16(p, first)), answeredAt = if (answered) nrTick(u16(p, l.msg2)) else null,
            temporaryRnti = if (answered) u16(p, answer) else null,
            timingAdvance = if (answered) u16(p, answer + 2).takeIf { it <= 3846 } else null,
        )
    }

    /** NR time: frame in the low 10 bits, subframe in the top 6. */
    private fun nrTick(value: Int): RadioTick? = tick(value and 0x3FF, value shr 10)

    // ── MAC logs: version, count, then subpackets (id, version, size including these 4 bytes, payload) ──

    private class Subpacket(val id: Int, val version: Int, val start: Int, val size: Int)

    private fun subpackets(p: ByteArray): List<Subpacket> {
        if (p.size < 4) return emptyList()
        val out = ArrayList<Subpacket>()
        var at = 4
        repeat(u8(p, 1)) {
            if (at + 4 > p.size) return out
            val size = u16(p, at + 2)
            if (size < 4 || at + size > p.size) return out
            out += Subpacket(u8(p, at), u8(p, at + 1), at + 4, size - 4)
            at += size
        }
        return out
    }

    private const val SUB_CONFIG = 3
    private const val SUB_REASON = 5
    private const val SUB_ATTEMPT = 6

    private fun trigger(number: Long, at: Long, sim: Int, p: ByteArray): RachTrigger {
        var config: RachConfig? = null
        var reason: Int? = null
        var contention: Boolean? = null
        var pathLoss: Int? = null
        for (sub in subpackets(p)) {
            val s = sub.start
            if (sub.id == SUB_CONFIG && sub.version == 8 && sub.size >= 26) {
                config = RachConfig(
                    targetPower = s16(p, s + 3), rampingStep = u8(p, s + 5), groupASize = u8(p, s + 6), preambles = u8(p, s + 7),
                    maxPreambles = u8(p, s + 8), contentionTimerMs = u16(p, s + 9), groupAMessageBytes = u16(p, s + 11),
                    maxPower = s16(p, s + 14), msg3Offset = s16(p, s + 16), prachConfigIndex = u8(p, s + 18), zeroCorrelationZone = u8(p, s + 19),
                    rootSequence = u16(p, s + 20), frequencyOffset = u8(p, s + 22), highSpeed = u8(p, s + 23) != 0,
                    maxMsg3Transmissions = u8(p, s + 24), responseWindow = u8(p, s + 25),
                )
            }
            // Version 9: version 8 without the power limit; the fields after it are 2 bytes earlier.
            if (sub.id == SUB_CONFIG && sub.version == 9 && sub.size >= 24) {
                config = RachConfig(
                    targetPower = s16(p, s + 3), rampingStep = u8(p, s + 5), groupASize = u8(p, s + 6), preambles = u8(p, s + 7),
                    maxPreambles = u8(p, s + 8), contentionTimerMs = u16(p, s + 9), groupAMessageBytes = u16(p, s + 11),
                    maxPower = null, msg3Offset = s16(p, s + 14), prachConfigIndex = u8(p, s + 16), zeroCorrelationZone = u8(p, s + 17),
                    rootSequence = u16(p, s + 18), frequencyOffset = u8(p, s + 20), highSpeed = u8(p, s + 21) != 0,
                    maxMsg3Transmissions = u8(p, s + 22), responseWindow = u8(p, s + 23),
                )
            }
            // Bytes 3–8 are the contention identity (from the S-TMSI): not read. Version 5 lacks the group byte before
            // the path loss.
            if (sub.id == SUB_REASON && (sub.version == 2 && sub.size >= 17 || sub.version == 5 && sub.size >= 14)) {
                reason = u8(p, s + 2)
                contention = u8(p, s + 9) != 0
                pathLoss = u8(p, s + if (sub.version == 5) 13 else 14)
            }
        }
        return RachTrigger(number, at, sim, reason, contention, pathLoss, config)
    }

    private fun attempt(number: Long, at: Long, sim: Int, p: ByteArray): RachAttemptEnd {
        val subs = subpackets(p)
        subs.firstOrNull { it.id == SUB_ATTEMPT && it.version == 7 && it.size >= 57 }?.let { return attemptSeven(number, at, sim, p, it.start) }
        val sub = subs.firstOrNull { it.id == SUB_ATTEMPT && it.version == 0x31 && it.size >= 6 }
            ?: return RachAttemptEnd(number, at, sim, null, null, null, null, null, null, null, null, null, null, null)
        val s = sub.start
        val end = s + sub.size
        // One bit per message reached; they come in order, so the count says how far the try got.
        val reached = Integer.bitCount(u8(p, s + 5) and 0x07)
        // The three message parts follow one another; one not reached is absent in a short log and empty in a
        // full-length one (the X52 writes full length).
        val full = sub.size == 48
        var cursor = s + 6
        fun part(order: Int, size: Int): Int? {
            val present = reached >= order
            if (!present && !full) return null
            val start = cursor
            cursor += size
            return if (present && cursor <= end) start else null
        }
        val first = part(1, 4)
        val second = part(2, 7)
        val third = part(3, 7)
        // Msg3's own 10 bytes (with the contention identity) are skipped.
        val earfcn = if (full) u32(p, s + 34) else null
        return RachAttemptEnd(
            number, at, sim,
            counter = u8(p, s + 2), result = u8(p, s + 3), contention = u8(p, s + 4) != 0,
            preamble = first?.let { u8(p, it) }, targetPower = first?.let { s16(p, it + 2) },
            backoffMs = second?.let { u16(p, it) }, temporaryRnti = second?.let { u16(p, it + 3) }, timingAdvance = second?.let { u16(p, it + 5) },
            grant = third?.let { grant(u32(p, it) and 0xFFFFF) }, grantBytes = third?.let { u16(p, it + 4) },
            uplinkEarfcn = earfcn?.takeIf { it in 1..0x3FFFF },
        )
    }

    /**
     * Version 7 of the try subpacket, from [s] (seen on the X105): one fixed length, 68 bytes, every part in place
     * whether reached or not. After counter, result and kind, 14 unread bytes; then the bits of messages reached (19),
     * Msg1's part (20: preamble, 22: target power), Msg2's (27: backoff, 30: temporary C-RNTI, 32: timing advance),
     * Msg3's (12 bits from 34, then the RAR grant as sent over the air, 20 bits big-endian in bytes 35–37; 38: Msg3
     * size), the uplink EARFCN at 51. The grant bits match the RIV, MCS and power command in the phone's 0xB169 logs.
     */
    private fun attemptSeven(number: Long, at: Long, sim: Int, p: ByteArray, s: Int): RachAttemptEnd {
        val reached = Integer.bitCount(u8(p, s + 19) and 0x07)
        fun <T> part(order: Int, read: () -> T): T? = if (reached >= order) read() else null
        return RachAttemptEnd(
            number, at, sim,
            counter = u8(p, s + 2), result = u8(p, s + 3), contention = u8(p, s + 4) != 0,
            preamble = part(1) { u8(p, s + 20) }, targetPower = part(1) { s16(p, s + 22) },
            backoffMs = part(2) { u16(p, s + 27) }, temporaryRnti = part(2) { u16(p, s + 30) }, timingAdvance = part(2) { u16(p, s + 32) },
            grant = part(3) { grant(((u8(p, s + 35) shl 16) or (u8(p, s + 36) shl 8) or u8(p, s + 37)) and 0xFFFFF) },
            grantBytes = part(3) { u16(p, s + 38) },
            uplinkEarfcn = u32(p, s + 51).takeIf { it in 1..0x3FFFF },
        )
    }

    private val TPC_DB = intArrayOf(-6, -4, -2, 0, 2, 4, 6, 8)

    /** Hopping flag, resource block assignment (10 bits), truncated MCS (4), power command (3), delay, CSI. */
    internal fun grant(bits: Int): RachGrant = RachGrant(
        hopping = bits and 0x80000 != 0, mcs = (bits shr 5) and 0xF, tpcDb = TPC_DB[(bits shr 2) and 0x7],
        delayed = bits and 0x2 != 0, csiRequest = bits and 0x1 != 0,
    )

    // ── Layer 1 logs: packed bit fields after a version byte ──────────────

    private fun msg1(number: Long, at: Long, sim: Int, p: ByteArray): RachMsg1 {
        if (p.size < 32 || u8(p, 0) != 40) return RachMsg1(number, at, sim, null, null, null, null, null, null, null, null, null)
        return RachMsg1(
            number, at, sim,
            preamble = bits(p, 35, 6), root = bits(p, 41, 10), cyclicShift = bits(p, 51, 10),
            txPower = p[8].toInt(), actualTxPower = p[24].toInt(),
            sent = wideTick(u16(p, 14)), windowStart = wideTick(u16(p, 16)), windowEnd = wideTick(u16(p, 18)), raRnti = u16(p, 20),
        )
    }

    private fun msg2(number: Long, at: Long, sim: Int, p: ByteArray): RachMsg2 {
        if (p.size < 12 || u8(p, 0) != 24) return RachMsg2(number, at, sim, null, null, null)
        return RachMsg2(number, at, sim, received = wideTick(u16(p, 8)), timingAdvance = bits(p, 80, 11), temporaryRnti = bits(p, 42, 16))
    }

    private fun msg3(number: Long, at: Long, sim: Int, p: ByteArray): RachMsg3 {
        if (p.size < 12 || u8(p, 0) != 40) return RachMsg3(number, at, sim, null, null, null, null, null)
        return RachMsg3(
            number, at, sim,
            sent = tick(bits(p, 54, 10), bits(p, 64, 4)), rbStart = bits(p, 69, 7), rbCount = bits(p, 76, 7), mcs = bits(p, 38, 4), harq = bits(p, 91, 3),
        )
    }

    private fun msg4(number: Long, at: Long, sim: Int, p: ByteArray): RachMsg4 {
        if (p.size < 8 || u8(p, 0) != 1) return RachMsg4(number, at, sim, null, null)
        return RachMsg4(number, at, sim, received = tick(bits(p, 32, 10), bits(p, 42, 4)), passed = bits(p, 46, 1) == 1)
    }

    /** Frame in the low 10 bits of 16, subframe in the top 4. */
    private fun wideTick(value: Int): RadioTick? = tick(value and 0x3FF, value shr 12)

    private fun tick(frame: Int, subframe: Int): RadioTick? = if (subframe <= 9) RadioTick(frame, subframe) else null

    /** [count] bits from bit [from] of the packet, read as one little-endian number. */
    private fun bits(p: ByteArray, from: Int, count: Int): Int {
        var value = 0
        for (index in 0 until count) {
            val bit = from + index
            value = value or (((p[bit ushr 3].toInt() shr (bit and 7)) and 1) shl index)
        }
        return value
    }

    private fun u8(b: ByteArray, at: Int) = b[at].toInt() and 0xFF
    private fun u16(b: ByteArray, at: Int) = u8(b, at) or (u8(b, at + 1) shl 8)
    private fun s16(b: ByteArray, at: Int) = u16(b, at).toShort().toInt()
    private fun u32(b: ByteArray, at: Int) = u16(b, at) or (u16(b, at + 2) shl 16)
}
