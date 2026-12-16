package com.efira.app.ui.map

/**
 * Whether OpenStreetMap's tiles and Esri's imagery keep their credits in sight all the time
 * ([com.efira.app.map.MapStyles.keptCredit]), as OSMF's tile policy and Esri's attribution rules ask: in the legend's
 * last line, or level with the info button where there is no legend; "Powered by Esri" is behind the info button.
 */
internal const val CREDITS_KEPT = true

/** The User-Agent of requests to OpenStreetMap's own tile servers, or null: the clients' own. */
internal val OSM_TILE_AGENT: String? = null
