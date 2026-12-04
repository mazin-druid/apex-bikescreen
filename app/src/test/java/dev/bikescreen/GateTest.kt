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

    @Test fun asksOncePerReturn() {
        val o = Gate.Once()
        assertTrue(o.take()); assertFalse(o.take())
        o.reset(); assertTrue(o.take())
    }
}
