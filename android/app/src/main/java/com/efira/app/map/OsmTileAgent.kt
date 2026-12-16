package com.efira.app.map

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Sets [agent] as the User-Agent of requests to OpenStreetMap's own tile servers; requests to other hosts keep theirs.
 * Interceptors run in the order added: add it after one that sets the client's own agent.
 */
internal class OsmTileAgent(private val agent: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!isOsmTiles(request.url.host)) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("User-Agent", agent).build())
    }

    companion object {
        fun isOsmTiles(host: String): Boolean = host == OSM_TILES || host.endsWith(".$OSM_TILES")

        /** The OSM tile agent from [com.efira.app.ui.map.OSM_TILE_AGENT], or null to keep the clients' own. */
        val own: OsmTileAgent? = com.efira.app.ui.map.OSM_TILE_AGENT?.let(::OsmTileAgent)

        private const val OSM_TILES = "tile.openstreetmap.org"
    }
}
