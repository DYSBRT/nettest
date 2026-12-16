package com.efira.app.modem.qc

import android.content.Context
import kotlin.math.floor

/**
 * An LTE phone's DL 1024-QAM processing limit (TS 36.306 4.3.5.31, RF-Parameters-v1570): once a carrier runs
 * 1024-QAM, [scale] × the layers on 1024-QAM plus the layers of the other carriers must stay within [layers]
 * (36.331: scaling factor 1, 1.2 or 1.25; weighted layers 10 + 2 × the value sent).
 */
data class Qam1024Limit(val scale: Double, val layers: Int) {
    /**
     * The most a combination gains from 1024-QAM within the limit: [lteLayers] its DL layers on LTE, [carriers] the
     * carriers that could switch, each as (layers, gain over 256-QAM). 0/1 knapsack over layers.
     */
    fun gain(lteLayers: Int, carriers: List<Pair<Int, Double>>): Double {
        // α·W + (L − W) ≤ y: W layers on 1024-QAM add (α − 1)·W to the L layers.
        val room = layers - lteLayers
        if (room < 0) return 0.0
        val total = carriers.sumOf { it.first }
        val most = if (scale <= 1.0) total else minOf(total, floor(room / (scale - 1.0) + 1e-9).toInt())
        val best = DoubleArray(most + 1)
        for ((weight, value) in carriers) {
            for (cap in most downTo weight) best[cap] = maxOf(best[cap], best[cap - weight] + value)
        }
        return best[most]
    }
}

/** Which carriers peak rates count at 1024-QAM ([ComboRate.dlMbps]). */
enum class Qam1024Use(val id: String) {
    /** As far as the phone can process: LTE within [Qam1024Limit], NR with its 1024-QAM scaling factor. */
    LIMIT("limit"),

    /** Every carrier of a band the phone marks for 1024-QAM. */
    ALL("all"),

    /** None: 256-QAM everywhere, as on networks that never configure 1024-QAM. */
    NONE("none"),
}

/** The choice for peak rates, stored on the phone and shared by every list, as [TddFrames]. */
object Qam1024 {
    @Volatile
    var use: Qam1024Use = Qam1024Use.LIMIT
        internal set

    fun load(context: Context) {
        val id = prefs(context).getString(KEY, null)
        use = Qam1024Use.entries.firstOrNull { it.id == id } ?: Qam1024Use.LIMIT
    }

    fun choose(context: Context, choice: Qam1024Use) {
        use = choice
        prefs(context).edit().apply { if (choice == Qam1024Use.LIMIT) remove(KEY) else putString(KEY, choice.id) }.apply()
    }

    private const val KEY = "use"

    private fun prefs(context: Context) = context.getSharedPreferences("qam1024", Context.MODE_PRIVATE)
}
