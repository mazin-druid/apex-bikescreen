package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RideRecorderTest {
    private fun ride(seconds: Int): Pair<RideLog.Ride, List<RideTrack.Pt>>? {
        val r = RideRecorder()
        r.begin(RideProfile.STREET, now = 1000L)
        for (s in 0..seconds) r.tick(30, s * 1000L)
        return r.end().also { assertFalse(r.recording) }
    }

    @Test fun aRideOverAMinuteIsKept() {
        val ride = ride(70)!!.first
        assertEquals(30, ride.topKmh)
        assertEquals(1000L, ride.start)
        assertEquals(1, ride.minutes)
    }

    @Test fun aShortRideIsDropped() = assertNull(ride(10))
}
