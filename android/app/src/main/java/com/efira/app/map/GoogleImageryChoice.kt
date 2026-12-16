package com.efira.app.map

/**
 * Google's imagery ([GoogleImagery]) comes through efira.app/tiles/. Without the tiles secret (-PtilesViaEfira=true and
 * efira.tilesSecret in local.properties) the base map is not offered.
 */
internal val googleImagery: GoogleImagery = EfiraGoogleImagery
