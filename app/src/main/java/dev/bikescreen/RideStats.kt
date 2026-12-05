package dev.bikescreen

import kotlin.math.max

/**
 * Ride stats from the speed stream (sampled about once a second).
 *
 * The game rewards SMOOTH riding, not speed: harsh acceleration or braking costs points, calm
 * riding earns them back. Top speed is recorded, never rewarded. Pure Kotlin (unit-tested).
 */
class RideStats(
    private val harshAccel: Double = 12.0, // km/h gained per second that counts as harsh
    private val harshBrake: Double = 15.0, // km/h lost per second that counts as harsh
) {
    enum class Event { NONE, HARSH_ACCEL, HARSH_BRAKE, STOPPED, MOVING }

    var topKmh = 0
        private set
    /** 0..100, starts perfect. */
    var smooth = 100
        private set
    var harshEvents = 0
        private set
    var movingMs = 0L
        private set
    /** Riding time since the last harsh event. */
    var streakMs = 0L
        private set

    /** Deepest lean each way while moving, degrees (both positive). */
    var maxLeanLeft = 0
        private set
    var maxLeanRight = 0
        private set

    private var lastKmh = -1
    private var lastT = 0L
    private var recoverMs = 0L

    val moving get() = lastKmh >= MOVING_KMH

    /** Lean in degrees, right positive. Only counts while moving (the side stand isn't a corner). */
    fun lean(deg: Float) {
        if (!moving) return
        val d = kotlin.math.round(deg).toInt()
        if (d < 0) maxLeanLeft = max(maxLeanLeft, -d) else maxLeanRight = max(maxLeanRight, d)
    }

    private var harshNow = false
    /** HARSH_ACCEL or HARSH_BRAKE when the last update was harsh (even if it also reported a stop), else NONE. */
    var lastHarsh = Event.NONE
        private set

    fun update(kmh: Int, tMs: Long): Event {
        var event = Event.NONE
        harshNow = false
        lastHarsh = Event.NONE
        if (lastKmh >= 0) {
            val dt = (tMs - lastT).coerceAtLeast(1)
            val fresh = dt <= 5_000 // a long gap (no data) says nothing about acceleration
            val wasMoving = lastKmh >= MOVING_KMH
            val step = dt.coerceAtMost(5_000)
            if (wasMoving || kmh >= MOVING_KMH) {
                movingMs += step; streakMs += step; recoverMs += step
            }
            // Measure change over ~2 s, not one sample: speed (GPS or Bluetooth) arrives unevenly,
            // and single-sample jumps would count ordinary riding as "harsh".
            val ref = history.lastOrNull { tMs - it.first >= WINDOW_MS } ?: history.first()
            val span = (tMs - ref.first).coerceAtLeast(1)
            val rate = (kmh - ref.second) * 1000.0 / span
            val harsh = when {
                fresh && rate > harshAccel -> Event.HARSH_ACCEL
                fresh && rate < -harshBrake -> Event.HARSH_BRAKE
                else -> Event.NONE
            }
            // a stop (or start) is reported even when it was harsh: braking hard into a stop used to
            // swallow the STOPPED event, so the ride was never shown or saved. The harshness still counts.
            event = when {
                wasMoving && kmh < MOVING_KMH -> Event.STOPPED
                !wasMoving && kmh >= MOVING_KMH -> Event.MOVING
                else -> harsh
            }
            harshNow = harsh != Event.NONE
            lastHarsh = harsh
            if (harshNow) {
                harshEvents++
                smooth = (smooth - HARSH_COST).coerceAtLeast(0)
                streakMs = 0; recoverMs = 0
            } else {
                while (recoverMs >= RECOVER_EVERY_MS) {
                    smooth = (smooth + 1).coerceAtMost(100)
                    recoverMs -= RECOVER_EVERY_MS
                }
            }
        }
        topKmh = max(topKmh, kmh)
        lastKmh = kmh
        lastT = tMs
        if (harshNow) history.clear() // don't count one moment twice
        history.addLast(tMs to kmh)
        while (history.size > 1 && tMs - history.first().first > 4_000) history.removeFirst()
        return event
    }

    private val history = ArrayDeque<Pair<Long, Int>>()

    /** Short headline for the stop card, by how smooth the ride was. */
    fun verdict(): String = when {
        smooth >= 95 -> "Silky smooth"
        smooth >= 85 -> "Smooth riding"
        smooth >= 70 -> "Pretty smooth"
        else -> "Easy on the throttle"
    }

    companion object {
        const val MOVING_KMH = 5
        const val HARSH_COST = 5
        const val RECOVER_EVERY_MS = 30_000L
        const val WINDOW_MS = 2_000L
    }
}

/**
 * Bike profiles: a 125 cc and a superbike accelerate very differently, so what counts as "harsh"
 * and how far the gauge reaches both depend on the bike.
 */
enum class RideProfile(val label: String, val gaugeMax: Int, val harshAccel: Double, val harshBrake: Double) {
    SMALL("125 cc", 100, 9.0, 13.0),
    STREET("Street", 160, 12.0, 15.0),
    SUPERBIKE("Superbike", 300, 20.0, 22.0);

    fun next(): RideProfile = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(name: String?): RideProfile = entries.firstOrNull { it.name == name } ?: STREET
    }
}
