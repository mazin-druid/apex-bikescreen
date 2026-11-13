package dev.bikescreen

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * BIKE phone: everything a ride report needs beyond the smoothness score: the route (bike phone's GPS),
 * distance, climb, corners, launch times, hardest stop and time after dark. Pure Kotlin, unit-tested.
 */
class RideTrack {
    data class Pt(val lat: Double, val lon: Double, val kmh: Int)

    val points = ArrayList<Pt>()
    var gpsMeters = 0.0; private set
    var speedMeters = 0.0; private set   // fallback when there's no GPS fix: integrate the speed
    var climb = 0.0; private set
    var maxAlt: Double? = null; private set
    var cornersLeft = 0; private set
    var cornersRight = 0; private set
    var hardestCorner: Pt? = null; private set
    var hardestCornerDeg = 0; private set
    var best060: Double? = null; private set  // seconds
    var best0100: Double? = null; private set
    var hardestBrake = 0.0; private set        // km/h lost per second
    var nightMs = 0L; private set
    var movingMs = 0L; private set

    val meters get() = if (gpsMeters > 50) gpsMeters else speedMeters
    val start get() = points.firstOrNull()

    private var last: Pt? = null
    private var altRef: Double? = null

    /** A GPS fix. Ignores poor fixes and jitter (< 8 m moves). */
    fun location(lat: Double, lon: Double, alt: Double?, accuracy: Float, kmh: Int) {
        if (accuracy > 25f) return
        val p = Pt(lat, lon, kmh)
        val l = last
        if (l != null) {
            val d = distance(l.lat, l.lon, lat, lon)
            if (d < 8) return
            if (d < 2000) gpsMeters += d // a jump of km means a lost fix, not riding
        }
        points += p; last = p
        if (alt != null) {
            maxAlt = maxOf(maxAlt ?: alt, alt)
            // GPS height wobbles a few metres: count climb only in 5 m steps
            val ref = altRef
            if (ref == null) altRef = alt
            else if (alt - ref >= 5) { climb += alt - ref; altRef = alt }
            else if (ref - alt >= 5) altRef = alt
        }
    }

    private var lastKmh = -1
    private var lastT = 0L
    private var launchT: Long? = null
    private var launchPeak = 0

    /** Speed once a second (t in ms). */
    fun speed(kmh: Int, t: Long) {
        if (lastKmh >= 0) {
            val dt = (t - lastT).coerceIn(1, 5_000)
            speedMeters += (kmh + lastKmh) / 2.0 / 3.6 * dt / 1000.0
            if (kmh >= RideStats.MOVING_KMH) {
                movingMs += dt
                last?.let { if (sunAltitude(it.lat, it.lon, System.currentTimeMillis()) < -6) nightMs += dt }
            }
            if (t - lastT <= 2_000) hardestBrake = maxOf(hardestBrake, (lastKmh - kmh) * 1000.0 / dt)
        }
        // launch timing: from a standstill straight up, no lifting off on the way
        when {
            kmh <= 3 -> { launchT = t; launchPeak = kmh }
            launchT != null && kmh < launchPeak - 5 -> launchT = null
            launchT != null -> {
                launchPeak = maxOf(launchPeak, kmh)
                val s = (t - launchT!!) / 1000.0
                if (kmh >= 60 && lastKmh < 60) best060 = minOf(best060 ?: s, s)
                if (kmh >= 100 && lastKmh < 100) { best0100 = minOf(best0100 ?: s, s); launchT = null }
            }
        }
        lastKmh = kmh; lastT = t
    }

    private var cornerPeak = 0f

    /** Lean in degrees (left negative). A corner is leaning past 15° and coming back under 5°. */
    fun lean(deg: Float) {
        val a = abs(deg)
        if (a >= 15f && abs(cornerPeak) < a) cornerPeak = deg
        if (a < 5f && abs(cornerPeak) >= 15f) {
            if (cornerPeak < 0) cornersLeft++ else cornersRight++
            val peak = abs(cornerPeak).toInt()
            if (peak > hardestCornerDeg) { hardestCornerDeg = peak; hardestCorner = last }
            cornerPeak = 0f
        }
    }

    companion object {
        fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1); val dLon = Math.toRadians(lon2 - lon1)
            val h = sin(dLat / 2).let { it * it } + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).let { it * it }
            return 2 * r * asin(sqrt(h))
        }

        /** Sun's height above the horizon in degrees (good to ~1°): below -6 is after dark. */
        fun sunAltitude(lat: Double, lon: Double, tMs: Long): Double {
            val d = tMs / 86_400_000.0 - 10_957.5 // days since J2000
            val g = Math.toRadians(357.529 + 0.98560028 * d)
            val q = 280.459 + 0.98564736 * d
            val l = Math.toRadians(q + 1.915 * sin(g) + 0.020 * sin(2 * g))
            val e = Math.toRadians(23.439 - 0.00000036 * d)
            val ra = Math.toDegrees(atan2(cos(e) * sin(l), cos(l)))
            val dec = asin(sin(e) * sin(l))
            val gmst = (18.697374558 + 24.06570982441908 * d) * 15
            val h = Math.toRadians(gmst + lon - ra)
            val la = Math.toRadians(lat)
            return Math.toDegrees(asin(sin(la) * sin(dec) + cos(la) * cos(dec) * cos(h)))
        }
    }
}
