package com.efira.app.widget

import com.efira.app.modem.LatLon
import org.junit.Assert.assertEquals
import org.junit.Test

/** The site widget's ways: from the phone to the site, and the phone's angle off the sector's axis. */
class SiteGeometryTest {
    private val kyiv = LatLon(50.4501, 30.5234)

    @Test
    fun bearingGoesClockwiseFromNorth() {
        assertEquals(0, SiteWidget.SiteView.bearing(kyiv, LatLon(50.46, 30.5234)))
        assertEquals(180, SiteWidget.SiteView.bearing(kyiv, LatLon(50.44, 30.5234)))
        assertEquals(90, SiteWidget.SiteView.bearing(kyiv, LatLon(50.4501, 30.54)))
        assertEquals(270, SiteWidget.SiteView.bearing(kyiv, LatLon(50.4501, 30.50)))
        // North-east: a little under 45° here, the meridians closing in.
        val northEast = SiteWidget.SiteView.bearing(kyiv, LatLon(50.4601, 30.5390))
        assert(northEast in 40..50) { "north-east was $northEast" }
    }

    @Test
    fun angleIsTheShorterWayRound() {
        assertEquals(0, SiteWidget.SiteView.angle(120, 120))
        assertEquals(15, SiteWidget.SiteView.angle(240, 225))
        assertEquals(15, SiteWidget.SiteView.angle(225, 240))
        assertEquals(20, SiteWidget.SiteView.angle(350, 10))
        assertEquals(20, SiteWidget.SiteView.angle(10, 350))
        assertEquals(180, SiteWidget.SiteView.angle(0, 180))
    }
}
