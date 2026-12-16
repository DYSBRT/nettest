package com.efira.app.modem.asn1

import com.efira.app.modem.qc.L3Message

/**
 * The phone's other answers in one capability exchange. A network may ask for eutra, nr and eutra-nr in separate
 * UECapabilityEnquiry messages, and the phone answers each with a UE Capability Information of its own. An EN-DC
 * container (UE-MRDC-Capability) carries only feature set combinations: the feature sets they name are the nr
 * container's featureSets and the eutra container's featureSetsEUTRA, and the ids agree across the three containers
 * of requests with the same filter (TS 38.331 5.6.1.4, NOTE 2). So EN-DC has layers only together with those answers.
 *
 * Answers are taken while each is within [GAP_MS] of the next one towards the message, at most [SIDE_MOST] on either
 * side; [CapabilityCombos.of] then takes, per RAT, the nearest container with the same band filter.
 */
object CapabilityExchange {
    /** Answers to one exchange follow within tens of milliseconds; ten seconds leaves room for a slow network. */
    const val GAP_MS = 10_000L

    private const val SIDE_MOST = 3

    /**
     * The other UE Capability Information messages of [message]'s exchange in [messages] (one SIM's list in time
     * order, holding [message]), nearest first. Empty if [message] is not in the list.
     */
    fun answers(messages: List<L3Message>, message: L3Message): List<L3Message> {
        if (!CapabilityCombos.isCapability(message)) return emptyList()
        val at = messages.indexOfLast { it === message }
        if (at < 0) return emptyList()
        val out = ArrayList<L3Message>()
        for (step in intArrayOf(-1, 1)) {
            var edge = message.at
            var taken = 0
            var index = at + step
            while (index in messages.indices && taken < SIDE_MOST) {
                val other = messages[index]
                if (kotlin.math.abs(other.at - edge) > GAP_MS) break
                if (other.sim == message.sim && CapabilityCombos.isCapability(other)) {
                    out += other
                    edge = other.at
                    taken++
                }
                index += step
            }
        }
        return out.sortedBy { kotlin.math.abs(it.at - message.at) }
    }

    /** The RATs an answer carries, as its summary names them ("eutra,nr"); null where it names none. */
    fun rats(message: L3Message): List<String>? =
        message.detail?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.takeIf { it.isNotEmpty() }
}
