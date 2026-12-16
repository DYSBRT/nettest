package com.efira.app.modem.qc

/**
 * Decides when to restart the DIAG helper because no logs arrive. A restarted modem may forget the helper's log
 * subscription; the helper resubscribes after some seconds of silence (modemd/efira-diagd.c), and if that fails (the
 * vendor library or its diag-router lost the client) a fresh helper starts over. Silence counts only while a SIM is
 * on an LTE or NR cell per QMI: an idle modem logs every paging cycle there, while with the radio off or on GSM/UMTS
 * it may rightly be silent. Restarts back off exponentially.
 */
internal class DiagWatch {
    private var onCellSince = 0L
    private var next = 0L
    private var wait = FIRST_WAIT_MS

    /**
     * Called every round: [now] on the uptime clock, how long the helper has had no logs ([quiet], ms; null from older
     * helpers that don't report it), [logs] received since it started, and whether a SIM is [onCell].
     */
    fun due(now: Long, quiet: Long?, logs: Long, onCell: Boolean): Boolean {
        if (!onCell) {
            onCellSince = 0L
            return false
        }
        if (onCellSince == 0L) onCellSince = now
        quiet ?: return false
        if (quiet < QUIET_MS) {
            // Real logs, not just a freshly started helper (its silence counts from its start).
            if (logs > 0) {
                wait = FIRST_WAIT_MS
                next = minOf(next, now + FIRST_WAIT_MS)
            }
            return false
        }
        if (now - onCellSince < QUIET_MS || now < next) return false
        next = now + wait
        wait = (wait * 2).coerceAtMost(MOST_WAIT_MS)
        return true
    }

    companion object {
        /** By then the helper has resubscribed once, with time for the modem to apply it. */
        const val QUIET_MS = 20_000L
        const val FIRST_WAIT_MS = 60_000L
        const val MOST_WAIT_MS = 960_000L
    }
}

/**
 * Decides when to restart a DIAG helper that reads no logs (it got no DCI client and only serves modem commands over
 * QRTR, modemd/diag_qrtr.h). The cause may pass (diag-router not up yet, too many DCI clients), so a fresh helper is
 * tried with exponential backoff: each start needs root again, and a kernel without a DIAG device won't gain one.
 * Nothing is started when the helper says a restart cannot help.
 */
internal class LogsRetry {
    private var next = 0L
    private var wait = FIRST_WAIT_MS

    /** Called while the helper reads no logs: [now] on the uptime clock; [mayHelp] is the helper's own verdict. */
    fun due(now: Long, mayHelp: Boolean): Boolean {
        if (!mayHelp) return false
        if (next == 0L) next = now + wait
        if (now < next) return false
        wait = (wait * 2).coerceAtMost(MOST_WAIT_MS)
        next = now + wait
        return true
    }

    /** Logs arrived: the next outage starts the backoff over. */
    fun reset() {
        next = 0L
        wait = FIRST_WAIT_MS
    }

    companion object {
        const val FIRST_WAIT_MS = 30_000L
        const val MOST_WAIT_MS = 960_000L
    }
}
