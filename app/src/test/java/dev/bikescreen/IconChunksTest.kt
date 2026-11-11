package dev.bikescreen

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class IconChunksTest {
    private val png = Random(7).nextBytes(3000)

    private fun parts(pkg: String) = IconChunks.split(png, 180).let { chunks ->
        chunks.mapIndexed { i, d -> AppMessages.IconPart(pkg, i, chunks.size, d) }
    }

    @Test fun chunksRespectSize() {
        assertTrue(IconChunks.split(png, 180).all { it.length <= 180 })
    }

    @Test fun reassemblesInOrder() {
        val a = IconChunks.Assembler()
        val result = parts("com.x").map { a.add(it) }
        assertTrue(result.dropLast(1).all { it == null })
        assertArrayEquals(png, result.last())
    }

    @Test fun reassemblesOutOfOrder() {
        val a = IconChunks.Assembler()
        val result = parts("com.x").reversed().map { a.add(it) }
        assertArrayEquals(png, result.last())
    }

    @Test fun ignoresBadPartIndex() {
        val a = IconChunks.Assembler()
        assertNull(a.add(AppMessages.IconPart("com.x", 9, 3, "QUJD")))
        assertNull(a.add(AppMessages.IconPart("com.x", 0, 0, "QUJD")))
    }

    @Test fun twoAppsDontMix() {
        val a = IconChunks.Assembler()
        val x = parts("com.x")
        val y = parts("com.y")
        x.dropLast(1).forEach { a.add(it) }
        y.forEach { a.add(it) }
        assertArrayEquals(png, a.add(x.last()))
    }
}
