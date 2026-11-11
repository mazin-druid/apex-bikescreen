package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class LeanEstimatorTest {
    private val g = LeanEstimator.G
    private val dt = 0.02f // 50 Hz

    /** Phone upright on the bars, screen facing the rider: gravity along +y. */
    private fun levelled() = LeanEstimator().apply {
        repeat(20) { onAccel(0f, g, 0f) }
        assertTrue(level())
    }

    private fun run(e: LeanEstimator, seconds: Float, speedMs: Float, acc: FloatArray, gyro: FloatArray) {
        repeat((seconds / dt).toInt()) {
            e.onAccel(acc[0], acc[1], acc[2])
            e.onGyro(gyro[0], gyro[1], gyro[2], dt, speedMs)
        }
    }

    @Test fun standingStillTiltedRightReadsRight() {
        val e = levelled()
        val a = Math.toRadians(20.0)
        // leaned right, gravity appears toward the bike's left (-x)
        run(e, 12f, 0f, floatArrayOf((-g * sin(a)).toFloat(), (g * cos(a)).toFloat(), 0f), floatArrayOf(0f, 0f, 0f))
        assertEquals(20f, e.lean, 1f)
    }

    @Test fun tippingInIsCaughtByTheGyro() {
        val e = levelled()
        // rolling right at 15 deg/s for 1 s while riding straight-ish: roll is about forward (-z)
        val roll = Math.toRadians(15.0).toFloat()
        run(e, 1f, 20f, floatArrayOf(0f, g, 0f), floatArrayOf(0f, 0f, -roll))
        assertTrue("lean ${e.lean}", e.lean in 10f..15f)
    }

    @Test fun steadyLeftCornerSettlesOnThePhysics() {
        val e = levelled()
        // 72 km/h, leaned 30 deg left: turn rate about the bike's own up axis = sin(30) * g / v
        val yaw = (0.5 * g / 20.0).toFloat()
        run(e, 15f, 20f, floatArrayOf(0f, g, 0f), floatArrayOf(0f, yaw, 0f)) // accel reads "upright" mid-corner
        assertEquals(-30f, e.lean, 1f)
    }

    @Test fun ridingStraightCancelsDrift() {
        val e = levelled()
        run(e, 1f, 20f, floatArrayOf(0f, g, 0f), floatArrayOf(0f, 0f, -0.3f)) // a jolt leaves some lean
        run(e, 10f, 20f, floatArrayOf(0f, g, 0f), floatArrayOf(0f, 0f, 0f))  // then straight
        assertEquals(0f, e.lean, 1f)
    }

    @Test fun levelRefusesWhileShaking() {
        val e = LeanEstimator()
        repeat(20) { e.onAccel(0f, 16f, 0f) }
        assertFalse(e.level())
        assertFalse(e.calibrated)
    }

    @Test fun flatMountWorksToo() {
        val e = LeanEstimator()
        repeat(20) { e.onAccel(0f, 0f, g) } // lying on the tank, screen up
        assertTrue(e.level())
        val a = Math.toRadians(25.0)
        run(e, 12f, 0f, floatArrayOf((-g * sin(a)).toFloat(), 0f, (g * cos(a)).toFloat()), floatArrayOf(0f, 0f, 0f))
        assertEquals(25f, e.lean, 1f)
    }

    @Test fun nothingWhileMovingBeforeLevelling() {
        val e = LeanEstimator()
        run(e, 5f, 20f, floatArrayOf(0f, g, 0f), floatArrayOf(0f, 0f, -1f))
        assertFalse(e.calibrated)
        assertEquals(0f, e.lean, 0f)
    }

    @Test fun levelsItselfAfterSittingStill() {
        val e = LeanEstimator()
        run(e, 1f, 0f, floatArrayOf(0f, g, 0f), floatArrayOf(0f, 0f, 0f))
        assertFalse(e.calibrated) // not yet: needs 2 s
        run(e, 1.5f, 0f, floatArrayOf(0f, g, 0f), floatArrayOf(0f, 0f, 0f))
        assertTrue(e.calibrated)
        // and then reads a tilt
        val a = Math.toRadians(15.0)
        run(e, 12f, 0f, floatArrayOf((-g * sin(a)).toFloat(), (g * cos(a)).toFloat(), 0f), floatArrayOf(0f, 0f, 0f))
        assertEquals(15f, e.lean, 1f)
    }

    @Test fun aWobblingPhoneDoesNotLevelItself() {
        val e = LeanEstimator()
        run(e, 5f, 0f, floatArrayOf(0f, g, 0f), floatArrayOf(0.2f, 0f, 0f))
        assertFalse(e.calibrated)
    }
}
