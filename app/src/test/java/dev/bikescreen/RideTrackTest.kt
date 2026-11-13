package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideTrackTest {
    @Test fun launchTimes() {
        val t = RideTrack()
        // 0 -> 100 km/h at 10 km/h per second
        for (s in 0..10) t.speed(s * 10, s * 1000L)
        assertEquals(6.0, t.best060!!, 0.01)
        assertEquals(10.0, t.best0100!!, 0.01)
    }

    @Test fun liftingOffCancelsLaunch() {
        val t = RideTrack()
        listOf(0, 20, 40, 30, 50, 70).forEachIndexed { i, k -> t.speed(k, i * 1000L) }
        assertNull(t.best060)
    }

    @Test fun cornersAndHardest() {
        val t = RideTrack()
        listOf(0f, -20f, -32f, -10f, 2f, 18f, 25f, 3f, 10f, 0f).forEach { t.lean(it) }
        assertEquals(1, t.cornersLeft); assertEquals(1, t.cornersRight); assertEquals(32, t.hardestCornerDeg)
    }

    @Test fun climbIgnoresWobble() {
        val t = RideTrack()
        var lat = 12.0
        // wobbles 3 m then climbs 30 m in 6 m steps
        listOf(100.0, 103.0, 100.0, 106.0, 112.0, 118.0, 124.0, 130.0).forEach { a -> lat += 0.001; t.location(lat, 77.0, a, 5f, 30) }
        assertEquals(30.0, t.climb, 0.1)
        assertTrue(t.gpsMeters > 700)
    }

    @Test fun nightAndDay() {
        // Mumbai: 12:00 IST (06:30 UTC) is day, 00:00 IST is night
        val noon = java.time.Instant.parse("2026-06-21T06:30:00Z").toEpochMilli()
        val midnight = java.time.Instant.parse("2026-06-20T18:30:00Z").toEpochMilli()
        assertTrue(RideTrack.sunAltitude(19.07, 72.88, noon) > 60)
        assertTrue(RideTrack.sunAltitude(19.07, 72.88, midnight) < -30)
    }
}
