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
    data class Pt(val lat: Double, val lon: Double, val kmh: Int, val alt: Double? = null) // alt: smoothed, metres above sea
    data class Mark(val lat: Double, val lon: Double, val brake: Boolean) // a hard brake or a hard launch, for the map

    val points = ArrayList<Pt>()
    var gpsMeters = 0.0; private set
    var speedMeters = 0.0; private set   // fallback when there's no GPS fix: integrate the speed
    var climb = 0.0; private set
    var descent = 0.0; private set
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
    var stops = 0; private set
    var stoppedMs = 0L; private set
    var crawlMs = 0L; private set              // moving, but under 15 km/h: traffic
    var best1kmS: Double? = null; private set  // quickest 1000 m, from the speed stream
    val marks = ArrayList<Mark>()

    val meters get() = if (gpsMeters > 50) gpsMeters else speedMeters
    val start get() = points.firstOrNull()
    val end get() = last

    private var last: Pt? = null
    private var altRef: Double? = null
    private var altSmooth: Double? = null

    /** A GPS fix (alt above sea level, or null when unknown). Ignores poor fixes and jitter (< 8 m moves). */
    fun location(lat: Double, lon: Double, alt: Double?, accuracy: Float, kmh: Int) {
        if (accuracy > 25f) return
        val l = last
        if (l != null) {
            val d = distance(l.lat, l.lon, lat, lon)
            if (d < 8) return
            if (d < 2000) gpsMeters += d // a jump of km means a lost fix, not riding
        }
        // GPS height jumps 5-15 m fix to fix: smooth it, then count climb and descent only in 8 m steps.
        // ponytail: tuned by eye for a phone without a barometer; ALT_SMOOTH and ALT_STEP are the knobs.
        val a = alt?.let { v -> (altSmooth?.let { it + ALT_SMOOTH * (v - it) } ?: v).also { altSmooth = it } }
        val p = Pt(lat, lon, kmh, a)
        points += p; last = p
        if (a != null) {
            maxAlt = maxOf(maxAlt ?: a, a)
            val ref = altRef
            if (ref == null) altRef = a
            else if (a - ref >= ALT_STEP) { climb += a - ref; altRef = a }
            else if (ref - a >= ALT_STEP) { descent += ref - a; altRef = a }
        }
    }

    /** A harsh moment, pinned where the bike last was. */
    fun harsh(brake: Boolean) {
        val p = last ?: return
        if (marks.size < 40) marks += Mark(p.lat, p.lon, brake)
    }

    private var lastKmh = -1
    private var lastT = 0L
    private var launchT: Long? = null
    private var launchPeak = 0
    private var stopSince: Long? = null
    private val kmWindow = ArrayDeque<Pair<Long, Double>>() // (time, metres so far) for the fastest km
    private var hasMoved = false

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
            if (kmh >= RideStats.MOVING_KMH && kmh < CRAWL_KMH) crawlMs += dt
        }
        // fastest km: keep the latest start that's still 1000 m back
        kmWindow.addLast(t to speedMeters)
        while (kmWindow.size > 1 && speedMeters - kmWindow[1].second >= 1000) kmWindow.removeFirst()
        kmWindow.first().let { (t0, m0) -> if (speedMeters - m0 >= 1000) { val s = (t - t0) / 1000.0; best1kmS = minOf(best1kmS ?: s, s) } }
        // stops: standing 3 s or more between moving (not the wait before setting off or after arriving)
        if (kmh >= RideStats.MOVING_KMH) {
            stopSince?.let { s -> if (t - s >= 3_000) { stops++; stoppedMs += t - s } }
            stopSince = null; hasMoved = true
        } else if (hasMoved && stopSince == null) stopSince = t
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
        const val ALT_SMOOTH = 0.25
        const val ALT_STEP = 8.0
        const val CRAWL_KMH = 15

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
