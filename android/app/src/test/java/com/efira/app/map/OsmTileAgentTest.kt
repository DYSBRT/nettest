package com.efira.app.map

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OsmTileAgentTest {
    /** What reaches the network, as the client's interceptors leave it; no request goes out. */
    private fun agentsFor(vararg urls: String): List<String?> {
        val seen = mutableListOf<String?>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", "Default/1").build()) }
            .addInterceptor(OsmTileAgent("Efira-Plus/1 (Android 37)"))
            .addInterceptor { chain ->
                seen += chain.request().header("User-Agent")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body("".toResponseBody()).build()
            }
            .build()
        for (url in urls) client.newCall(Request.Builder().url(url).build()).execute().close()
        return seen
    }

    @Test
    fun osmTilesGetTheBuildsAgent() {
        assertEquals(
            listOf("Efira-Plus/1 (Android 37)", "Efira-Plus/1 (Android 37)"),
            agentsFor("https://tile.openstreetmap.org/13/4790/2761.png", "https://a.tile.openstreetmap.org/1/0/0.png"),
        )
    }

    @Test
    fun otherHostsKeepTheirs() {
        assertEquals(
            listOf("Default/1", "Default/1", "Default/1"),
            agentsFor(
                "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/1/0/0",
                "https://a.tile.opentopomap.org/1/0/0.png",
                "https://tiles.openfreemap.org/styles/dark",
            ),
        )
    }

    @Test
    fun hostMatch() {
        assertTrue(OsmTileAgent.isOsmTiles("tile.openstreetmap.org"))
        assertTrue(OsmTileAgent.isOsmTiles("b.tile.openstreetmap.org"))
        assertFalse(OsmTileAgent.isOsmTiles("tile.openstreetmap.org.example.com"))
        assertFalse(OsmTileAgent.isOsmTiles("opentile.openstreetmap.org.evil"))
        assertFalse(OsmTileAgent.isOsmTiles("www.openstreetmap.org"))
    }
}
