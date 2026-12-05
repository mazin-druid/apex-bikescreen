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

    private fun ride(t: RideTrack, alts: List<Double>) { var lat = 12.0; alts.forEach { a -> lat += 0.001; t.location(lat, 77.0, a, 5f, 30) } }

    @Test fun flatRoadWobbleIsNoClimb() {
        val t = RideTrack()
        ride(t, List(40) { if (it % 2 == 0) 100.0 else 108.0 }) // GPS height jumping 8 m every fix
        assertEquals(0.0, t.climb, 0.1); assertEquals(0.0, t.descent, 0.1)
        assertTrue(t.gpsMeters > 4000)
    }

    @Test fun climbThenDescend() {
        val t = RideTrack()
        ride(t, List(21) { 100.0 + it * 5 } + List(15) { 200.0 } + List(21) { 200.0 - it * 5 } + List(15) { 100.0 })
        assertTrue("climb ${t.climb}", t.climb in 92.0..100.0)
        assertTrue("descent ${t.descent}", t.descent in 92.0..100.0)
        assertEquals(200.0, t.maxAlt!!, 1.0)
        assertTrue(t.points.all { it.alt != null })
    }

    @Test fun stopsCountOnlyBetweenMoving() {
        val t = RideTrack()
        // wait 10 s, ride, a 2 s dip (not a stop), ride, 20 s at a light, ride, then stand 30 s at the end
        val kmh = List(10) { 0 } + List(10) { 40 } + List(2) { 0 } + List(10) { 40 } + List(20) { 0 } + List(10) { 40 } + List(30) { 0 }
        kmh.forEachIndexed { i, k -> t.speed(k, i * 1000L) }
        assertEquals(1, t.stops); assertEquals(20_000L, t.stoppedMs)
    }

    @Test fun harshMomentsArePinned() {
        val t = RideTrack()
        t.harsh(true) // no fix yet: nothing to pin
        t.location(12.0, 77.0, null, 5f, 30)
        t.harsh(true); t.harsh(false)
        assertEquals(listOf(RideTrack.Mark(12.0, 77.0, true), RideTrack.Mark(12.0, 77.0, false)), t.marks)
    }

    @Test fun nightAndDay() {
        // Mumbai: 12:00 IST (06:30 UTC) is day, 00:00 IST is night
        val noon = java.time.Instant.parse("2026-06-21T06:30:00Z").toEpochMilli()
        val midnight = java.time.Instant.parse("2026-06-20T18:30:00Z").toEpochMilli()
        assertTrue(RideTrack.sunAltitude(19.07, 72.88, noon) > 60)
        assertTrue(RideTrack.sunAltitude(19.07, 72.88, midnight) < -30)
    }
}

class PersonalBestsTest {
    private fun ride(start: Long, top: Int = 80, lean: Int = 20, km: Double = 10.0, b60: Double? = null, climb: Int = 0) =
        RideLog.Ride(start, 30, top, 90, lean, lean, 0, km = km, best060 = b60, climb = climb)

    @org.junit.Test fun firstRideHasNoBests() = org.junit.Assert.assertEquals(emptyList<String>(), RideLog.bests(ride(1), listOf(ride(1))))

    @org.junit.Test fun beatsOnlyEarlierRides() {
        val old = listOf(ride(1, top = 100, lean = 30, km = 20.0, b60 = 6.0), ride(2, top = 90, climb = 40))
        val now = ride(3, top = 101, lean = 30, km = 25.0, b60 = 5.5, climb = 60)
        val later = ride(4, top = 150) // a later ride doesn't take this one's best away
        org.junit.Assert.assertEquals(listOf("Top speed 101 km/h", "0–60 in 5.5 s", "Longest ride 25.0 km", "Most climbing 60 m"),
            RideLog.bests(now, old + now + later).map { it.replace(',', '.') })
    }

    @org.junit.Test fun fuel() = org.junit.Assert.assertTrue(RideLog.fuelText(40.0, 40.0, 105.0).replace(',', '.').startsWith("1.0 L"))
}

class EveryoneStatsTest {
    @org.junit.Test fun fastestKmAndCrawl() {
        val t = RideTrack()
        // 2 min crawling at 10 km/h, then 36 km/h (10 m/s) for 3 min
        (0 until 120).forEach { t.speed(10, it * 1000L) }
        (120 until 300).forEach { t.speed(36, it * 1000L) }
        org.junit.Assert.assertEquals(100.0, t.best1kmS!!, 1.0)
        org.junit.Assert.assertEquals(119_000L, t.crawlMs)
    }

    private fun trip(start: Long, elapsed: Int, km: Double = 12.0, endLat: Double = 12.10) =
        RideLog.Ride(start, 20, 60, 90, 0, 0, 0, km = km, lat = 12.0, lon = 77.0, endLat = endLat, endLon = 77.1, elapsedS = elapsed)

    @org.junit.Test fun usualTrip() {
        val earlier = listOf(trip(1, 1500), trip(2, 1440), trip(3, 1620), trip(4, 1000, km = 30.0), trip(5, 900, endLat = 12.5))
        val today = trip(10, 1200)
        // only the three matching trips count (other length, other end don't): median 1500 s
        org.junit.Assert.assertEquals(1500 to 3, RideLog.usualTrip(today, earlier + today))
        org.junit.Assert.assertNull(RideLog.usualTrip(today, listOf(trip(1, 1500), today)))
    }

    @org.junit.Test fun streak() {
        val day = 86_400_000L
        val now = 100 * day + day / 2
        org.junit.Assert.assertEquals(3, RideLog.streakDays(listOf(now - day, now - 2 * day, now - 3 * day, now - 5 * day), now))
        org.junit.Assert.assertEquals(0, RideLog.streakDays(listOf(now - 2 * day), now))
    }
}
