package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GateTest {
    @Test fun firstMissingRequiredNeedWins() {
        val a = Need("A", "", done = { true })
        val b = Need("B", "", optional = true, done = { false })
        val c = Need("C", "", done = { false })
        assertEquals("C", Gate.next(listOf(a, b, c))?.title)
        assertNull(Gate.next(listOf(a, b)))
    }

    @Test fun eachNeedAskedOncePerReturn() {
        val o = Gate.Once()
        assertTrue(o.take("Bluetooth")); assertFalse(o.take("Bluetooth")) // Later: not again this visit
        assertTrue(o.take("Location")) // Bluetooth was fixed: straight on to the next one
        o.reset(); assertTrue(o.take("Bluetooth"))
    }
}
