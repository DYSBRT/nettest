package com.efira.app.modem

import android.content.Context

/**
 * LTE and NR channels this phone has seen, per network (MCC + MNC), kept across runs. A radio that locks bands only by
 * listing their channels (MediaTek's radio interface) can then lock a band none of whose cells is in sight right now.
 * A cell that names no network (neighbours, secondary carriers) counts for the network of the SIM that measured it.
 */
class SeenChannels(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** "26201.LTE" → channels, oldest first. */
    @Volatile
    private var known: Map<String, List<Int>> = prefs.all.mapNotNull { (key, value) ->
        (value as? String)?.split(',')?.mapNotNull { it.toIntOrNull() }?.let { key to it }
    }.toMap()

    /** Channels of [rat] seen on [plmn] ("26201"), oldest first. */
    fun of(plmn: String, rat: Rat): List<Int> = known[key(plmn, rat)].orEmpty()

    /** Adds the channels of every SIM's cells. */
    fun add(sims: Collection<SimRadio>) {
        for (sim in sims) {
            val primary = sim.primary
            add(sim.cells, primary?.let { plmnOf(it) })
        }
    }

    /** Adds [cells]' channels; [network] stands for cells that name none. */
    fun add(cells: Collection<RadioCell>, network: String?) {
        val found = cells.mapNotNull { cell ->
            val channel = cell.arfcn ?: return@mapNotNull null
            if (cell.rat != Rat.LTE && cell.rat != Rat.NR) return@mapNotNull null
            val plmn = plmnOf(cell) ?: network ?: return@mapNotNull null
            key(plmn, cell.rat) to channel
        }.filter { (key, channel) -> channel !in known[key].orEmpty() }
        if (found.isEmpty()) return
        synchronized(this) {
            val next = known.toMutableMap()
            for ((key, channel) in found) next[key] = (next[key].orEmpty() + channel).distinct().takeLast(MOST)
            if (next == known) return
            val changed = next.filter { (key, list) -> known[key] != list }
            known = next
            prefs.edit().apply { for ((key, list) in changed) putString(key, list.joinToString(",")) }.apply()
        }
    }

    companion object {
        private const val PREFS = "seen_channels"

        /** Channels kept per network and RAT; the oldest go first. */
        private const val MOST = 32

        private fun key(plmn: String, rat: Rat) = "$plmn.${rat.name}"

        /** "26201" from a cell's MCC and MNC; null when it names no network. */
        fun plmnOf(cell: RadioCell): String? {
            val mcc = cell.mcc?.takeIf { it.length == 3 && it.all(Char::isDigit) } ?: return null
            val mnc = cell.mnc?.takeIf { it.length in 2..3 && it.all(Char::isDigit) } ?: return null
            return mcc + mnc
        }
    }
}
