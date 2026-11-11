package dev.bikescreen

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lean angle from the bike phone's own sensors (it's bolted to the bike, so it leans with it).
 * Pure Kotlin, unit-tested. Degrees, right positive, left negative.
 *
 * The accelerometer alone can't do it: in a steady corner gravity and cornering force add up to
 * "straight down through the bike", so it reads upright mid-corner. Instead:
 *  - the gyro's roll rate is integrated for the quick part (tipping in, picking the bike up);
 *  - in steady corners physics anchors it: lean = asin(speed x turn rate / g), turn rate measured
 *    about the bike's own up axis (which tilts with it, hence asin rather than atan);
 *  - riding straight that physics says 0, which quietly cancels gyro drift;
 *  - nearly stopped, the accelerometer is trustworthy (only gravity), so it anchors instead.
 *
 * Calibration ("Level"): with the bike upright and still, the measured gravity defines "up" in the
 * phone's frame, so any mounting angle works.
 */
class LeanEstimator {
    var calibrated = false
        private set
    /** Current lean, degrees. */
    var lean = 0f
        private set

    private var up = floatArrayOf(0f, 1f, 0f)
    private var fwd = floatArrayOf(0f, 0f, -1f)
    private var right = floatArrayOf(1f, 0f, 0f)
    private val acc = floatArrayOf(0f, G, 0f) // low-passed accelerometer
    private var accSeen = false
    private var stillS = 0f

    /** "Up" as stored by [level], or null if never levelled. */
    val upVector: FloatArray? get() = if (calibrated) up.copyOf() else null

    fun onAccel(x: Float, y: Float, z: Float) {
        if (!accSeen) { acc[0] = x; acc[1] = y; acc[2] = z; accSeen = true; return }
        acc[0] += (x - acc[0]) * 0.1f; acc[1] += (y - acc[1]) * 0.1f; acc[2] += (z - acc[2]) * 0.1f
    }

    /** Take the current gravity as upright. False if the phone isn't still enough to trust it. */
    fun level(): Boolean {
        if (!accSeen || abs(norm(acc) - G) > 1.2f) return false
        setUp(acc)
        lean = 0f
        return true
    }

    /** Restore a saved calibration. */
    fun setUp(v: FloatArray) {
        val u = unit(v) ?: return
        // forward = out of the phone's back (screen faces the rider); if the phone lies flat, its top
        val candidate = if (abs(u[2]) < 0.8f) floatArrayOf(0f, 0f, -1f) else floatArrayOf(0f, 1f, 0f)
        val f = unit(sub(candidate, scale(u, dot(candidate, u)))) ?: return
        up = u; fwd = f; right = cross(f, u)
        calibrated = true
    }

    /** One gyro sample (rad/s, phone frame), [dt] seconds since the last, [speedMs] from GPS. */
    fun onGyro(gx: Float, gy: Float, gz: Float, dt: Float, speedMs: Float) {
        if (dt <= 0f || dt > 0.5f) return
        val g = floatArrayOf(gx, gy, gz)
        if (!calibrated) {
            // Never levelled: the first time the bike sits still for a moment, take that as upright,
            // so lean works out of the box. ("Level lean" redoes it properly, e.g. off the side stand.)
            val still = speedMs < 1f && norm(g) < 0.05f && accSeen && abs(norm(acc) - G) < 0.4f
            stillS = if (still) stillS + dt else 0f
            if (stillS >= AUTO_LEVEL_S) { setUp(acc); lean = 0f }
            return
        }
        lean += Math.toDegrees(dot(g, fwd).toDouble()).toFloat() * dt // roll rate, right positive
        val anchor: Float? = if (speedMs > MOVING_MS) {
            // turning left (positive yaw about up) means leaning left (negative)
            val s = (speedMs * dot(g, up) / G).coerceIn(-0.95f, 0.95f)
            -Math.toDegrees(asin(s).toDouble()).toFloat()
        } else if (abs(norm(acc) - G) < 1.0f) {
            // gravity seen from a bike leaned right points to its left: hence the minus
            -Math.toDegrees(atan2(dot(acc, right), dot(acc, up)).toDouble()).toFloat()
        } else null
        if (anchor != null) lean += (anchor - lean) * min(1f, dt * ANCHOR_PER_S)
        lean = lean.coerceIn(-70f, 70f)
    }

    companion object {
        const val G = 9.81f
        /** Below ~11 km/h the cornering physics is too noisy; trust the accelerometer instead. */
        const val MOVING_MS = 3f
        /** How hard the anchor pulls (per second); the gyro owns anything faster than ~2 s. */
        const val ANCHOR_PER_S = 0.6f
        /** Seconds of stillness before a never-levelled phone levels itself. */
        const val AUTO_LEVEL_S = 2f

        private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        private fun norm(a: FloatArray) = sqrt(dot(a, a))
        private fun scale(a: FloatArray, k: Float) = floatArrayOf(a[0] * k, a[1] * k, a[2] * k)
        private fun sub(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
        private fun cross(a: FloatArray, b: FloatArray) =
            floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
        private fun unit(a: FloatArray): FloatArray? = norm(a).takeIf { it > 1e-3f }?.let { scale(a, 1f / it) }
    }
}
