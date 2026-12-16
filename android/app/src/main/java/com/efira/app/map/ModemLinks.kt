package com.efira.app.map

import com.efira.app.EfiraApp
import com.efira.app.modem.ModemState
import com.efira.app.modem.ResolvedCell
import com.efira.app.modem.ResolvedSim
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

/** Map lines (MapEngine.setModemLinks) from the phone to the sites in the imported cell files that name its cells. */
object ModemLinks {
    const val SERVING = 0
    const val CARRIER = 1
    const val NEIGHBOUR = 2

    private class Target(val lat: Double, val lon: Double, val color: String)

    /**
     * SIMs of [state] whose lines are drawn: those in [slots] (the first read SIM if none of them is, as the modem page
     * picks), or all if [slots] is null. Other SIMs' lines would get mixed in.
     */
    fun shownSims(state: ModemState, slots: List<Int>?): List<ResolvedSim> =
        if (slots == null) state.sims else state.sims.filter { it.sim.slot in slots }.ifEmpty { state.sims.take(1) }

    fun build(state: ModemState?, slots: List<Int>? = null): String {
        val from = state?.location ?: return MapEngine.EMPTY
        // One line per site, of its closest tie: serving cell, then carrier, then neighbour.
        val kinds = LinkedHashMap<String, Int>()
        val places = HashMap<String, Target>()
        // Guessed names draw no line (except the serving cell's): it could point at a site the phone doesn't hear.
        fun add(cell: ResolvedCell?, kind: Int) {
            val file = cell?.file ?: return
            if (kind != SERVING && file.ambiguous) return
            val key = "${file.fileId}:${file.siteIndex}"
            val known = kinds[key]
            if (known == null || kind < known) kinds[key] = kind
            places[key] = Target(file.site.lat, file.site.lon, FileSites.colorHex(file.site.operator))
        }
        for (sim in shownSims(state, slots)) {
            add(sim.primary, SERVING)
            for (cell in sim.secondary) add(cell, CARRIER)
            for (cell in sim.neighbours) add(cell, NEIGHBOUR)
        }
        if (kinds.isEmpty()) return MapEngine.EMPTY
        val out = StringBuilder(kinds.size * 160 + 64)
        out.append("""{"type":"FeatureCollection","features":[""")
        var first = true
        // Neighbours first, the serving cell's line last, so it is on top where lines cross.
        for ((key, kind) in kinds.entries.sortedByDescending { it.value }) {
            val target = places.getValue(key)
            if (!first) out.append(',')
            first = false
            out.append("""{"type":"Feature","geometry":{"type":"LineString","coordinates":[[""")
            out.append(from.lon).append(',').append(from.lat).append("],[").append(target.lon).append(',').append(target.lat)
            out.append("""]]},"properties":{"c":"""").append(target.color).append("""","k":""").append(kind).append("}}")
        }
        out.append("]}")
        return out.toString()
    }

    /**
     * Draws the phone's dot and its lines on [engine] until cancelled, for the moment the modem page shows: live, or
     * held (a log, the lock). [lines]: draw the lines, else only the dot. [slots]: SIMs whose tracks the map draws
     * (ModemMapHost.slots); only their lines are drawn; null: all. Readings (four a second with root) go straight to
     * the map, not through screen state, which would recompose the whole screen each time.
     */
    suspend fun follow(engine: MapEngine, services: EfiraApp.Services, lines: Boolean, slots: Flow<List<Int>?> = flowOf(null)) {
        var shownLinks: String? = null
        var shownLat = Double.NaN
        var shownLon = Double.NaN
        val player = services.modemPlayer
        // Each state, flagged if it is a held moment (log, lock) rather than live.
        val shown = combine(services.modem.state, player.cursor, player.frame) { live, cursor, frame ->
            if (cursor == null || frame == null) live to false else frame.state to true
        }
        combine(shown, slots) { moment, picked -> moment to picked }.collect { (moment, picked) ->
            val (state, held) = moment
            val links = if (lines) build(state, picked) else MapEngine.EMPTY
            if (links != shownLinks) {
                shownLinks = links
                engine.setModemLinks(links)
            }
            // Lines start at the phone, whose dot is drawn whether or not the camera follows it. Compared by value:
            // every reading brings a new object for the same place.
            val place = state.location
            if (place != null && (place.lat != shownLat || place.lon != shownLon)) {
                shownLat = place.lat
                shownLon = place.lon
                engine.setMyLocation(place.lat, place.lon)
            } else if (place == null && held && !shownLat.isNaN()) {
                // A log moment before its first fix: no position yet, rather than the current one.
                shownLat = Double.NaN
                shownLon = Double.NaN
                engine.setMyLocation(null, null)
            }
        }
    }
}
