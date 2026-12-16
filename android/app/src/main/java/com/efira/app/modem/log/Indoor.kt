package com.efira.app.modem.log

import com.efira.app.modem.Sample

/**
 * A step of an indoor floor-plan walk: the plan, a pinned position on it, an undone pin, or the walk's end. There is
 * no GPS indoors: every reading between two pins is placed from the pins' positions and times ([IndoorWalk.dots]). Pins
 * are in the plan image's own pixels, and the log keeps the image ([Plan.image]), so a log shows its walks wherever it
 * is opened.
 */
sealed class IndoorStep {
    /**
     * A floor plan: the image ([image], PNG or JPEG, [width] × [height] px) and the [name] it was picked by; [route]:
     * the route walked on it, if any. Written once per plan in a log ([id]: the image's own number), before its first
     * pin; a plan with no pins yet counts as a walk too.
     */
    class Plan(val id: Long, val name: String, val width: Int, val height: Int, val image: ByteArray, val route: String? = null) : IndoorStep()

    /** A pinned position [x], [y] on plan [plan] (image px); [point]: the route point (from 0), −1 for none. */
    class Pin(val plan: Long, val x: Float, val y: Float, val point: Int = -1) : IndoorStep()

    /** Undoes the walk's pin [index] (from 0, numbered as on the plan, undone pins excluded). */
    class Unpin(val index: Int) : IndoorStep()

    /** The walk ended: readings after its last pin are on no plan; the next pin begins another walk. */
    object End : IndoorStep()
}

/** An [IndoorStep] as the log keeps it. Older apps skip these (unknown kind). */
class IndoorRecord(override val at: Long, val step: IndoorStep) : LogRecord()

/** A pin of a walk: where on the plan, and when. */
class IndoorPin(val at: Long, val x: Float, val y: Float, val point: Int)

/**
 * One walk on one plan: its current pins (undone ones removed), from [startAt] (plan set or first pin) to [endAt] (its
 * end, another plan or another walk; null while ongoing).
 */
class IndoorWalk(val plan: IndoorStep.Plan, val pins: List<IndoorPin>, val startAt: Long, val endAt: Long?) {
    /** True if [at] falls within the walk. */
    fun covers(at: Long): Boolean = at >= startAt && (endAt == null || at < endAt)

    /**
     * Places every reading between two pins on the straight line between them, at the fraction of the time between the
     * pins when it came (by time, not evenly spaced, so a stop on the way doesn't stretch the next leg). Readings after
     * the last pin have no place yet.
     */
    fun dots(samples: List<Sample>, colorOf: (Sample) -> Int): List<IndoorDot> {
        if (pins.size < 2 || samples.isEmpty()) return emptyList()
        val out = ArrayList<IndoorDot>()
        var index = firstAtOrAfter(samples, pins.first().at)
        for (leg in 0 until pins.size - 1) {
            val from = pins[leg]
            val to = pins[leg + 1]
            val span = (to.at - from.at).toDouble()
            while (index < samples.size && samples[index].at < to.at) {
                val sample = samples[index++]
                if (sample.at < from.at) continue
                val share = if (span > 0) ((sample.at - from.at) / span).toFloat() else 0f
                out += IndoorDot(from.x + (to.x - from.x) * share, from.y + (to.y - from.y) * share, sample.at, colorOf(sample), sample.cellId)
            }
        }
        return out
    }

    /** Where the phone was at [at], between the surrounding pins; null before the first pin or after the last. */
    fun placeAt(at: Long): Pair<Float, Float>? {
        if (pins.isEmpty() || at < pins.first().at || at > pins.last().at) return null
        for (leg in 0 until pins.size - 1) {
            val from = pins[leg]
            val to = pins[leg + 1]
            if (at > to.at) continue
            val span = (to.at - from.at).toFloat()
            val share = if (span > 0) (at - from.at) / span else 0f
            return from.x + (to.x - from.x) * share to from.y + (to.y - from.y) * share
        }
        return pins.last().let { it.x to it.y }
    }

    private fun firstAtOrAfter(samples: List<Sample>, at: Long): Int {
        var low = 0
        var high = samples.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (samples[middle].at < at) low = middle + 1 else high = middle
        }
        return low
    }

    companion object {
        /** The walks of a session's steps, in order. */
        fun of(steps: List<Timed<IndoorStep>>): List<IndoorWalk> {
            val plans = HashMap<Long, IndoorStep.Plan>()
            val walks = ArrayList<IndoorWalk>()
            var plan: IndoorStep.Plan? = null
            var pins = ArrayList<IndoorPin>()
            var startAt = 0L
            fun close(at: Long?) {
                val shown = plan ?: return
                walks += IndoorWalk(shown, pins, startAt, at)
                plan = null
                pins = ArrayList()
            }
            fun begin(next: IndoorStep.Plan, at: Long) {
                plan = next
                pins = ArrayList()
                startAt = at
            }
            for (timed in steps) {
                val at = timed.at
                when (val step = timed.value) {
                    is IndoorStep.Plan -> {
                        plans[step.id] = step
                        // A new plan replaces one without pins; after a walk with pins, it ends that walk.
                        if (plan != null && pins.isNotEmpty()) close(at)
                        begin(step, at)
                    }
                    is IndoorStep.Pin -> {
                        val on = plans[step.plan] ?: continue
                        if (plan?.id != on.id) {
                            if (plan != null && pins.isNotEmpty()) close(at)
                            begin(on, at)
                        }
                        pins += IndoorPin(at, step.x, step.y, step.point)
                    }
                    is IndoorStep.Unpin -> if (step.index in pins.indices) pins.removeAt(step.index)
                    IndoorStep.End -> close(at)
                }
            }
            close(null)
            return walks
        }
    }
}

/** A reading placed on the plan: position ([x], [y] in plan px), time, colour and serving cell. */
class IndoorDot(val x: Float, val y: Float, val at: Long, val color: Int, val cell: Long?)
