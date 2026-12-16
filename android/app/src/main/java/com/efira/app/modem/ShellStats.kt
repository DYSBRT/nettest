package com.efira.app.modem

/**
 * Link stats Android's telephony gives the shell user (no root, via Shizuku): the modem's own capacity estimate and its
 * time split (transmitting per power level, receiving, idle, asleep). Times cover the whole modem, not one SIM.
 */
data class ShellStats(
    /** The modem's current link capacity estimate, kbit/s; null if the radio gives none. */
    val downKbps: Int? = null,
    val upKbps: Int? = null,
    /** Transmit time since the previous query, ms, per power level ([TX_LEVELS], weakest first); may be empty. */
    val txMs: List<Long> = emptyList(),
    val rxMs: Long? = null,
    val idleMs: Long? = null,
    val sleepMs: Long? = null,
    /** Wall-clock time between the two queries, ms; null in older logs. */
    val wallMs: Long? = null,
) {
    /** True if idle and sleep time are reported; Qualcomm gives only busy time (both 0 on an X52). */
    val restAccounted: Boolean get() = (idleMs ?: 0) + (sleepMs ?: 0) > 0

    /**
     * Total time the shares refer to, ms: the modem's own total, or wall-clock time when only busy time is reported, so
     * receive time is a share of real time, not of busy time. Transmit and receive then overlap (FDD keeps the receiver
     * on while sending; an X52 receives all the time and sends 8 % of it), so shares need not sum to 100 %. 0
     * without data.
     */
    val spanMs: Long get() {
        val wall = wallMs
        return if (restAccounted || wall == null) txMs.sum() + (rxMs ?: 0) + (idleMs ?: 0) + (sleepMs ?: 0) else wall
    }

    companion object {
        /** Android's five transmit power levels (ModemActivityInfo). */
        val TX_LEVELS = listOf("< 0 dBm", "0–5 dBm", "5–15 dBm", "15–20 dBm", "> 20 dBm")
    }
}
