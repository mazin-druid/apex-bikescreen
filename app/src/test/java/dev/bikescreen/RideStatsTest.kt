package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RideStatsTest {
    /** Feed one speed per second. */
    private fun ride(stats: RideStats, vararg kmh: Int, startS: Int = 0): List<RideStats.Event> =
        kmh.mapIndexed { i, v -> stats.update(v, (startS + i) * 1000L) }

    @Test fun gentleRampIsSmooth() {
        val s = RideStats()
        val events = ride(s, 0, 5, 10, 15, 20, 25, 30, 35, 40) // 5 km/h per second
        assertTrue(events.none { it == RideStats.Event.HARSH_ACCEL || it == RideStats.Event.HARSH_BRAKE })
        assertEquals(100, s.smooth)
        assertEquals(40, s.topKmh)
    }

    @Test fun harshAccelerationCostsPointsAndResetsStreak() {
        val s = RideStats()
        ride(s, 10, 12, 14)
        val e = s.update(44, 3000) // +32 km/h over the last 2 s (16 km/h per second)
        assertEquals(RideStats.Event.HARSH_ACCEL, e)
        assertEquals(95, s.smooth)
        assertEquals(0L, s.streakMs)
        assertEquals(1, s.harshEvents)
    }

    @Test fun harshBrakingIsCaught() {
        val s = RideStats()
        ride(s, 50, 50)
        assertEquals(RideStats.Event.HARSH_BRAKE, s.update(10, 2000)) // -40 km/h over 2 s
    }

    @Test fun stoppingAndMovingOffAreEvents() {
        val s = RideStats()
        ride(s, 20, 15, 10, 6)
        assertEquals(RideStats.Event.STOPPED, s.update(2, 4000))
        assertEquals(RideStats.Event.MOVING, s.update(7, 5000))
    }

    @Test fun smoothRidingEarnsPointsBack() {
        val s = RideStats()
        ride(s, 30, 30)
        s.update(65, 2000) // +35 over 2 s: harsh → 95
        // 31 more seconds of steady riding → +1
        for (t in 3..33) s.update(65, t * 1000L)
        assertEquals(96, s.smooth)
    }

    @Test fun aLongGapIsNotAcceleration() {
        val s = RideStats()
        s.update(0, 0)
        assertEquals(RideStats.Event.MOVING, s.update(60, 30_000)) // data gap, not a launch
        assertEquals(100, s.smooth)
    }

    @Test fun superbikeToleratesHarderLaunchesThanA125() {
        val small = RideStats(RideProfile.SMALL.harshAccel, RideProfile.SMALL.harshBrake)
        val sport = RideStats(RideProfile.SUPERBIKE.harshAccel, RideProfile.SUPERBIKE.harshBrake)
        small.update(20, 0); sport.update(20, 0)
        // +15 km/h in one second: harsh on a 125, normal on a superbike
        assertEquals(RideStats.Event.HARSH_ACCEL, small.update(35, 1000))
        assertEquals(RideStats.Event.NONE, sport.update(35, 1000))
    }

    @Test fun profilesCycleAndParse() {
        assertEquals(RideProfile.STREET, RideProfile.SMALL.next())
        assertEquals(RideProfile.SMALL, RideProfile.SUPERBIKE.next())
        assertEquals(RideProfile.STREET, RideProfile.of("nonsense"))
        assertEquals(RideProfile.SUPERBIKE, RideProfile.of("SUPERBIKE"))
    }

    @Test fun maxLeanOnlyCountsWhileMoving() {
        val s = RideStats()
        s.update(0, 0); s.lean(-12f) // side stand: ignored
        assertEquals(0, s.maxLeanLeft)
        s.update(40, 1000)
        s.lean(-31.6f); s.lean(-20f); s.lean(25f)
        assertEquals(32, s.maxLeanLeft)
        assertEquals(25, s.maxLeanRight)
    }

    @Test fun topSpeedIsJustRecorded() {
        val s = RideStats()
        ride(s, 20, 25, 30, 33, 30, 25)
        assertEquals(33, s.topKmh)
        assertEquals(100, s.smooth) // going faster earns nothing
    }

    /** Braking hard into a stop must still end the ride (it used to be swallowed as just "harsh"). */
    @Test fun hardStopStillStops() {
        val r = RideStats()
        var t = 0L
        repeat(70) { r.update(40, t); t += 1000 } // 40 → 0 in a second: clearly hard braking
        assertEquals(RideStats.Event.STOPPED, r.update(0, t))
        assertEquals(1, r.harshEvents)
    }
}
