package com.efira.app.modem.log

import com.efira.app.modem.qc.QcLogRaw
import com.efira.app.modem.sec.SdmRaw

/**
 * Times signalling by the modem's own clock where its arrival time is wrong. At the start of a diagnostics session the
 * modem hands over what it kept from before (seconds to hours of it), all arriving within milliseconds, so the helper
 * stamps it all alike. [QcLogRaw.tick] counts [TICKS_A_SECOND] (Shannon) and wraps every 36.4 h; a message that arrived
 * [LATE_MS] or more after its tick's time gets that time.
 *
 * The clock is read only from what is known to be live: the helper's own reading of it ([SdmRaw.CLOCK], v39: the packet
 * of any kind that arrived least after its tick, as the modem's answer at the session's start), or a message that
 * arrived [LIVE_AFTER_MS] after the session's first, since the hand-over comes at once. The hand-over's own newest
 * message can be minutes old, and reading the clock from it would give wrong times that look right. So the session's
 * first batches wait for a live one, up to [HOLD_MS] (by the readings' time); without one they go on as they came, and
 * so does all until one comes. Live and read back
 * alike: batches and readings come in the same order. Not thread-safe; the session calls it under its lock.
 */
internal class TickTimes {
    /** A live message: its arrival and tick. */
    private var anchorAt = 0L
    private var anchorTick = 0L
    private var anchored = false

    /** Arrival of the session's first message with a tick. */
    private var firstAt: Long? = null

    private val held = ArrayList<QcLogRaw>()
    private var holding = true

    /** Takes a batch in arrival order; returns what is ready to be ingested (none while holding). */
    fun signals(batch: List<QcLogRaw>): List<QcLogRaw> {
        if (batch.isEmpty()) return batch
        if (anchored) return placed(batch)
        val ticked = batch.filter { it.tick != null }
        val first = firstAt ?: ticked.minOfOrNull { it.at }?.also { firstAt = it }
        val live = ticked.filter { it.code == SdmRaw.CLOCK || (first != null && it.at - first >= LIVE_AFTER_MS) }
        if (live.isNotEmpty()) {
            anchor(live.first())
            anchor(live.minBy { lag(it) })
            val all = ArrayList(held).apply { addAll(batch) }
            held.clear()
            holding = false
            return placed(all)
        }
        if (holding && first != null) {
            held += batch
            return emptyList()
        }
        return batch
    }

    /** A reading at [at]: ends the first hold after [HOLD_MS], times as they came. */
    fun reading(at: Long): List<QcLogRaw> {
        val first = firstAt ?: return emptyList()
        if (!holding || at - first < HOLD_MS) return emptyList()
        holding = false
        return rest()
    }

    /** What is still held, at the session's end: no live message came, so as it came. */
    fun rest(): List<QcLogRaw> {
        if (held.isEmpty()) return emptyList()
        val all = ArrayList(held)
        held.clear()
        return all
    }

    private fun placed(batch: List<QcLogRaw>): List<QcLogRaw> {
        val ticked = batch.filter { it.tick != null }
        if (ticked.isEmpty()) return batch
        val best = ticked.minBy { lag(it) }
        val least = lag(best)
        // A batch with a message on time resets the clock to it, following the modem clock's drift. One whose every
        // message lags past MAX_BACK_MS is no old one: the modem restarted and its clock with it.
        if (least < LATE_MS || least > MAX_BACK_MS) anchor(best)
        var moved = false
        val out = batch.map { raw ->
            val lag = if (raw.tick != null) lag(raw) else 0L
            if (lag in LATE_MS..MAX_BACK_MS) {
                moved = true
                QcLogRaw(raw.number, raw.at - lag, raw.sim, raw.code, raw.payload, raw.tick)
            } else {
                raw
            }
        }
        // The modem hands its store over by kind, not in time order.
        return if (moved) out.sortedBy { it.at } else out
    }

    private fun anchor(raw: QcLogRaw) {
        anchorAt = raw.at
        anchorTick = raw.tick ?: return
        anchored = true
    }

    /** How much later [raw] arrived than its tick says, ms; the tick difference is taken modulo 2³² (signed). */
    private fun lag(raw: QcLogRaw): Long = raw.at - anchorAt - Math.round((raw.tick!! - anchorTick).toInt() * 1000.0 / TICKS_A_SECOND)

    companion object {
        const val TICKS_A_SECOND = 32_768L

        /** Live messages arrive within 0.5 s of their tick (Exynos 5123, Exynos 5400 logs); more is a kept one. */
        const val LATE_MS = 1_000L

        /** Kept messages seen up to 3.5 h old; past this the tick is taken as a restarted clock. */
        const val MAX_BACK_MS = 12 * 3_600_000L

        /** The hand-over arrives within milliseconds; a message this much later came after it. */
        const val LIVE_AFTER_MS = 1_000L

        /** Longest wait for a live message at the session's start: an idle phone reads MIB and SIB1 every ~3.2 s. */
        const val HOLD_MS = 5_000L
    }
}
