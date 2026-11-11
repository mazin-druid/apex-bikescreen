package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCatalogTest {
    private fun feed(c: AppCatalog, vararg apps: Pair<String, String>): Boolean {
        var done = false
        apps.forEachIndexed { i, (pkg, label) -> done = c.receive(AppMessages.Entry(i, apps.size, pkg, label)) }
        return done
    }

    @Test fun fullListReplacesOld() {
        val c = AppCatalog()
        assertTrue(feed(c, "a" to "Maps", "b" to "Music"))
        assertEquals(setOf("a", "b"), c.apps.keys)
        assertTrue(feed(c, "c" to "Clock"))
        assertEquals(setOf("c"), c.apps.keys)
    }

    @Test fun partialListKeepsOld() {
        val c = AppCatalog()
        feed(c, "a" to "Maps")
        assertFalse(c.receive(AppMessages.Entry(0, 3, "x", "X")))
        assertEquals(setOf("a"), c.apps.keys)
    }

    @Test fun dockIsPinsThenTwoRecents() {
        val c = AppCatalog()
        feed(c, "a" to "A", "b" to "B", "c" to "C", "d" to "D")
        c.togglePin("a")
        c.opened("b"); c.opened("c"); c.opened("d"); c.opened("a")
        assertEquals(listOf("a", "d", "c"), c.dock().map { it.pkg })
    }

    @Test fun togglePinReportsState() {
        val c = AppCatalog()
        feed(c, "a" to "A")
        assertTrue(c.togglePin("a"))
        assertFalse(c.togglePin("a"))
        assertTrue(c.dock().isEmpty())
    }

    @Test fun uninstalledAppsLeaveDock() {
        val c = AppCatalog()
        feed(c, "a" to "A", "b" to "B")
        c.togglePin("a"); c.opened("b")
        feed(c, "c" to "C")
        assertTrue(c.dock().isEmpty())
        assertTrue(c.pins.isEmpty())
    }

    @Test fun sortedByLabelIgnoringCase() {
        val c = AppCatalog()
        feed(c, "1" to "youtube", "2" to "Maps", "3" to "clock")
        assertEquals(listOf("clock", "Maps", "youtube"), c.sorted().map { it.label })
    }

    @Test fun zeroTotalIsIgnored() { val c = AppCatalog(); feed(c, "a" to "A"); assertFalse(c.receive(AppMessages.Entry(0, 0, "x", "X"))); assertEquals(setOf("a"), c.apps.keys) }
}
