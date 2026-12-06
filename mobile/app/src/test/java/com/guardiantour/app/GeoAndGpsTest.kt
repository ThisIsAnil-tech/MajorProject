package com.guardiantour.app

import com.guardiantour.app.detection.GpsAnalyzer
import com.guardiantour.app.detection.GpsAnalyzer.Fix
import com.guardiantour.app.geo.Geo
import com.guardiantour.app.geo.Polygon
import com.guardiantour.app.geo.Zone
import com.guardiantour.app.geo.ZoneRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GeoAndGpsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val square = listOf(listOf(77.60, 12.90), listOf(77.70, 12.90), listOf(77.70, 13.00), listOf(77.60, 13.00), listOf(77.60, 12.90))
    private val hole = listOf(listOf(77.64, 12.94), listOf(77.66, 12.94), listOf(77.66, 12.96), listOf(77.64, 12.96), listOf(77.64, 12.94))

    @Test fun haversineKnownDistances() {
        // 1 degree of latitude ~ 111.2 km
        assertEquals(111_195.0, Geo.haversineM(0.0, 0.0, 1.0, 0.0), 50.0)
        // Bengaluru MG Road -> Indiranagar ~ 3.9 km (sanity range)
        val d = Geo.haversineM(12.9756, 77.6067, 12.9784, 77.6408)
        assertTrue("got $d", d in 3500.0..4000.0)
        assertEquals(0.0, Geo.haversineM(12.9, 77.6, 12.9, 77.6), 1e-6)
    }

    @Test fun pointInPolygonWithHole() {
        assertTrue(Geo.inPolygon(12.92, 77.62, listOf(square, hole)))
        assertFalse(Geo.inPolygon(12.95, 77.65, listOf(square, hole))) // in the hole
        assertFalse(Geo.inPolygon(13.10, 77.65, listOf(square)))
    }

    @Test fun zoneCachePersistsAndPicksHighestRisk() {
        val repo = ZoneRepository(tmp.root)
        repo.replace(listOf(
            Zone("a", "Forest", Polygon(coordinates = listOf(square)), minRisk = 60),
            Zone("b", "Cliff", Polygon(coordinates = listOf(hole)), minRisk = 90),
            Zone("c", "Closed", Polygon(coordinates = listOf(square)), minRisk = 99, active = false),
        ))
        val reloaded = ZoneRepository(tmp.root) // as after an app restart, offline
        assertEquals("Cliff", reloaded.zoneAt(12.95, 77.65)!!.name)
        assertEquals("Forest", reloaded.zoneAt(12.92, 77.62)!!.name)
        assertNull(reloaded.zoneAt(20.0, 70.0))
    }

    private fun still(i: Int) = Fix(12.95 + (i % 2) * 0.00005, 77.65, 10f) // ~5 m jitter

    @Test fun stoppageInZoneTriggersAfterLimit() {
        val g = GpsAnalyzer(dMinM = 25.0, nLimit = 20)
        var fired = -1
        for (i in 0..25) if (g.onFix(still(i), inHighRiskZone = true)) { fired = i; break }
        assertEquals(20, fired) // first fix only sets the reference
    }

    @Test fun noAlertOutsideZones() {
        val g = GpsAnalyzer(nLimit = 5)
        repeat(50) { assertFalse(g.onFix(still(it), inHighRiskZone = false)) }
    }

    @Test fun movementResetsCounter() {
        val g = GpsAnalyzer(nLimit = 5)
        repeat(4) { g.onFix(still(it), true) }
        assertEquals(3, g.count)
        g.onFix(Fix(12.96, 77.65, 10f), true) // ~1.1 km away
        assertEquals(0, g.count)
    }

    @Test fun inaccurateFixesIgnored() {
        val g = GpsAnalyzer(nLimit = 3)
        g.onFix(still(0), true); g.onFix(still(1), true)
        assertEquals(1, g.count)
        assertFalse(g.onFix(Fix(12.95, 77.65, 500f), true)) // indoor / bad fix
        assertEquals(1, g.count)
    }

    @Test fun counterRestartsAfterAlert() {
        val g = GpsAnalyzer(nLimit = 2)
        g.onFix(still(0), true); g.onFix(still(1), true)
        assertTrue(g.onFix(still(2), true))
        assertFalse(g.onFix(still(3), true))
        assertTrue(g.onFix(still(4), true))
    }
}

class GatewayFilterTest {
    @org.junit.Test fun onlySosMessagesAreForwarded() {
        val sos = "GT1;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;12.93456;77.69123;8;S;91;62;1765000000;UDSpt7McED9pYgVu"
        org.junit.Assert.assertEquals(sos, com.guardiantour.app.gateway.GatewayFilter.extractSos("  $sos\n"))
        org.junit.Assert.assertNull(com.guardiantour.app.gateway.GatewayFilter.extractSos("Your OTP is 123456"))
        org.junit.Assert.assertNull(com.guardiantour.app.gateway.GatewayFilter.extractSos("GT1 hello"))
    }
}
