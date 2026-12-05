package dev.bikescreen

/** One ride from Start to Stop: speed, lean and GPS in, a ride for the log out. Bike screen and Just this phone share it. */
class RideRecorder {
    var recording = false
        private set
    var start = 0L // the ride's id in the log
        private set
    var stats = RideStats()
        private set
    var track = RideTrack()
        private set

    /** Fresh stats for a bike's rules (also between rides, so the score starts clean). */
    fun reset(profile: RideProfile) { stats = RideStats(profile.harshAccel, profile.harshBrake) }

    fun begin(profile: RideProfile, now: Long = System.currentTimeMillis()) {
        recording = true
        reset(profile)
        track = RideTrack()
        start = now
    }

    /** Once a second while recording. */
    fun tick(kmh: Int, t: Long): RideStats.Event {
        track.speed(kmh, t)
        val e = stats.update(kmh, t)
        if (stats.lastHarsh != RideStats.Event.NONE) track.harsh(stats.lastHarsh == RideStats.Event.HARSH_BRAKE)
        return e
    }

    fun lean(deg: Float) {
        stats.lean(deg)
        if (recording) track.lean(deg)
    }

    fun location(lat: Double, lon: Double, alt: Double?, accuracy: Float, kmh: Int) {
        if (recording) track.location(lat, lon, alt, accuracy, kmh)
    }

    /** Stops; the ride to save, or null if it had under a minute of moving. */
    fun end(now: Long = System.currentTimeMillis()): Pair<RideLog.Ride, List<RideTrack.Pt>>? {
        if (!recording) return null
        recording = false
        val st = stats
        if (st.movingMs < 60_000) return null
        val tr = track
        return RideLog.Ride(start, (st.movingMs / 60_000L).toInt(), st.topKmh, st.smooth,
            st.maxLeanLeft, st.maxLeanRight, st.harshEvents,
            km = tr.meters / 1000.0, climb = tr.climb.toInt(), maxAlt = tr.maxAlt?.toInt(),
            cornersL = tr.cornersLeft, cornersR = tr.cornersRight, hardestCorner = tr.hardestCornerDeg,
            cornerLat = tr.hardestCorner?.lat, cornerLon = tr.hardestCorner?.lon,
            best060 = tr.best060, best0100 = tr.best0100, brake = tr.hardestBrake,
            nightPct = if (tr.movingMs > 0) (tr.nightMs * 100 / tr.movingMs).toInt() else 0,
            lat = tr.start?.lat, lon = tr.start?.lon,
            stops = tr.stops, stoppedS = (tr.stoppedMs / 1000).toInt(), descent = tr.descent.toInt(),
            marks = ArrayList(tr.marks), crawlS = (tr.crawlMs / 1000).toInt(), best1km = tr.best1kmS,
            endLat = tr.end?.lat, endLon = tr.end?.lon, elapsedS = ((now - start) / 1000).toInt()) to ArrayList(tr.points)
    }
}
