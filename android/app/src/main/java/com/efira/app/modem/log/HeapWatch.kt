package com.efira.app.modem.log

/**
 * Tells whether the data the app still needs nearly fills its heap. Heap usage alone doesn't say: ART lets garbage pile
 * up to nearly the whole heap before collecting (a 4 h 45 min log: 58 MB live, heap up to 250 of 256 MB), and a check
 * that counts it splits such a log for nothing. So past the mark it collects garbage and looks again.
 */
internal class HeapWatch(
    private val max: Long = Runtime.getRuntime().maxMemory(),
    private val held: () -> Long = { Runtime.getRuntime().run { totalMemory() - freeMemory() } },
    private val collect: () -> Unit = { Runtime.getRuntime().gc() },
) {
    /**
     * How full the heap is, for display ("200 of 256 MB"), when the live data after a collection exceeds [FULL] of it;
     * null otherwise. Blocks for the collection if one runs (0.2–0.3 s on a Tensor G4).
     */
    fun full(): String? {
        val mark = (max * FULL).toLong()
        if (held() <= mark) return null
        collect()
        val needed = held()
        return if (needed > mark) "${needed / MB} of ${max / MB} MB" else null
    }

    private companion object {
        const val FULL = 0.75
        const val MB = 1024L * 1024
    }
}
